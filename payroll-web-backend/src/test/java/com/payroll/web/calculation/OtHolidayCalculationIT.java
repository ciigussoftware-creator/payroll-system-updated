package com.payroll.web.calculation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payroll.core.entity.AttendanceRecord;
import com.payroll.core.entity.CloudDayLevelOTConfig;
import com.payroll.core.entity.CloudOtEmployeeAuthorization;
import com.payroll.core.entity.CloudWorkingDaysConfig;
import com.payroll.core.entity.Company;
import com.payroll.core.entity.DayType;
import com.payroll.core.entity.Employee;
import com.payroll.core.entity.EmployeeCategory;
import com.payroll.core.entity.ScanType;
import com.payroll.web.repository.AttendanceRecordRepository;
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
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY;
import static io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseType.POSTGRES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Characterization tests for how day-level OT config (day type + All Staff OT flag) and
 * per-employee OT authorization feed the web payroll calculation (OT-01 / OT-02 / OT-04).
 *
 * <p>These pin down CURRENT behaviour that the admin guidance relies on. Tests marked
 * "pending business decision" record behaviour that may be changed deliberately by OT-02 /
 * OT-04 — when that happens, update the test together with the code.
 *
 * <p>Calendar: December 2026 starts on a Tuesday. Sundays are 6, 13, 20, 27.
 * 8 Dec (Tuesday) is used as the holiday, matching the OT-01 ticket.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureEmbeddedDatabase(type = POSTGRES, provider = ZONKY)
class OtHolidayCalculationIT {

    private static final String MONTH = "2026-12";
    private static final LocalDate HOLIDAY = LocalDate.of(2026, 12, 8);   // Tuesday
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 6);
    private static final LocalDate SATURDAY = LocalDate.of(2026, 12, 12);
    private static final LocalDate NORMAL_WEDNESDAY = LocalDate.of(2026, 12, 9);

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
    @Autowired private JwtService jwtService;

    private Company companyA;
    private Company companyB;
    private String token;

    @BeforeEach
    void seed() {
        monthlyPayrollInputRepository.deleteAll();
        otAuthorizationRepository.deleteAll();
        dayLevelOTConfigRepository.deleteAll();
        workingDaysConfigRepository.deleteAll();
        attendanceRecordRepository.deleteAll();
        syncClientRepository.deleteAll();
        employeeRepository.deleteAll();
        companyRepository.deleteAll();

        companyA = saveCompany("Company A", "CA");
        companyB = saveCompany("Company B", "CB");
        token = jwtService.generateToken("superadmin");
    }

    // ── 1. Poya / mercantile holiday with All Staff OT (the OT-01 example) ──────────

    @Test
    void holidayWithAllStaffOt_t002_zeroDayCredit_nineHoursOt() throws Exception {
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, true);
        saveAttendance(t002, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));

        PayrollCalculationResponse row = row(calculate(companyA), "T002");

        // 07:40-17:40 = 600 min, minus 20 + 30 + 10 min of breaks = 540 min = 9.00 h, no day credit
        assertThat(row.daysWorked()).isEqualByComparingTo("0");
        assertThat(row.otHours()).isEqualByComparingTo("9.00");
        assertThat(row.otPay()).isEqualByComparingTo("2025.00");
    }

    // ── 7 (web level). All Staff OT on a WEEKDAY row is ignored — the OT-01 symptom ──

    @Test
    void weekdayRowWithAllStaffOt_isIgnored_sameAsNormalDay() throws Exception {
        // OT-02 decision 1: All Staff OT on a working day means OT after working hours, as here.
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.WEEKDAY, true);
        saveAttendance(t002, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));

        PayrollCalculationResponse row = row(calculate(companyA), "T002");

        // Normal weekday: shift ends 9 h after arrival (16:40), OT = 16:40-17:40 = 1.00 h.
        assertThat(row.daysWorked()).isEqualByComparingTo("1");
        assertThat(row.otHours()).isEqualByComparingTo("1.00");
        assertThat(row.otPay()).isEqualByComparingTo("225.00");
    }

    // ── 2. Holiday with All Staff OT on: everyone except an explicit No (OT-03) ────────

    @Test
    void holidayWithAllStaffOt_employeeWithNoRowAlsoGetsOt() throws Exception {
        Employee ticked = saveEmployee(companyA.getId(), "EMP-TICKED");
        Employee newHire = saveEmployee(companyA.getId(), "EMP-NEW");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, true);
        // What desktop saveAll writes for employees in the list at save time; the new hire is missing.
        saveOtAuth(companyA.getId(), "EMP-TICKED", HOLIDAY, true);
        saveAttendance(ticked, HOLIDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));
        saveAttendance(newHire, HOLIDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        // 08:00-17:00 = 540 min - 60 min breaks = 480 min = 8.00 h.
        // OT-03: a row is an exception to the day's default, so the new hire with no row is paid
        // too. (Before OT-03 the new hire got 0.00 h because another employee had a row.)
        assertThat(row(rows, "EMP-TICKED").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "EMP-TICKED").otHours()).isEqualByComparingTo("8.00");
        assertThat(row(rows, "EMP-NEW").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "EMP-NEW").otHours()).isEqualByComparingTo("8.00");
    }

    // ── 2b. Holiday with All Staff OT on: one explicit No excludes only that employee ──

    @Test
    void holidayWithAllStaffOt_oneExplicitNo_excludesOnlyThatEmployee() throws Exception {
        Employee t001 = saveEmployee(companyA.getId(), "T001");
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, true);
        saveOtAuth(companyA.getId(), "T002", HOLIDAY, false);
        saveAttendance(t001, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));
        saveAttendance(t002, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        // The OT-03 ticket example: T002 gets 0, everyone else gets all hours as OT.
        assertThat(row(rows, "T001").otHours()).isEqualByComparingTo("9.00");
        assertThat(row(rows, "T001").otPay()).isEqualByComparingTo("2025.00");
        assertThat(row(rows, "T002").otHours()).isEqualByComparingTo("0.00");
    }

    // ── 2c. Sunday follows the same rule (OT-03, owner decision Q1a) ──────────────────

    @Test
    void unconfiguredSunday_oneExplicitNo_excludesOnlyThatEmployee() throws Exception {
        Employee t001 = saveEmployee(companyA.getId(), "T001");
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveOtAuth(companyA.getId(), "T002", SUNDAY, false);
        saveAttendance(t001, SUNDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));
        saveAttendance(t002, SUNDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        // No saved config: a Sunday defaults to All Staff OT on. (Before OT-03, T001 got 0.)
        assertThat(row(rows, "T001").otHours()).isEqualByComparingTo("8.00");
        assertThat(row(rows, "T002").otHours()).isEqualByComparingTo("0.00");
    }

    @Test
    void sundaySavedWithAllStaffOtOff_onlyExplicitYesIsPaid() throws Exception {
        Employee t001 = saveEmployee(companyA.getId(), "T001");
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), SUNDAY, DayType.SUNDAY, false);
        saveOtAuth(companyA.getId(), "T001", SUNDAY, true);
        saveAttendance(t001, SUNDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));
        saveAttendance(t002, SUNDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        assertThat(row(rows, "T001").otHours()).isEqualByComparingTo("8.00");
        assertThat(row(rows, "T002").otHours()).isEqualByComparingTo("0.00");
    }

    // ── 3. Full month: available working days is NOT reduced by the holiday ─────────

    @Test
    void fullMonth_holidayLeftOutOfAvailableDays_fullGross_holidayCountedCostsOneDay() throws Exception {
        // Same perfect attendance in both companies: every non-Sunday day except the holiday (26 days).
        Employee empA = saveEmployee(companyA.getId(), "EMP-FULL");
        Employee empB = saveEmployee(companyB.getId(), "EMP-FULL");
        saveWorkingDays(companyA.getId(), 26);   // holiday left out — correct
        saveWorkingDays(companyB.getId(), 27);   // holiday counted as a working day — admin mistake
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, true);
        saveDayLevelConfig(companyB.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, true);

        int attended = 0;
        for (LocalDate d = LocalDate.of(2026, 12, 1); !d.isAfter(LocalDate.of(2026, 12, 31)); d = d.plusDays(1)) {
            if (d.getDayOfWeek() == DayOfWeek.SUNDAY || d.equals(HOLIDAY)) continue;
            // Weekday 07:30-16:30 and Saturday 07:30-13:20 are both exact full days with 0 OT.
            LocalTime exit = d.getDayOfWeek() == DayOfWeek.SATURDAY ? LocalTime.of(13, 20) : LocalTime.of(16, 30);
            saveAttendance(empA, d, LocalTime.of(7, 30), exit);
            saveAttendance(empB, d, LocalTime.of(7, 30), exit);
            attended++;
        }
        assertThat(attended).isEqualTo(26);

        PayrollCalculationResponse rowA = row(calculate(companyA), "EMP-FULL");
        PayrollCalculationResponse rowB = row(calculate(companyB), "EMP-FULL");

        assertThat(rowA.daysWorked()).isEqualByComparingTo("26");
        assertThat(rowA.otHours()).isEqualByComparingTo("0.00");
        assertThat(rowA.gross()).isEqualByComparingTo("30000.00");

        assertThat(rowB.daysWorked()).isEqualByComparingTo("26");
        assertThat(rowB.gross()).isEqualByComparingTo("28800.00");   // absent = 27 - 26 = 1 day x Rs 1,200
    }

    // ── 4. Unmarked Sunday: whoever works gets OT, nobody needs ticking ───────────────

    @Test
    void unmarkedSunday_onlySomeWork_theyGetAllTimeAsOt_othersUnaffected() throws Exception {
        Employee worker = saveEmployee(companyA.getId(), "EMP-SUN");
        saveEmployee(companyA.getId(), "EMP-HOME");
        saveWorkingDays(companyA.getId(), 26);
        saveAttendance(worker, SUNDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        assertThat(row(rows, "EMP-SUN").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "EMP-SUN").otHours()).isEqualByComparingTo("8.00");
        assertThat(row(rows, "EMP-HOME").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "EMP-HOME").otHours()).isEqualByComparingTo("0.00");
    }

    // ── 5. Ticking only some people on a normal day no longer blocks anyone (OT-02 D3) ──

    @Test
    void normalDay_oneEmployeeTicked_untickedEmployeeStillGetsOt() throws Exception {
        Employee ticked = saveEmployee(companyA.getId(), "EMP-A");
        Employee unticked = saveEmployee(companyA.getId(), "EMP-B");
        saveWorkingDays(companyA.getId(), 26);
        saveOtAuth(companyA.getId(), "EMP-A", NORMAL_WEDNESDAY, true);
        saveAttendance(ticked, NORMAL_WEDNESDAY, LocalTime.of(8, 0), LocalTime.of(19, 0));
        saveAttendance(unticked, NORMAL_WEDNESDAY, LocalTime.of(8, 0), LocalTime.of(19, 0));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        // Decision 3: ticks are ignored on weekdays. Both earn the full day + 17:00-19:00 = 2.00 h.
        // (Before OT-04 the unticked employee got 0.00 h, losing Rs 450.)
        assertThat(row(rows, "EMP-A").daysWorked()).isEqualByComparingTo("1");
        assertThat(row(rows, "EMP-A").otHours()).isEqualByComparingTo("2.00");
        assertThat(row(rows, "EMP-B").daysWorked()).isEqualByComparingTo("1");
        assertThat(row(rows, "EMP-B").otHours()).isEqualByComparingTo("2.00");
        assertThat(row(rows, "EMP-B").otPay()).isEqualByComparingTo("450.00");
    }

    // ── 5b. Weekday: Yes rows for everyone except T002 — T002 keeps OT (OT-02 D3) ───────

    @Test
    void weekday_yesRowsForEveryoneExceptT002_t002StillGetsOneHourOt() throws Exception {
        Employee t001 = saveEmployee(companyA.getId(), "T001");
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), NORMAL_WEDNESDAY, DayType.WEEKDAY, true);
        saveOtAuth(companyA.getId(), "T001", NORMAL_WEDNESDAY, true);
        saveAttendance(t001, NORMAL_WEDNESDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));
        saveAttendance(t002, NORMAL_WEDNESDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));

        PayrollCalculationResponse row = row(calculate(companyA), "T002");

        // Shift ends 16:40; OT = 16:40-17:40 = 1.00 h = Rs 225.
        assertThat(row.daysWorked()).isEqualByComparingTo("1");
        assertThat(row.otHours()).isEqualByComparingTo("1.00");
        assertThat(row.otPay()).isEqualByComparingTo("225.00");
    }

    // ── 6. Holiday with All Staff OT OFF and nobody ticked: nobody paid (OT-02 D12) ────

    @Test
    void holidayWithoutAllStaffOt_nobodyTicked_workerGetsNoCreditAndNoOt() throws Exception {
        Employee worker = saveEmployee(companyA.getId(), "EMP-HOL");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, false);
        saveAttendance(worker, HOLIDAY, LocalTime.of(8, 0), LocalTime.of(17, 0));

        PayrollCalculationResponse row = row(calculate(companyA), "EMP-HOL");

        assertThat(row.daysWorked()).isEqualByComparingTo("0");
        assertThat(row.otHours()).isEqualByComparingTo("0.00");
    }

    // ── 6b. Holiday with All Staff OT OFF: only an explicit Yes earns OT (OT-02 D12) ───

    @Test
    void holidayWithoutAllStaffOt_onlyT001Ticked_t001GetsAllHoursAsOt_othersNothing() throws Exception {
        Employee t001 = saveEmployee(companyA.getId(), "T001");
        Employee t002 = saveEmployee(companyA.getId(), "T002");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), HOLIDAY, DayType.MERCANTILE_HOLIDAY, false);
        saveOtAuth(companyA.getId(), "T001", HOLIDAY, true);
        saveAttendance(t001, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));
        saveAttendance(t002, HOLIDAY, LocalTime.of(7, 40), LocalTime.of(17, 40));

        List<PayrollCalculationResponse> rows = calculate(companyA);

        // 07:40-17:40 = 600 min - 60 min breaks = 540 min = 9.00 h, no day credit.
        assertThat(row(rows, "T001").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "T001").otHours()).isEqualByComparingTo("9.00");
        assertThat(row(rows, "T001").otPay()).isEqualByComparingTo("2025.00");
        assertThat(row(rows, "T002").daysWorked()).isEqualByComparingTo("0");
        assertThat(row(rows, "T002").otHours()).isEqualByComparingTo("0.00");
    }

    // ── 8. A saved WEEKDAY row on a Saturday keeps Saturday rules (OT-02 D1) ──────────

    @Test
    void saturdayWithConfigRow_paysFullSaturday() throws Exception {
        Employee withRow = saveEmployee(companyA.getId(), "EMP-SAT");
        Employee noRow = saveEmployee(companyB.getId(), "EMP-SAT");
        saveWorkingDays(companyA.getId(), 26);
        saveWorkingDays(companyB.getId(), 26);
        // Desktop stores WEEKDAY for any non-Sunday it saves, Saturdays included.
        saveDayLevelConfig(companyA.getId(), SATURDAY, DayType.WEEKDAY, false);
        saveAttendance(withRow, SATURDAY, LocalTime.of(7, 30), LocalTime.of(13, 20));
        saveAttendance(noRow, SATURDAY, LocalTime.of(7, 30), LocalTime.of(13, 20));

        PayrollCalculationResponse rowA = row(calculate(companyA), "EMP-SAT");
        PayrollCalculationResponse rowB = row(calculate(companyB), "EMP-SAT");

        // No row: Saturday rules, in by 08:00 and stays to 13:20 = full day, no OT. Unchanged.
        assertThat(rowB.daysWorked()).isEqualByComparingTo("1");
        assertThat(rowB.otHours()).isEqualByComparingTo("0.00");
        // Decision 1: the WEEKDAY row no longer switches Saturday to weekday rules, so the
        // result matches the no-row case: 1 day, 0 OT, Rs 1,200 for the day.
        // (Before OT-04: AM half day 0.5 + 1.00 h OT.)
        assertThat(rowA.daysWorked()).isEqualByComparingTo("1");
        assertThat(rowA.otHours()).isEqualByComparingTo("0.00");
    }

    // ── 8b. Saturday early arrival earns OT to 07:30, also with a WEEKDAY row (OT-02 D13) ──

    @Test
    void saturdayEarlyArrival_withWeekdayRow_fullDayPlusOneHourOt() throws Exception {
        Employee emp = saveEmployee(companyA.getId(), "EMP-SAT-EARLY");
        saveWorkingDays(companyA.getId(), 26);
        saveDayLevelConfig(companyA.getId(), SATURDAY, DayType.WEEKDAY, false);
        saveAttendance(emp, SATURDAY, LocalTime.of(6, 30), LocalTime.of(13, 20));

        PayrollCalculationResponse row = row(calculate(companyA), "EMP-SAT-EARLY");

        // 06:30-07:30 = 1.00 h OT = Rs 225, plus the full Saturday.
        assertThat(row.daysWorked()).isEqualByComparingTo("1");
        assertThat(row.otHours()).isEqualByComparingTo("1.00");
        assertThat(row.otPay()).isEqualByComparingTo("225.00");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private List<PayrollCalculationResponse> calculate(Company company) throws Exception {
        var result = mockMvc.perform(get("/api/payroll/calculate/" + MONTH)
                        .header("Authorization", "Bearer " + token)
                        .param("companyId", String.valueOf(company.getId())))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readValue(
                result.getResponse().getContentAsString(),
                objectMapper.getTypeFactory().constructCollectionType(List.class, PayrollCalculationResponse.class));
    }

    private static PayrollCalculationResponse row(List<PayrollCalculationResponse> rows, String employeeCode) {
        return rows.stream().filter(r -> r.employeeCode().equals(employeeCode)).findFirst().orElseThrow();
    }

    private Company saveCompany(String name, String code) {
        Company c = new Company();
        c.setName(name);
        c.setCode(code);
        return companyRepository.save(c);
    }

    private Employee saveEmployee(Long companyId, String code) {
        Employee e = new Employee();
        e.setCompanyId(companyId);
        e.setEmployeeCode(code);
        e.setName(code + " Worker");
        e.setCategory(EmployeeCategory.STANDARD);
        e.setGrossDailySalary(new BigDecimal("1200.00"));
        e.setActive(true);
        return employeeRepository.save(e);
    }

    private void saveAttendance(Employee emp, LocalDate date, LocalTime entryTime, LocalTime exitTime) {
        AttendanceRecord entry = new AttendanceRecord();
        entry.setEmployee(emp);
        entry.setScanDatetime(LocalDateTime.of(date, entryTime));
        entry.setScanType(ScanType.ENTRY);
        attendanceRecordRepository.save(entry);

        AttendanceRecord exit = new AttendanceRecord();
        exit.setEmployee(emp);
        exit.setScanDatetime(LocalDateTime.of(date, exitTime));
        exit.setScanType(ScanType.EXIT);
        attendanceRecordRepository.save(exit);
    }

    private void saveWorkingDays(Long companyId, int availableDays) {
        CloudWorkingDaysConfig config = new CloudWorkingDaysConfig();
        config.setCompanyId(companyId);
        config.setPeriodMonth(MONTH);
        config.setAvailableWorkingDays(availableDays);
        config.setUpdatedBy("admin");
        config.setUpdatedAt(Instant.now());
        workingDaysConfigRepository.save(config);
    }

    private void saveDayLevelConfig(Long companyId, LocalDate date, DayType dayType, boolean allStaffOt) {
        CloudDayLevelOTConfig config = new CloudDayLevelOTConfig();
        config.setCompanyId(companyId);
        config.setConfigDate(date);
        config.setDayType(dayType);
        config.setAllStaffOt(allStaffOt);
        config.setSetBy(1L);
        config.setSetAt(Instant.now());
        dayLevelOTConfigRepository.save(config);
    }

    private void saveOtAuth(Long companyId, String employeeCode, LocalDate date, boolean authorized) {
        CloudOtEmployeeAuthorization auth = new CloudOtEmployeeAuthorization();
        auth.setCompanyId(companyId);
        auth.setEmployeeCode(employeeCode);
        auth.setAuthDate(date);
        auth.setAuthorized(authorized);
        auth.setSetBy("admin");
        auth.setSetAt(Instant.now());
        otAuthorizationRepository.save(auth);
    }
}
