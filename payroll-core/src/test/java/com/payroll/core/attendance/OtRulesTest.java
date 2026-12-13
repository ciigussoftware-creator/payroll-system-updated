package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OtRulesTest {

    // -------------------------------------------------------------------------
    // isOtAuthorized — per-employee gate
    // The gate applies on Sundays and holidays. OT-02 decision 3 moved these cases off WEEKDAY:
    // on working days ticks are ignored (see the working-day tests below).
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("gate (Sunday): switches set today, this employee TRUE → authorized")
    void gate_switchesSetToday_employeeTrue_authorized() {
        DayInput input = input(DayType.SUNDAY, true, Boolean.TRUE);
        assertThat(OtRules.isOtAuthorized(input)).isTrue();
    }

    @Test
    @DisplayName("gate (Sunday): switches set today, this employee FALSE → NOT authorized")
    void gate_switchesSetToday_employeeFalse_notAuthorized() {
        DayInput input = input(DayType.SUNDAY, true, Boolean.FALSE);
        assertThat(OtRules.isOtAuthorized(input)).isFalse();
    }

    @Test
    @DisplayName("gate (holiday): switches set today, this employee null → NOT authorized")
    void gate_switchesSetToday_employeeNull_notAuthorized() {
        DayInput input = input(DayType.MERCANTILE_HOLIDAY, true, null);
        assertThat(OtRules.isOtAuthorized(input)).isFalse();
    }

    @Test
    @DisplayName("gate (Sunday): no switches set today → authorized regardless of per-employee flag")
    void gate_noSwitchesSetToday_alwaysAuthorized() {
        DayInput input = input(DayType.SUNDAY, false, null);
        assertThat(OtRules.isOtAuthorized(input)).isTrue();
    }

    @Test
    @DisplayName("OT-02 D3: weekday ignores ticks: explicit No or no row while others are ticked → authorized")
    void weekday_ticksIgnored_authorized() {
        assertThat(OtRules.isOtAuthorized(input(DayType.WEEKDAY, true, Boolean.FALSE))).isTrue();
        assertThat(OtRules.isOtAuthorized(input(DayType.WEEKDAY, true, null))).isTrue();
    }

    @Test
    @DisplayName("OT-02 D3: Saturday ignores ticks: explicit No or no row while others are ticked → authorized")
    void saturday_ticksIgnored_authorized() {
        assertThat(OtRules.isOtAuthorized(input(DayType.SATURDAY, true, Boolean.FALSE))).isTrue();
        assertThat(OtRules.isOtAuthorized(input(DayType.SATURDAY, true, null))).isTrue();
    }

    @Test
    @DisplayName("Peeling on a weekday keeps the gate (out of OT-04 scope, OT-02 #9)")
    void peelingWeekday_gateStillApplies() {
        DayInput input = new DayInput(EmployeeCategory.PEELING, LocalDate.of(2026, 6, 18),
                DayType.WEEKDAY, List.of(), false, Boolean.FALSE, true, List.of());
        assertThat(OtRules.isOtAuthorized(input)).isFalse();
    }

    // -------------------------------------------------------------------------
    // floorToQuarterHour
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("floor: 317 → 315")
    void floor_317_to_315() {
        assertThat(OtRules.floorToQuarterHour(317)).isEqualTo(315);
    }

    @Test
    @DisplayName("floor: 314 → 300")
    void floor_314_to_300() {
        assertThat(OtRules.floorToQuarterHour(314)).isEqualTo(300);
    }

    @Test
    @DisplayName("floor: 300 → 300 (exact multiple, unchanged)")
    void floor_300_to_300() {
        assertThat(OtRules.floorToQuarterHour(300)).isEqualTo(300);
    }

    @Test
    @DisplayName("floor: 7 → 0")
    void floor_7_to_0() {
        assertThat(OtRules.floorToQuarterHour(7)).isEqualTo(0);
    }

    // -------------------------------------------------------------------------
    // breakMinutesInsideWindow
    // Break schedule: morning tea 10:00–10:20, lunch 12:30–13:00, afternoon tea 15:00–15:10
    // -------------------------------------------------------------------------

    private static final List<BreakPeriod> BREAKS = List.of(
            new BreakPeriod(LocalTime.of(10,  0), LocalTime.of(10, 20), "Morning tea"),
            new BreakPeriod(LocalTime.of(12, 30), LocalTime.of(13,  0), "Lunch"),
            new BreakPeriod(LocalTime.of(15,  0), LocalTime.of(15, 10), "Afternoon tea")
    );

    @Test
    @DisplayName("breaks: window 08:00–12:30 → morning tea only (lunch boundary excluded) = 20 min")
    void breaks_window_0800_1230_morningTeaOnly() {
        int result = OtRules.breakMinutesInsideWindow(
                LocalTime.of(8, 0), LocalTime.of(12, 30), BREAKS);
        assertThat(result).isEqualTo(20);
    }

    @Test
    @DisplayName("breaks: window 07:25–13:20 (Saturday) → morning tea + lunch = 50 min")
    void breaks_window_saturday_0725_1320_morningTeaAndLunch() {
        int result = OtRules.breakMinutesInsideWindow(
                LocalTime.of(7, 25), LocalTime.of(13, 20), BREAKS);
        assertThat(result).isEqualTo(50);
    }

    @Test
    @DisplayName("breaks: window 13:00–16:25 → afternoon tea (15:00–15:10) inside → 10 min deducted")
    void breaks_window_1300_1625_afternoonTeaOnly() {
        int result = OtRules.breakMinutesInsideWindow(
                LocalTime.of(13, 0), LocalTime.of(16, 25), BREAKS);
        assertThat(result).isEqualTo(10);
    }

    @Test
    @DisplayName("breaks: window 06:00–07:30 (pre-shift) → no breaks inside = 0 min")
    void breaks_window_preShift_0600_0730_none() {
        int result = OtRules.breakMinutesInsideWindow(
                LocalTime.of(6, 0), LocalTime.of(7, 30), BREAKS);
        assertThat(result).isEqualTo(0);
    }

    // -------------------------------------------------------------------------
    // builder helper
    // -------------------------------------------------------------------------

    private static DayInput input(DayType dayType,
                                  boolean anyPerEmployeeSwitchSetToday, Boolean perEmployeeOtAuthorized) {
        return new DayInput(
                EmployeeCategory.STANDARD,
                LocalDate.of(2026, 6, 18),
                dayType,
                List.of(),
                true,
                perEmployeeOtAuthorized,
                anyPerEmployeeSwitchSetToday,
                List.of()
        );
    }
}
