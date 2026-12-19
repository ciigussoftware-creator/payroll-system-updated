package com.payroll.web.otconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.AuditLogEntry;
import com.payroll.core.entity.CloudWorkingDaysConfig;
import com.payroll.core.entity.Company;
import com.payroll.core.entity.DayType;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.EmployeeCategory;
import com.payroll.core.entity.ScanType;
import com.payroll.web.repository.AttendanceRecordRepository;
import com.payroll.web.repository.AuditLogEntryRepository;
import com.payroll.web.repository.CloudDayLevelOTConfigRepository;
import com.payroll.web.repository.CloudOtEmployeeAuthorizationRepository;
import com.payroll.web.repository.CloudWorkingDaysConfigRepository;
import com.payroll.web.repository.CompanyRepository;
import com.payroll.web.repository.EmployeeRepository;
import com.payroll.web.repository.MonthlyPayrollInputRepository;
import com.payroll.web.repository.SyncClientRepository;
import com.payroll.web.security.JwtService;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;

import static io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY;
import static io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseType.POSTGRES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OT-06: flipping an OT switch on a date in a previous month changes that month's pay on the next
 * Calculate (results are worked out on demand, never cached), needs a reason, and leaves an audit
 * entry with who, when, the date, the old value, the new value and the reason.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureEmbeddedDatabase(type = POSTGRES, provider = ZONKY)
class OtRetroactiveFlipIT {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private SyncClientRepository syncClientRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AttendanceRecordRepository attendanceRecordRepository;
    @Autowired private CloudWorkingDaysConfigRepository workingDaysConfigRepository;
    @Autowired private CloudDayLevelOTConfigRepository dayLevelOTConfigRepository;
    @Autowired private CloudOtEmployeeAuthorizationRepository otAuthorizationRepository;
    @Autowired private MonthlyPayrollInputRepository monthlyPayrollInputRepository;
    @Autowired private AuditLogEntryRepository auditLogEntryRepository;
    @Autowired private JwtService jwtService;

    private Company company;
    private String token;
    private String period;
    private LocalDate day;

    @BeforeEach
    void seed() {
        auditLogEntryRepository.deleteAll();
        monthlyPayrollInputRepository.deleteAll();
        otAuthorizationRepository.deleteAll();
        dayLevelOTConfigRepository.deleteAll();
        workingDaysConfigRepository.deleteAll();
        attendanceRecordRepository.deleteAll();
        syncClientRepository.deleteAll();
        employeeRepository.deleteAll();
        companyRepository.deleteAll();

        company = new Company();
        company.setName("Wood Lanka");
        company.setCode("WL");
        company = companyRepository.save(company);
        token = jwtService.generateToken("superadmin");

        // A weekday in the previous month, by the factory's calendar.
        YearMonth previousMonth = YearMonth.now(ZoneId.of("Asia/Colombo")).minusMonths(1);
        period = previousMonth.toString();
        LocalDate d = previousMonth.atDay(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) {
            d = d.plusDays(1);
        }
        day = d;

        Employee emp = new Employee();
        emp.setCompanyId(company.getId());
        emp.setEmployeeCode("T002");
        emp.setName("Retro Worker");
        emp.setCategory(EmployeeCategory.STANDARD);
        emp.setGrossDailySalary(new BigDecimal("1200.00"));
        emp.setActive(true);
        emp = employeeRepository.save(emp);

        CloudWorkingDaysConfig wd = new CloudWorkingDaysConfig();
        wd.setCompanyId(company.getId());
        wd.setPeriodMonth(period);
        wd.setAvailableWorkingDays(20);
        wd.setUpdatedBy("admin");
        wd.setUpdatedAt(Instant.now());
        workingDaysConfigRepository.save(wd);

        saveScan(emp, LocalDateTime.of(day, LocalTime.of(8, 0)), ScanType.ENTRY);
        saveScan(emp, LocalDateTime.of(day, LocalTime.of(17, 0)), ScanType.EXIT);
    }

    private void saveScan(Employee emp, LocalDateTime at, ScanType type) {
        AttendanceRecord r = new AttendanceRecord();
        r.setEmployee(emp);
        r.setScanDatetime(at);
        r.setScanType(type);
        attendanceRecordRepository.save(r);
    }

    private JsonNode calculate() throws Exception {
        String body = mockMvc.perform(get("/api/payroll/calculate/" + period)
                        .header("Authorization", "Bearer " + token)
                        .param("companyId", String.valueOf(company.getId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode rows = objectMapper.readTree(body);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private int putDayLevel(DayType dayType, boolean allStaffOt, String reason) throws Exception {
        return mockMvc.perform(put("/api/ot-config/day-level/" + company.getId() + "/" + day)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DayLevelOtUpdateRequest(allStaffOt, dayType, reason))))
                .andReturn().getResponse().getStatus();
    }

    private int putEmployee(boolean authorized, String reason) throws Exception {
        return mockMvc.perform(put("/api/ot-config/employee-authorization/" + company.getId() + "/T002/" + day)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new EmployeeAuthorizationUpdateRequest(authorized, reason))))
                .andReturn().getResponse().getStatus();
    }

    private static void assertDecimal(JsonNode node, String expected) {
        assertThat(node.decimalValue()).isEqualByComparingTo(expected);
    }

    @Test
    void dayLevelFlipInPreviousMonth_changesNextCalculate_needsReason_andIsAudited() throws Exception {
        // Worked 08:00-17:00 on a normal weekday: 1 day, no OT.
        assertDecimal(calculate().get("daysWorked"), "1");

        // Declared a holiday afterwards, All Staff OT off, nobody ticked: no credit, no OT.
        assertThat(putDayLevel(DayType.MERCANTILE_HOLIDAY, false, "Poya day")).isEqualTo(200);
        JsonNode holiday = calculate();
        assertDecimal(holiday.get("daysWorked"), "0");
        assertDecimal(holiday.get("otHours"), "0");

        // Turning All Staff OT on without a reason is rejected and changes nothing.
        assertThat(putDayLevel(DayType.MERCANTILE_HOLIDAY, true, "  ")).isEqualTo(400);
        assertDecimal(calculate().get("otHours"), "0");

        // With a reason the next Calculate pays the hours as OT: 540 min - 60 min of breaks = 8.00 h.
        assertThat(putDayLevel(DayType.MERCANTILE_HOLIDAY, true, "Owner approved holiday OT")).isEqualTo(200);
        JsonNode paid = calculate();
        assertDecimal(paid.get("daysWorked"), "0");
        assertDecimal(paid.get("otHours"), "8.00");

        AuditLogEntry entry = auditLogEntryRepository.findAll().stream()
                .filter(e -> "Owner approved holiday OT".equals(e.getReason()))
                .findFirst().orElseThrow();
        assertThat(entry.getAction()).isEqualTo("OT_DAYLEVEL_SET");
        assertThat(entry.getUsername()).isEqualTo("superadmin");
        assertThat(entry.getEntryDatetime()).isNotNull();
        assertThat(entry.getTargetRef()).contains("date=" + day);
        assertThat(entry.getOldValue()).isEqualTo("MERCANTILE_HOLIDAY/false");
        assertThat(entry.getNewValue()).isEqualTo("MERCANTILE_HOLIDAY/true");
        assertThat(auditLogEntryRepository.findAll()).hasSize(2); // the rejected attempt wrote nothing
    }

    @Test
    void employeeFlipInPreviousMonth_changesNextCalculate_needsReason_andIsAudited() throws Exception {
        assertThat(putDayLevel(DayType.MERCANTILE_HOLIDAY, false, "Poya day")).isEqualTo(200);
        assertDecimal(calculate().get("otHours"), "0");

        assertThat(putEmployee(true, "")).isEqualTo(400);
        assertDecimal(calculate().get("otHours"), "0");

        assertThat(putEmployee(true, "Came in for the shipment")).isEqualTo(200);
        assertDecimal(calculate().get("otHours"), "8.00");

        AuditLogEntry entry = auditLogEntryRepository.findAll().stream()
                .filter(e -> "OT_EMPLOYEE_SET".equals(e.getAction()))
                .findFirst().orElseThrow();
        assertThat(entry.getTargetRef()).contains("employee=T002").contains("date=" + day);
        assertThat(entry.getOldValue()).isEqualTo("unset");
        assertThat(entry.getNewValue()).isEqualTo("true");
        assertThat(entry.getReason()).isEqualTo("Came in for the shipment");
    }
}
