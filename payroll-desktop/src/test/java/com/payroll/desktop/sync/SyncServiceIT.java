package com.payroll.desktop.sync;

import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.EmployeeCategory;
import com.payroll.core.entity.ScanType;
import com.payroll.desktop.db.DatabaseManager;
import com.payroll.desktop.repository.AttendanceRecordRepository;
import com.payroll.desktop.repository.DayLevelOTConfigRepository;
import com.payroll.desktop.repository.EmployeeRepository;
import com.payroll.desktop.repository.OtEmployeeAuthorizationRepository;
import com.payroll.desktop.repository.WorkingDaysConfigRepository;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class SyncServiceIT {

    private static Employee savedEmployee(EmployeeRepository empRepo, String code) {
        Employee e = new Employee();
        e.setEmployeeCode(code);
        e.setName("Worker " + code);
        e.setRfidCardId("RFID-" + code);
        e.setCategory(EmployeeCategory.STANDARD);
        e.setGrossDailySalary(new BigDecimal("1200.00"));
        return empRepo.save(e);
    }

    private static AttendanceRecord savedRecord(AttendanceRecordRepository repo,
                                                Employee emp, LocalDateTime dt, ScanType type) {
        AttendanceRecord r = new AttendanceRecord();
        r.setEmployee(emp);
        r.setScanDatetime(dt);
        r.setScanType(type);
        return repo.save(r);
    }

    /** Resets syncedToCloud to false directly — simulates a lost local write. */
    private static void resetSyncedToCloud(DatabaseManager db, Long recordId) {
        try (Session session = db.getSessionFactory().openSession()) {
            session.beginTransaction();
            session.createMutationQuery(
                            "UPDATE AttendanceRecord SET syncedToCloud = false WHERE id = :id")
                    .setParameter("id", recordId)
                    .executeUpdate();
            session.getTransaction().commit();
        }
    }

    @Test
    void allUnsyncedRecordsGetPushedAndMarkedSynced(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 17, 0), ScanType.EXIT);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.attempted()).isEqualTo(2);
            assertThat(result.synced()).isEqualTo(2);
            assertThat(result.failed()).isEqualTo(0);
            assertThat(result.skippedOffline()).isFalse();
            assertThat(repo.findUnsynced()).isEmpty();
        }
    }

    @Test
    void offlineSkipsAllRecordsAndSetsSkippedOffline(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setCloudReachable(false);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 17, 0), ScanType.EXIT);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.skippedOffline()).isTrue();
            assertThat(result.attempted()).isEqualTo(0);
            assertThat(repo.findUnsynced()).hasSize(2);
        }
    }

    @Test
    void oneFailingRecordDoesNotBlockOthersAndStoresError(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            AttendanceRecord r1 = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);
            AttendanceRecord r2 = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 12, 0), ScanType.EXIT);
            AttendanceRecord r3 = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 13, 0), ScanType.ENTRY);

            stub.setFailForUuid(r2.getSyncUuid());

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.attempted()).isEqualTo(3);
            assertThat(result.synced()).isEqualTo(2);
            assertThat(result.failed()).isEqualTo(1);

            List<AttendanceRecord> stillUnsynced = repo.findUnsynced();
            assertThat(stillUnsynced).hasSize(1);
            assertThat(stillUnsynced.get(0).getId()).isEqualTo(r2.getId());

            Optional<AttendanceRecord> failed = repo.findById(r2.getId());
            assertThat(failed.get().getSyncAttempts()).isEqualTo(1);
            assertThat(failed.get().getLastSyncError()).contains("forced failure");
            assertThat(failed.get().getLastSyncAttemptAt()).isNotNull();

            // r1 and r3 are synced
            assertThat(repo.findById(r1.getId()).get().isSyncedToCloud()).isTrue();
            assertThat(repo.findById(r3.getId()).get().isSyncedToCloud()).isTrue();
        }
    }

    @Test
    void idempotentRePushMarksRecordSyncedWithoutCreatingDuplicate(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            AttendanceRecord r = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);

            // First push — cloud assigns an ID
            SyncRunResult first = service.syncUnsyncedRecords();
            assertThat(first.synced()).isEqualTo(1);
            Long firstCloudId = repo.findById(r.getId()).get().getCloudRecordId();
            assertThat(firstCloudId).isNotNull();

            // Simulate lost local write (e.g., crash between push and markSynced)
            resetSyncedToCloud(db, r.getId());
            assertThat(repo.findUnsynced()).hasSize(1);

            // Second push — stub sees same uuid, returns alreadyExisted=true
            SyncRunResult second = service.syncUnsyncedRecords();
            assertThat(second.synced()).isEqualTo(1);
            assertThat(repo.findUnsynced()).isEmpty();

            // Same cloudRecordId — no duplicate created
            Long secondCloudId = repo.findById(r.getId()).get().getCloudRecordId();
            assertThat(secondCloudId).isEqualTo(firstCloudId);

            // Stub only accepted one distinct push
            assertThat(stub.getPushedCount()).isEqualTo(1);
        }
    }

    @Test
    void syncUuidIsTheKeyForIdempotencyAndNeverChanges(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            AttendanceRecord r = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);
            String originalUuid = r.getSyncUuid();

            service.syncUnsyncedRecords();
            assertThat(stub.getPushedCount()).isEqualTo(1);

            resetSyncedToCloud(db, r.getId());

            // Same uuid pushed again → stub count stays at 1 (idempotent)
            service.syncUnsyncedRecords();
            assertThat(stub.getPushedCount()).isEqualTo(1);

            // uuid on the persisted record is unchanged
            assertThat(repo.findById(r.getId()).get().getSyncUuid()).isEqualTo(originalUuid);
        }
    }

    @Test
    void employeesThenOtDataThenAttendanceRecordsArePushedInOrder(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            AttendanceRecord r1 = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);
            AttendanceRecord r2 = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 17, 0), ScanType.EXIT);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.employeesSynced()).isEqualTo(1);
            assertThat(result.synced()).isEqualTo(2);
            assertThat(stub.getCallLog()).containsExactly(
                    "employees:1", "workingDays:0", "otConfigs:0", "otAuths:0",
                    "attendance:" + r1.getSyncUuid(), "attendance:" + r2.getSyncUuid());
        }
    }

    @Test
    void employeePushFailureSkipsAttendanceSyncForThatRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailEmployeePush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.attendanceSkippedDueToEmployeeFailure()).isTrue();
            assertThat(result.attempted()).isEqualTo(0);
            assertThat(result.synced()).isEqualTo(0);
            assertThat(stub.getCallLog()).containsExactly("employees:1");
            assertThat(repo.findUnsynced()).hasSize(1);
        }
    }

    /**
     * Regression coverage: an employee push failure used to be swallowed by SyncService with
     * zero logging, so a whole-batch failure (e.g. a misconfigured SYNC_API_KEY) was
     * indistinguishable from a real backend rejection without manually re-running the sync in
     * a debugger. SyncService must log the actual reason so this is diagnosable from normal
     * application logs.
     */
    @Test
    void employeePushFailureLogsTheReasonForDiagnosis(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailEmployeePush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            savedEmployee(empRepo, "EMP-001");

            ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
            PrintStream originalErr = System.err;
            System.setErr(new PrintStream(capturedErr));
            try {
                service.syncUnsyncedRecords();
            } finally {
                System.setErr(originalErr);
            }

            assertThat(capturedErr.toString())
                    .contains("Rejecting employee sync batch")
                    .contains("Stub: forced employee push failure");
        }
    }

    @Test
    void otConfigPushFailureSkipsAttendanceSyncForThatRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailOtConfigPush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.attendanceSkippedDueToOtPushFailure()).isTrue();
            assertThat(result.attendanceSkippedDueToEmployeeFailure()).isFalse();
            assertThat(result.attempted()).isEqualTo(0);
            assertThat(result.synced()).isEqualTo(0);
            assertThat(stub.getCallLog()).containsExactly("employees:1", "workingDays:0", "otConfigs:0");
            assertThat(repo.findUnsynced()).hasSize(1);
        }
    }

    @Test
    void otAuthPushFailureSkipsAttendanceSyncForThatRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailOtAuthPush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee emp = savedEmployee(empRepo, "EMP-001");
            savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.attendanceSkippedDueToOtPushFailure()).isTrue();
            assertThat(result.attempted()).isEqualTo(0);
            assertThat(result.synced()).isEqualTo(0);
            assertThat(stub.getCallLog()).containsExactly("employees:1", "workingDays:0", "otConfigs:0", "otAuths:0");
            assertThat(repo.findUnsynced()).hasSize(1);
        }
    }

    @Test
    void workingDaysPushFailureDoesNotSkipAttendanceSyncForThatRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailWorkingDaysPush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            workingDaysRepo.upsert("2026-06", 22, "admin");
            Employee emp = savedEmployee(empRepo, "EMP-001");
            AttendanceRecord r = savedRecord(repo, emp, LocalDateTime.of(2026, 6, 20, 8, 0), ScanType.ENTRY);

            SyncRunResult result = service.syncUnsyncedRecords();

            assertThat(result.workingDaysSynced()).isEqualTo(0);
            assertThat(result.workingDaysFailed()).isEqualTo(1);
            assertThat(result.attendanceSkippedDueToEmployeeFailure()).isFalse();
            assertThat(result.attendanceSkippedDueToOtPushFailure()).isFalse();
            assertThat(result.attempted()).isEqualTo(1);
            assertThat(result.synced()).isEqualTo(1);
            assertThat(stub.getCallLog()).containsExactly(
                    "employees:1", "workingDays:1", "otConfigs:0", "otAuths:0", "attendance:" + r.getSyncUuid());
            assertThat(repo.findUnsynced()).isEmpty();
        }
    }

    // ── OT-03: per-employee OT deletes reach the cloud ──────────────────────────

    @Test
    void deletedOtAuthorizationIsPushedAsDeleteAndClearedOnceConfirmed(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee t001 = savedEmployee(empRepo, "T001");
            Employee t002 = savedEmployee(empRepo, "T002");
            LocalDate holiday = LocalDate.of(2026, 12, 8);
            otAuthRepo.upsert(t001.getId(), holiday, false, "admin");
            otAuthRepo.upsert(t002.getId(), holiday, false, "admin");
            otAuthRepo.deleteAndQueueCloudDeletion(t002.getId(), holiday, "admin");

            service.syncUnsyncedRecords();

            assertThat(stub.getLastOtAuthorizations())
                    .extracting(OtAuthorizationRecord::employeeCode, OtAuthorizationRecord::deleted)
                    .containsExactlyInAnyOrder(tuple("T001", false), tuple("T002", true));
            assertThat(otAuthRepo.findPendingDeletions()).isEmpty();

            // The next run sends no delete again.
            service.syncUnsyncedRecords();
            assertThat(stub.getLastOtAuthorizations())
                    .extracting(OtAuthorizationRecord::employeeCode)
                    .containsExactly("T001");
        }
    }

    @Test
    void failedOtPushKeepsPendingDeletionForTheNextRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            AttendanceRecordRepository repo = new AttendanceRecordRepository(db.getSessionFactory());
            DayLevelOTConfigRepository otConfigRepo = new DayLevelOTConfigRepository(db.getSessionFactory());
            OtEmployeeAuthorizationRepository otAuthRepo = new OtEmployeeAuthorizationRepository(db.getSessionFactory());
            WorkingDaysConfigRepository workingDaysRepo = new WorkingDaysConfigRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            stub.setFailOtAuthPush(true);
            SyncService service = new SyncService(empRepo, workingDaysRepo, otConfigRepo, otAuthRepo, repo, stub);

            Employee t002 = savedEmployee(empRepo, "T002");
            LocalDate holiday = LocalDate.of(2026, 12, 8);
            otAuthRepo.upsert(t002.getId(), holiday, false, "admin");
            otAuthRepo.deleteAndQueueCloudDeletion(t002.getId(), holiday, "admin");

            service.syncUnsyncedRecords();

            assertThat(otAuthRepo.findPendingDeletions()).hasSize(1);
        }
    }

    // ── NV-03: deleted and deactivated employees reach the cloud as inactive ──

    private static SyncService service(DatabaseManager db, StubCloudSyncClient stub) {
        var sf = db.getSessionFactory();
        return new SyncService(new EmployeeRepository(sf), new WorkingDaysConfigRepository(sf),
                new DayLevelOTConfigRepository(sf), new OtEmployeeAuthorizationRepository(sf),
                new AttendanceRecordRepository(sf), stub);
    }

    @Test
    void deletedEmployeeIsPushedFirstAsInactiveWithoutCardAndClearedOnceConfirmed(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            savedEmployee(empRepo, "EMP-001");
            Employee leaver = savedEmployee(empRepo, "EMP-002");

            empRepo.deleteById(leaver.getId(), "admin");
            service(db, stub).syncUnsyncedRecords();

            assertThat(stub.getLastEmployees())
                    .extracting(Employee::getEmployeeCode, Employee::isActive, Employee::getRfidCardId)
                    .containsExactly(
                            tuple("EMP-002", false, null),
                            tuple("EMP-001", true, "RFID-EMP-001"));
            Employee sent = stub.getLastEmployees().get(0);
            assertThat(sent.getName()).isEqualTo("Worker EMP-002");
            assertThat(sent.getGrossDailySalary()).isEqualByComparingTo("1200.00");
            assertThat(empRepo.findPendingDeactivations()).isEmpty();

            service(db, stub).syncUnsyncedRecords();
            assertThat(stub.getLastEmployees()).extracting(Employee::getEmployeeCode).containsExactly("EMP-001");
        }
    }

    @Test
    void failedEmployeePushKeepsPendingDeactivationForTheNextRun(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            Employee leaver = savedEmployee(empRepo, "EMP-002");
            empRepo.deleteById(leaver.getId(), "admin");

            stub.setFailEmployeePush(true);
            service(db, stub).syncUnsyncedRecords();
            assertThat(empRepo.findPendingDeactivations())
                    .extracting(PendingEmployeeDeactivation::getEmployeeCode).containsExactly("EMP-002");

            stub.setFailEmployeePush(false);
            service(db, stub).syncUnsyncedRecords();
            assertThat(stub.getLastEmployees())
                    .extracting(Employee::getEmployeeCode, Employee::isActive)
                    .containsExactly(tuple("EMP-002", false));
            assertThat(empRepo.findPendingDeactivations()).isEmpty();
        }
    }

    @Test
    void reusedEmployeeCodeDropsThePendingDeactivation(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            Employee leaver = savedEmployee(empRepo, "EMP-002");
            empRepo.deleteById(leaver.getId(), "admin");
            savedEmployee(empRepo, "EMP-002"); // new hire given the same code

            service(db, stub).syncUnsyncedRecords();

            assertThat(stub.getLastEmployees())
                    .extracting(Employee::getEmployeeCode, Employee::isActive)
                    .containsExactly(tuple("EMP-002", true));
            assertThat(empRepo.findPendingDeactivations()).isEmpty();
        }
    }

    @Test
    void deactivatedEmployeeIsPushedAsInactive(@TempDir Path tempDir) throws IOException {
        try (DatabaseManager db = new DatabaseManager(tempDir)) {
            EmployeeRepository empRepo = new EmployeeRepository(db.getSessionFactory());
            StubCloudSyncClient stub = new StubCloudSyncClient();
            Employee emp = savedEmployee(empRepo, "EMP-001");
            empRepo.deactivate(emp.getId());

            service(db, stub).syncUnsyncedRecords();

            assertThat(stub.getLastEmployees())
                    .extracting(Employee::getEmployeeCode, Employee::isActive, Employee::getRfidCardId)
                    .containsExactly(tuple("EMP-001", false, "RFID-EMP-001"));
            assertThat(empRepo.findPendingDeactivations()).isEmpty();
        }
    }
}
