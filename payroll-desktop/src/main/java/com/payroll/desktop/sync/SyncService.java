package com.payroll.desktop.sync;

import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.DayLevelOTConfig;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.OtEmployeeAuthorization;
import com.payroll.core.entity.WorkingDaysConfig;
import com.payroll.desktop.repository.AttendanceRecordRepository;
import com.payroll.desktop.repository.DayLevelOTConfigRepository;
import com.payroll.desktop.repository.EmployeeRepository;
import com.payroll.desktop.repository.OtEmployeeAuthorizationRepository;
import com.payroll.desktop.repository.WorkingDaysConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a full sync in dependency order: employees first (the cloud must know about an
 * employee before it can accept attendance or OT authorizations for that employeeCode),
 * then working-days config, then day-level OT configs and OT authorizations (so the cloud's
 * OT-pay calculation has the authorization switches available before or alongside
 * attendance), and finally attendance. A failure pushing employees or either OT data set
 * skips attendance for that run, since the cloud can't yet correctly interpret attendance
 * without it. Working-days config has no such dependency — a failure there is recorded but
 * does not block OT data or attendance from syncing, since a stale working-days count only
 * affects that month's eventual salary calculation, not attendance capture.
 */
public class SyncService {

    private static final Logger LOG = LoggerFactory.getLogger(SyncService.class);

    private final EmployeeRepository employeeRepo;
    private final WorkingDaysConfigRepository workingDaysConfigRepo;
    private final DayLevelOTConfigRepository dayLevelOTConfigRepo;
    private final OtEmployeeAuthorizationRepository otAuthRepo;
    private final AttendanceRecordRepository recordRepo;
    private final CloudSyncClient client;

    public SyncService(EmployeeRepository employeeRepo,
                        WorkingDaysConfigRepository workingDaysConfigRepo,
                        DayLevelOTConfigRepository dayLevelOTConfigRepo,
                        OtEmployeeAuthorizationRepository otAuthRepo,
                        AttendanceRecordRepository recordRepo,
                        CloudSyncClient client) {
        this.employeeRepo = employeeRepo;
        this.workingDaysConfigRepo = workingDaysConfigRepo;
        this.dayLevelOTConfigRepo = dayLevelOTConfigRepo;
        this.otAuthRepo = otAuthRepo;
        this.recordRepo = recordRepo;
        this.client = client;
    }

    public SyncRunResult syncUnsyncedRecords() {
        if (!client.isCloudReachable()) {
            return new SyncRunResult(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, true, false, false);
        }

        List<Employee> employees = employeeRepo.findAll();
        EmployeeSyncPushResult employeeResult;
        try {
            employeeResult = client.pushEmployees(employees);
        } catch (SyncException e) {
            LOG.warn("Rejecting employee sync batch ({} employees): {}", employees.size(), e.getMessage());
            return new SyncRunResult(0, employees.size(), 0, 0, 0, 0, 0, 0, 0, 0, 0, false, true, false);
        }

        List<WorkingDaysConfig> workingDaysConfigs = workingDaysConfigRepo.findAll();
        WorkingDaysSyncPushResult workingDaysResult;
        try {
            workingDaysResult = client.pushWorkingDaysConfig(workingDaysConfigs);
        } catch (SyncException e) {
            LOG.warn("Rejecting working-days sync batch ({} configs): {}", workingDaysConfigs.size(), e.getMessage());
            workingDaysResult = new WorkingDaysSyncPushResult(0, 0, workingDaysConfigs.size(), List.of(e.getMessage()));
        }

        List<DayLevelOTConfig> otConfigs = dayLevelOTConfigRepo.findAll();
        DayLevelOtSyncPushResult otConfigResult;
        try {
            otConfigResult = client.pushDayLevelOtConfigs(otConfigs);
        } catch (SyncException e) {
            LOG.warn("Rejecting day-level OT config sync batch ({} configs): {}", otConfigs.size(), e.getMessage());
            return new SyncRunResult(employeeResult.synced(), employeeResult.rejected(),
                    workingDaysResult.synced(), workingDaysResult.rejected(),
                    0, otConfigs.size(), 0, 0, 0, 0, 0, false, false, true);
        }

        List<OtEmployeeAuthorization> otAuths = otAuthRepo.findAll();
        List<PendingOtAuthorizationDeletion> pendingDeletions = otAuthRepo.findPendingDeletions();
        OtAuthorizationSyncPushResult otAuthResult;
        try {
            List<OtAuthorizationRecord> batch = new ArrayList<>(toOtAuthorizationRecords(otAuths, employees));
            batch.addAll(toDeletionRecords(pendingDeletions, employees));
            otAuthResult = client.pushOtAuthorizations(batch);
            clearConfirmedDeletions(otAuthResult, employees);
        } catch (SyncException e) {
            LOG.warn("Rejecting OT authorization sync batch ({} authorizations): {}", otAuths.size(), e.getMessage());
            return new SyncRunResult(employeeResult.synced(), employeeResult.rejected(),
                    workingDaysResult.synced(), workingDaysResult.rejected(),
                    otConfigResult.synced(), otConfigResult.rejected(),
                    0, otAuths.size(), 0, 0, 0, false, false, true);
        }

        List<AttendanceRecord> pending = recordRepo.findUnsynced();
        int attempted = 0, synced = 0, failed = 0;

        for (AttendanceRecord record : pending) {
            attempted++;
            try {
                SyncPushResult result = client.pushRecord(record);
                recordRepo.markSynced(record.getId(), result.cloudRecordId());
                synced++;
            } catch (SyncException e) {
                LOG.warn("Rejecting attendance sync record syncUuid={}: {}", record.getSyncUuid(), e.getMessage());
                recordRepo.incrementSyncAttempt(record.getId(), e.getMessage());
                failed++;
            }
        }

        return new SyncRunResult(employeeResult.synced(), employeeResult.rejected(),
                workingDaysResult.synced(), workingDaysResult.rejected(),
                otConfigResult.synced(), otConfigResult.rejected(),
                otAuthResult.synced(), otAuthResult.rejected(),
                attempted, synced, failed, false, false, false);
    }

    /** OT-03: rows deleted locally are sent as deletes, since the cloud otherwise only upserts. */
    private List<OtAuthorizationRecord> toDeletionRecords(List<PendingOtAuthorizationDeletion> deletions,
                                                           List<Employee> employees) {
        Map<Long, String> codeById = codeById(employees);
        return deletions.stream()
                .filter(d -> codeById.containsKey(d.getEmployeeId()))
                .map(d -> OtAuthorizationRecord.deletion(
                        codeById.get(d.getEmployeeId()), d.getDate(), d.getDeletedBy(), d.getDeletedAt()))
                .toList();
    }

    private void clearConfirmedDeletions(OtAuthorizationSyncPushResult result, List<Employee> employees) {
        Map<String, Long> idByCode = new HashMap<>();
        for (Employee employee : employees) {
            idByCode.put(employee.getEmployeeCode(), employee.getId());
        }
        for (OtAuthorizationSyncPushResult.DeletedKey key : result.deletedKeys()) {
            Long employeeId = idByCode.get(key.employeeCode());
            if (employeeId != null) {
                otAuthRepo.clearPendingDeletion(employeeId, key.authDate());
            }
        }
    }

    private static Map<Long, String> codeById(List<Employee> employees) {
        Map<Long, String> codeById = new HashMap<>();
        for (Employee employee : employees) {
            codeById.put(employee.getId(), employee.getEmployeeCode());
        }
        return codeById;
    }

    private List<OtAuthorizationRecord> toOtAuthorizationRecords(List<OtEmployeeAuthorization> auths,
                                                                   List<Employee> employees) {
        Map<Long, String> codeById = codeById(employees);

        return auths.stream()
                .filter(a -> codeById.containsKey(a.getEmployeeId()))
                .map(a -> new OtAuthorizationRecord(
                        codeById.get(a.getEmployeeId()),
                        a.getDate(),
                        a.isAuthorized(),
                        a.getSetBy(),
                        a.getSetAt()))
                .toList();
    }
}
