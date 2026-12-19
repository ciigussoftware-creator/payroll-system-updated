package com.payroll.desktop.sync;

import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.EmployeeCategory;
import com.payroll.core.entity.ScanType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises RealCloudSyncClient's HTTP wiring (request shape, header, response
 * mapping, unreachable handling) against a minimal in-process JDK HttpServer —
 * no Spring context needed. True end-to-end verification against the real
 * payroll-web-backend + Postgres is manual (see task notes).
 */
class RealCloudSyncClientTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startServerRespondingWith(int statusCode, String responseBody, AtomicReference<String> capturedApiKey)
            throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/sync/attendance", exchange -> {
            if (capturedApiKey != null) {
                capturedApiKey.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
            }
            exchange.getRequestBody().readAllBytes(); // drain
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private AttendanceRecord sampleRecord() {
        Employee employee = new Employee();
        employee.setEmployeeCode("EMP-001");
        employee.setName("Worker 1");
        employee.setCategory(EmployeeCategory.STANDARD);
        employee.setGrossDailySalary(new BigDecimal("1200.00"));

        AttendanceRecord record = new AttendanceRecord();
        record.setEmployee(employee);
        record.setScanDatetime(LocalDateTime.of(2026, 8, 1, 8, 0));
        record.setScanType(ScanType.ENTRY);
        return record;
    }

    @Test
    void acceptedResponseMapsToNewCloudRecord() throws Exception {
        AtomicReference<String> capturedKey = new AtomicReference<>();
        String baseUrl = startServerRespondingWith(200,
                "[{\"syncUuid\":\"u1\",\"status\":\"ACCEPTED\",\"cloudRecordId\":42,\"reason\":null}]",
                capturedKey);
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "my-api-key");

        SyncPushResult result = client.pushRecord(sampleRecord());

        assertThat(result.cloudRecordId()).isEqualTo(42L);
        assertThat(result.alreadyExisted()).isFalse();
        assertThat(capturedKey.get()).isEqualTo("my-api-key");
    }

    @Test
    void noOpResponseMapsToAlreadyExisted() throws Exception {
        String baseUrl = startServerRespondingWith(200,
                "[{\"syncUuid\":\"u1\",\"status\":\"NO_OP\",\"cloudRecordId\":7,\"reason\":null}]",
                null);
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        SyncPushResult result = client.pushRecord(sampleRecord());

        assertThat(result.cloudRecordId()).isEqualTo(7L);
        assertThat(result.alreadyExisted()).isTrue();
    }

    @Test
    void updatedResponseMapsToAlreadyExisted() throws Exception {
        String baseUrl = startServerRespondingWith(200,
                "[{\"syncUuid\":\"u1\",\"status\":\"UPDATED\",\"cloudRecordId\":7,\"reason\":null}]",
                null);
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        SyncPushResult result = client.pushRecord(sampleRecord());

        assertThat(result.alreadyExisted()).isTrue();
    }

    @Test
    void rejectedResponseThrowsSyncException() throws Exception {
        String baseUrl = startServerRespondingWith(200,
                "[{\"syncUuid\":\"u1\",\"status\":\"REJECTED\",\"cloudRecordId\":null,\"reason\":\"Unknown employeeCode\"}]",
                null);
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        assertThatThrownBy(() -> client.pushRecord(sampleRecord()))
                .isInstanceOf(SyncException.class)
                .hasMessageContaining("Unknown employeeCode");
    }

    @Test
    void non200StatusThrowsSyncException() throws Exception {
        String baseUrl = startServerRespondingWith(401, "{\"message\":\"Unauthorized\"}", null);
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "bad-key");

        assertThatThrownBy(() -> client.pushRecord(sampleRecord()))
                .isInstanceOf(SyncException.class);
    }

    private String startEmployeesServerRespondingWith(int statusCode, String responseBody) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/sync/employees", exchange -> {
            exchange.getRequestBody().readAllBytes(); // drain
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private Employee sampleEmployee(String code) {
        Employee employee = new Employee();
        employee.setEmployeeCode(code);
        employee.setName("Worker " + code);
        employee.setCategory(EmployeeCategory.STANDARD);
        employee.setGrossDailySalary(new BigDecimal("1200.00"));
        return employee;
    }

    @Test
    void employeePushCountsAcceptedAndUpdatedAsSynced() throws Exception {
        String baseUrl = startEmployeesServerRespondingWith(200,
                "[{\"employeeCode\":\"E1\",\"status\":\"ACCEPTED\",\"reason\":null},"
                        + "{\"employeeCode\":\"E2\",\"status\":\"UPDATED\",\"reason\":null}]");
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        EmployeeSyncPushResult result = client.pushEmployees(List.of(sampleEmployee("E1"), sampleEmployee("E2")));

        assertThat(result.accepted()).isEqualTo(1);
        assertThat(result.updated()).isEqualTo(1);
        assertThat(result.rejected()).isEqualTo(0);
        assertThat(result.synced()).isEqualTo(2);
        // NV-03: confirmed codes let SyncService clear a queued deactivation.
        assertThat(result.syncedCodes()).containsExactly("E1", "E2");
    }

    @Test
    void employeePushCountsRejectedWithReason() throws Exception {
        String baseUrl = startEmployeesServerRespondingWith(200,
                "[{\"employeeCode\":\"E1\",\"status\":\"REJECTED\",\"reason\":\"duplicate rfidCardId\"}]");
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        EmployeeSyncPushResult result = client.pushEmployees(List.of(sampleEmployee("E1")));

        assertThat(result.rejected()).isEqualTo(1);
        assertThat(result.rejectedReasons()).containsExactly("E1: duplicate rfidCardId");
        assertThat(result.syncedCodes()).isEmpty();
    }

    // ── OT-03: OT authorization deletes ────────────────────────────────────────

    @Test
    void otAuthPushSendsDeletedFlagAndMapsDeletedResponse() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/sync/ot-authorizations", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = ("[{\"employeeCode\":\"T001\",\"authDate\":\"2026-12-08\",\"status\":\"ACCEPTED\",\"reason\":null},"
                    + "{\"employeeCode\":\"T002\",\"authDate\":\"2026-12-08\",\"status\":\"DELETED\",\"reason\":null}]")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        RealCloudSyncClient client = new RealCloudSyncClient(
                "http://localhost:" + server.getAddress().getPort(), "key");
        LocalDate holiday = LocalDate.of(2026, 12, 8);

        OtAuthorizationSyncPushResult result = client.pushOtAuthorizations(List.of(
                new OtAuthorizationRecord("T001", holiday, false, "admin", Instant.parse("2026-12-01T00:00:00Z")),
                OtAuthorizationRecord.deletion("T002", holiday, "admin", Instant.parse("2026-12-01T00:00:00Z"))));

        assertThat(requestBody.get()).contains("\"deleted\":true").contains("\"deleted\":false");
        assertThat(result.accepted()).isEqualTo(1);
        assertThat(result.deleted()).isEqualTo(1);
        assertThat(result.rejected()).isZero();
        assertThat(result.deletedKeys())
                .containsExactly(new OtAuthorizationSyncPushResult.DeletedKey("T002", holiday));
    }

    @Test
    void employeePushNon200StatusThrowsSyncException() throws Exception {
        String baseUrl = startEmployeesServerRespondingWith(401, "{\"message\":\"Unauthorized\"}");
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "bad-key");

        assertThatThrownBy(() -> client.pushEmployees(List.of(sampleEmployee("E1"))))
                .isInstanceOf(SyncException.class);
    }

    @Test
    void isCloudReachableTrueWhenHealthEndpointResponds() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/health", exchange -> {
            byte[] bytes = "{\"status\":\"up\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        RealCloudSyncClient client = new RealCloudSyncClient(baseUrl, "key");

        assertThat(client.isCloudReachable()).isTrue();
    }

    @Test
    void isCloudReachableFalseWhenNothingListening() {
        // Port 1 is a reserved low port nothing will be listening on locally.
        RealCloudSyncClient client = new RealCloudSyncClient("http://localhost:1", "key");

        assertThat(client.isCloudReachable()).isFalse();
    }

    // ── SYNC_API_KEY laziness (regression coverage) ─────────────────────────────

    @Test
    void noArgConstructorNeverResolvesApiKey() {
        // Must not throw regardless of whether SYNC_API_KEY is set in this environment —
        // this is what PayrollApp.start() calls unconditionally on every launch, including
        // for operators doing purely local work with no intention of syncing that session.
        assertThatCode(RealCloudSyncClient::new).doesNotThrowAnyException();
    }

    @Test
    void isCloudReachableNeverNeedsApiKey() {
        RealCloudSyncClient client = new RealCloudSyncClient();

        assertThatCode(client::isCloudReachable).doesNotThrowAnyException();
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "SYNC_API_KEY", matches = ".+")
    void pushRecordFailsClearlyWhenApiKeyNotConfigured() {
        RealCloudSyncClient client = new RealCloudSyncClient();

        assertThatThrownBy(() -> client.pushRecord(sampleRecord()))
                .isInstanceOf(SyncException.class)
                .hasMessageContaining("SYNC_API_KEY");
    }
}
