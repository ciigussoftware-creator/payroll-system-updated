package com.payroll.desktop.sync;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.DayLevelOTConfig;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.WorkingDaysConfig;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Production {@link CloudSyncClient}: posts a single-record batch to the web
 * backend's POST /api/sync/attendance endpoint, authenticated via X-API-Key.
 * Always sends a batch of exactly one record so {@link SyncService}'s existing
 * one-record-at-a-time loop needs no changes — the "batching" this endpoint
 * supports is used at this client boundary only.
 */
public class RealCloudSyncClient implements CloudSyncClient {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(3);

    private final String baseUrl;
    private final Supplier<String> apiKeySupplier;
    private final HttpClient httpClient;

    /**
     * SYNC_API_KEY is resolved lazily via the supplier, not read here — this constructor
     * must stay safe to call with no cloud credentials configured at all, since it runs
     * unconditionally at app startup so the scheduler can hold a client reference.
     */
    public RealCloudSyncClient() {
        this(CloudSyncConfig.BASE_URL, CloudSyncConfig::apiKey);
    }

    public RealCloudSyncClient(String baseUrl, String apiKey) {
        this(baseUrl, () -> apiKey);
    }

    private RealCloudSyncClient(String baseUrl, Supplier<String> apiKeySupplier) {
        this.baseUrl = baseUrl;
        this.apiKeySupplier = apiKeySupplier;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    /** Resolves the API key for an in-progress sync attempt, translating a missing-config error into a SyncException. */
    private String requireApiKey() throws SyncException {
        try {
            return apiKeySupplier.get();
        } catch (IllegalStateException e) {
            throw new SyncException(e.getMessage(), e);
        }
    }

    @Override
    public SyncPushResult pushRecord(AttendanceRecord record) throws SyncException {
        CloudAttendanceRecordDto dto = new CloudAttendanceRecordDto(
                record.getSyncUuid(),
                record.getEmployee().getEmployeeCode(),
                record.getScanDatetime(),
                record.getScanType(),
                record.getOriginalScanDatetime(),
                record.getCorrectionNote(),
                record.getCorrectedBy());

        try {
            String body = MAPPER.writeValueAsString(List.of(dto));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/sync/attendance"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", requireApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new SyncException("Cloud sync HTTP " + response.statusCode() + ": " + response.body());
            }

            List<CloudSyncResultDto> results =
                    MAPPER.readValue(response.body(), MAPPER.getTypeFactory()
                            .constructCollectionType(List.class, CloudSyncResultDto.class));

            if (results.isEmpty()) {
                throw new SyncException("Cloud sync returned an empty result list");
            }
            CloudSyncResultDto result = results.get(0);

            if ("REJECTED".equals(result.status())) {
                throw new SyncException("Cloud rejected record: " + result.reason());
            }

            boolean alreadyExisted = "UPDATED".equals(result.status()) || "NO_OP".equals(result.status());
            return new SyncPushResult(result.cloudRecordId(), alreadyExisted);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new SyncException("Cloud sync request failed: " + e.getMessage(), e);
        }
    }

    @Override
    public EmployeeSyncPushResult pushEmployees(List<Employee> employees) throws SyncException {
        List<CloudEmployeeDto> dtos = employees.stream()
                .map(e -> new CloudEmployeeDto(
                        e.getEmployeeCode(),
                        e.getName(),
                        e.getRfidCardId(),
                        e.getCategory(),
                        e.getGrossDailySalary(),
                        e.getEpfEmployeeRate(),
                        e.getEpfEmployerRate(),
                        e.getEtfRate(),
                        e.isActive()))
                .toList();

        try {
            String body = MAPPER.writeValueAsString(dtos);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/sync/employees"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", requireApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new SyncException("Cloud employee sync HTTP " + response.statusCode() + ": " + response.body());
            }

            List<CloudEmployeeSyncResultDto> results =
                    MAPPER.readValue(response.body(), MAPPER.getTypeFactory()
                            .constructCollectionType(List.class, CloudEmployeeSyncResultDto.class));

            int accepted = 0, updated = 0, rejected = 0;
            List<String> reasons = new ArrayList<>();
            List<String> syncedCodes = new ArrayList<>();
            for (CloudEmployeeSyncResultDto result : results) {
                switch (result.status()) {
                    case "ACCEPTED" -> {
                        accepted++;
                        syncedCodes.add(result.employeeCode());
                    }
                    case "UPDATED" -> {
                        updated++;
                        syncedCodes.add(result.employeeCode());
                    }
                    default -> {
                        rejected++;
                        reasons.add(result.employeeCode() + ": " + result.reason());
                    }
                }
            }
            return new EmployeeSyncPushResult(accepted, updated, rejected, reasons, syncedCodes);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new SyncException("Cloud employee sync request failed: " + e.getMessage(), e);
        }
    }

    @Override
    public DayLevelOtSyncPushResult pushDayLevelOtConfigs(List<DayLevelOTConfig> configs) throws SyncException {
        List<CloudDayLevelOtDto> dtos = configs.stream()
                .map(c -> new CloudDayLevelOtDto(
                        c.getConfigDate(),
                        c.isAllStaffOt(),
                        c.getDayType(),
                        c.getSetBy(),
                        c.getSetAt()))
                .toList();

        try {
            String body = MAPPER.writeValueAsString(dtos);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/sync/day-level-ot"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", requireApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new SyncException("Cloud day-level OT sync HTTP " + response.statusCode() + ": " + response.body());
            }

            List<CloudDayLevelOtSyncResultDto> results =
                    MAPPER.readValue(response.body(), MAPPER.getTypeFactory()
                            .constructCollectionType(List.class, CloudDayLevelOtSyncResultDto.class));

            int accepted = 0, updated = 0, rejected = 0;
            List<String> reasons = new ArrayList<>();
            for (CloudDayLevelOtSyncResultDto result : results) {
                switch (result.status()) {
                    case "ACCEPTED" -> accepted++;
                    case "UPDATED" -> updated++;
                    default -> {
                        rejected++;
                        reasons.add(result.configDate() + ": " + result.reason());
                    }
                }
            }
            return new DayLevelOtSyncPushResult(accepted, updated, rejected, reasons);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new SyncException("Cloud day-level OT sync request failed: " + e.getMessage(), e);
        }
    }

    @Override
    public OtAuthorizationSyncPushResult pushOtAuthorizations(List<OtAuthorizationRecord> authorizations) throws SyncException {
        List<CloudOtAuthDto> dtos = authorizations.stream()
                .map(a -> new CloudOtAuthDto(
                        a.employeeCode(),
                        a.authDate(),
                        a.authorized(),
                        a.setBy(),
                        a.setAt(),
                        a.deleted()))
                .toList();

        try {
            String body = MAPPER.writeValueAsString(dtos);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/sync/ot-authorizations"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", requireApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new SyncException("Cloud OT authorization sync HTTP " + response.statusCode() + ": " + response.body());
            }

            List<CloudOtAuthSyncResultDto> results =
                    MAPPER.readValue(response.body(), MAPPER.getTypeFactory()
                            .constructCollectionType(List.class, CloudOtAuthSyncResultDto.class));

            int accepted = 0, updated = 0, deleted = 0, rejected = 0;
            List<String> reasons = new ArrayList<>();
            List<OtAuthorizationSyncPushResult.DeletedKey> deletedKeys = new ArrayList<>();
            for (CloudOtAuthSyncResultDto result : results) {
                switch (result.status()) {
                    case "ACCEPTED" -> accepted++;
                    case "UPDATED" -> updated++;
                    case "DELETED" -> {
                        deleted++;
                        deletedKeys.add(new OtAuthorizationSyncPushResult.DeletedKey(
                                result.employeeCode(), result.authDate()));
                    }
                    default -> {
                        rejected++;
                        reasons.add(result.employeeCode() + "/" + result.authDate() + ": " + result.reason());
                    }
                }
            }
            return new OtAuthorizationSyncPushResult(accepted, updated, deleted, rejected, reasons, deletedKeys);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new SyncException("Cloud OT authorization sync request failed: " + e.getMessage(), e);
        }
    }

    @Override
    public WorkingDaysSyncPushResult pushWorkingDaysConfig(List<WorkingDaysConfig> configs) throws SyncException {
        List<CloudWorkingDaysDto> dtos = configs.stream()
                .map(c -> new CloudWorkingDaysDto(
                        c.getPeriodMonth(),
                        c.getAvailableWorkingDays(),
                        c.getUpdatedBy(),
                        c.getUpdatedAt()))
                .toList();

        try {
            String body = MAPPER.writeValueAsString(dtos);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/sync/working-days"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", requireApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                throw new SyncException("Cloud working-days sync HTTP " + response.statusCode() + ": " + response.body());
            }

            List<CloudWorkingDaysSyncResultDto> results =
                    MAPPER.readValue(response.body(), MAPPER.getTypeFactory()
                            .constructCollectionType(List.class, CloudWorkingDaysSyncResultDto.class));

            int accepted = 0, updated = 0, rejected = 0;
            List<String> reasons = new ArrayList<>();
            for (CloudWorkingDaysSyncResultDto result : results) {
                switch (result.status()) {
                    case "ACCEPTED" -> accepted++;
                    case "UPDATED" -> updated++;
                    default -> {
                        rejected++;
                        reasons.add(result.periodMonth() + ": " + result.reason());
                    }
                }
            }
            return new WorkingDaysSyncPushResult(accepted, updated, rejected, reasons);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new SyncException("Cloud working-days sync request failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isCloudReachable() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/health"))
                    .timeout(HEALTH_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}
