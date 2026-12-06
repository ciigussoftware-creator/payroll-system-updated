package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Characterization of how the day-level All Staff OT flag ({@code dayLevelOtOn}) is used by the
 * engine today. Kept separate from {@link AttendanceEngineTest} (the authority for attendance
 * rules) because the weekday behaviour below is pending a business decision under OT-02:
 * if All Staff OT on a weekday is meant to make the whole day OT, this test changes with the code.
 */
class AttendanceEngineOtSwitchCharacterizationTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 8);

    private final AttendanceEngine engine = new AttendanceEngine();

    private DayInput input(DayType dayType, boolean dayLevelOtOn) {
        return new DayInput(
                EmployeeCategory.STANDARD,
                DATE,
                dayType,
                List.of(new Scan(DATE.atTime(7, 40), ScanType.ENTRY),
                        new Scan(DATE.atTime(17, 40), ScanType.EXIT)),
                dayLevelOtOn,
                null,
                false,
                AttendanceConstants.STANDARD_BREAK_SCHEDULE);
    }

    @Test
    void weekday_allStaffOtOn_isIgnored_identicalToOff() {
        DayResult off = engine.classifyDay(input(DayType.WEEKDAY, false));
        DayResult on  = engine.classifyDay(input(DayType.WEEKDAY, true));

        // 07:40 arrival -> shift ends 16:40 -> full day + 60 min OT, with or without the flag
        assertThat(off.getDayClassification()).isEqualTo(DayClassification.FULL_DAY);
        assertThat(off.getDayCredit()).isEqualByComparingTo("1");
        assertThat(off.getOtMinutes()).isEqualTo(60);

        assertThat(on.getDayClassification()).isEqualTo(off.getDayClassification());
        assertThat(on.getDayCredit()).isEqualByComparingTo(off.getDayCredit());
        assertThat(on.getOtMinutes()).isEqualTo(off.getOtMinutes());
    }

    @Test
    void mercantileHoliday_allStaffOtOn_sameTimesBecomeAllOt() {
        DayResult r = engine.classifyDay(input(DayType.MERCANTILE_HOLIDAY, true));

        // 600 min - (20 + 30 + 10) min breaks = 540 min, zero day credit
        assertThat(r.getDayClassification()).isEqualTo(DayClassification.OT_DAY);
        assertThat(r.getDayCredit()).isEqualByComparingTo("0");
        assertThat(r.getOtMinutes()).isEqualTo(540);
        assertThat(r.getOtHoursDecimal()).isEqualByComparingTo("9.00");
    }
}
