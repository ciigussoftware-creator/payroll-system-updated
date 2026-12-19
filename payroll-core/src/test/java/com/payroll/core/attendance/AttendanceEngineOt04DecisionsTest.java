package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OT-04: the OT-02 owner decisions applied to the attendance engine, one test per acceptance
 * criterion. Decision numbers refer to the OT-02 decision record.
 *
 * <ul>
 *   <li>D1: Saturday pays a full day (07:25-13:20), OT after 13:20.</li>
 *   <li>D3: per-employee ticks and All Staff OT are ignored on weekdays and Saturdays.</li>
 *   <li>D12: holiday with All Staff OT off: only an explicit "Yes" earns OT; no rows = nobody.
 *       Holiday with All Staff OT on and Sunday are unchanged.</li>
 *   <li>D13: Saturday early arrival same as weekday: before 07:00 earns OT from arrival to 07:30.</li>
 * </ul>
 */
class AttendanceEngineOt04DecisionsTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 8);

    private final AttendanceEngine engine = new AttendanceEngine();

    /**
     * @param anyRowsToday     true when any employee has a tick row for the date
     * @param thisEmployeeTick this employee's row: TRUE = "Yes", FALSE = "No", null = no row
     */
    private DayResult classify(DayType dayType, boolean allStaffOt,
                               boolean anyRowsToday, Boolean thisEmployeeTick,
                               int inH, int inM, int outH, int outM) {
        return engine.classifyDay(new DayInput(
                EmployeeCategory.STANDARD,
                DATE,
                dayType,
                List.of(new Scan(DATE.atTime(inH, inM), ScanType.ENTRY),
                        new Scan(DATE.atTime(outH, outM), ScanType.EXIT)),
                allStaffOt,
                thisEmployeeTick,
                anyRowsToday,
                AttendanceConstants.STANDARD_BREAK_SCHEDULE));
    }

    private static void assertFullDay(DayResult r, int otMinutes) {
        assertThat(r.getDayClassification()).isEqualTo(DayClassification.FULL_DAY);
        assertThat(r.getDayCredit()).isEqualByComparingTo("1");
        assertThat(r.getOtMinutes()).isEqualTo(otMinutes);
    }

    private static void assertOtDay(DayResult r, int otMinutes) {
        assertThat(r.getDayClassification()).isEqualTo(DayClassification.OT_DAY);
        assertThat(r.getDayCredit()).isEqualByComparingTo("0");
        assertThat(r.getOtMinutes()).isEqualTo(otMinutes);
    }

    private static void assertNothing(DayResult r) {
        assertThat(r.getDayCredit()).isEqualByComparingTo("0");
        assertThat(r.getOtMinutes()).isZero();
    }

    @Nested
    @DisplayName("Weekday: ticks ignored (D3)")
    class Weekday {

        @Test
        @DisplayName("T002 07:40-17:40, nobody ticked: 1 day + 1.0 h (unchanged)")
        void nobodyTicked_unchanged() {
            assertFullDay(classify(DayType.WEEKDAY, false, false, null, 7, 40, 17, 40), 60);
        }

        @Test
        @DisplayName("only T001 ticked: T002 (no row) still gets 1 day + 1.0 h")
        void onlyOtherEmployeeTicked_stillEarnsOt() {
            assertFullDay(classify(DayType.WEEKDAY, false, true, null, 7, 40, 17, 40), 60);
        }

        @Test
        @DisplayName("T002 has an explicit No: still gets 1 day + 1.0 h")
        void explicitNo_stillEarnsOt() {
            assertFullDay(classify(DayType.WEEKDAY, false, true, Boolean.FALSE, 7, 40, 17, 40), 60);
        }

        @Test
        @DisplayName("All Staff OT on is ignored: same 1 day + 1.0 h")
        void allStaffOtOn_ignored() {
            assertFullDay(classify(DayType.WEEKDAY, true, true, null, 7, 40, 17, 40), 60);
        }

        @Test
        @DisplayName("early arrival 06:30-16:00: 1 day + 1.0 h, also when others are ticked")
        void earlyArrival_unchanged_evenWithTicks() {
            assertFullDay(classify(DayType.WEEKDAY, false, false, null, 6, 30, 16, 0), 60);
            assertFullDay(classify(DayType.WEEKDAY, false, true, null, 6, 30, 16, 0), 60);
        }
    }

    @Nested
    @DisplayName("Saturday: full day, ticks ignored (D1, D3), early arrival earns OT (D13)")
    class Saturday {

        @Test
        @DisplayName("07:30-13:20: 1 day + 0 OT")
        void onTime_fullDayNoOt() {
            assertFullDay(classify(DayType.SATURDAY, false, false, null, 7, 30, 13, 20), 0);
        }

        @Test
        @DisplayName("06:30-13:20: 1 day + 1.0 h")
        void arrive0630_oneHourOt() {
            assertFullDay(classify(DayType.SATURDAY, false, false, null, 6, 30, 13, 20), 60);
        }

        @Test
        @DisplayName("06:59-13:20: 1 day + 0.5 h (31 min floored to 30)")
        void arrive0659_halfHourOt() {
            assertFullDay(classify(DayType.SATURDAY, false, false, null, 6, 59, 13, 20), 30);
        }

        @Test
        @DisplayName("07:00-13:20: 1 day + 0 OT (07:00 is not early)")
        void arrive0700_noOt() {
            assertFullDay(classify(DayType.SATURDAY, false, false, null, 7, 0, 13, 20), 0);
        }

        @Test
        @DisplayName("06:30-14:20: 1 day + 2.0 h (1 h before 07:30, 1 h after 13:20)")
        void arrive0630_leave1420_twoHoursOt() {
            assertFullDay(classify(DayType.SATURDAY, false, false, null, 6, 30, 14, 20), 120);
        }

        @Test
        @DisplayName("explicit No on a Saturday is ignored: 07:30-15:00 still 1 day + 1.5 h")
        void explicitNo_ignored() {
            assertFullDay(classify(DayType.SATURDAY, false, true, Boolean.FALSE, 7, 30, 15, 0), 90);
        }

        @Test
        @DisplayName("explicit No is ignored for early arrival too: 06:30-13:20 = 1 day + 1.0 h")
        void explicitNo_earlyArrival_ignored() {
            assertFullDay(classify(DayType.SATURDAY, false, true, Boolean.FALSE, 6, 30, 13, 20), 60);
        }
    }

    @Nested
    @DisplayName("Holiday (D12)")
    class Holiday {

        @Test
        @DisplayName("All Staff OT on, T002 has Yes, 07:40-17:40: 0 days, 9.0 h (unchanged)")
        void allStaffOtOn_yesRow_unchanged() {
            assertOtDay(classify(DayType.MERCANTILE_HOLIDAY, true, true, Boolean.TRUE, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("OT-03: All Staff OT on, rows exist but none for this employee: all hours are OT")
        void allStaffOtOn_noRowForThisEmployee_paid() {
            assertOtDay(classify(DayType.MERCANTILE_HOLIDAY, true, true, null, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("OT-03: All Staff OT on, no rows at all: everyone who works gets all hours as OT")
        void allStaffOtOn_noRows_paid() {
            assertOtDay(classify(DayType.MERCANTILE_HOLIDAY, true, false, null, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("OT-03: All Staff OT on, explicit No: nothing for that employee")
        void allStaffOtOn_explicitNo_zero() {
            assertOtDay(classify(DayType.MERCANTILE_HOLIDAY, true, true, Boolean.FALSE, 7, 40, 17, 40), 0);
        }

        @Test
        @DisplayName("All Staff OT off, T001 has Yes: all hours are OT")
        void allStaffOtOff_yesRow_allHoursOt() {
            assertOtDay(classify(DayType.MERCANTILE_HOLIDAY, false, true, Boolean.TRUE, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("All Staff OT off, only T001 ticked: T002 (no row) gets nothing")
        void allStaffOtOff_otherEmployeeTicked_nothing() {
            assertNothing(classify(DayType.MERCANTILE_HOLIDAY, false, true, null, 7, 40, 17, 40));
        }

        @Test
        @DisplayName("All Staff OT off, explicit No: nothing")
        void allStaffOtOff_explicitNo_nothing() {
            assertNothing(classify(DayType.MERCANTILE_HOLIDAY, false, true, Boolean.FALSE, 7, 40, 17, 40));
        }

        @Test
        @DisplayName("All Staff OT off, no rows: nobody paid (unchanged)")
        void allStaffOtOff_noRows_nothing() {
            assertNothing(classify(DayType.MERCANTILE_HOLIDAY, false, false, null, 7, 40, 17, 40));
        }
    }

    @Nested
    @DisplayName("Sunday: same rule as a holiday (OT-03, owner decision Q1a)")
    class Sunday {

        @Test
        @DisplayName("All Staff OT on (also the default for an unconfigured Sunday), no rows: all hours are OT")
        void allStaffOtOn_noRows_allHoursOt() {
            assertOtDay(classify(DayType.SUNDAY, true, false, null, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("All Staff OT on, rows exist but none for this employee: all hours are OT")
        void allStaffOtOn_otherEmployeeHasNo_paid() {
            assertOtDay(classify(DayType.SUNDAY, true, true, null, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("All Staff OT on, explicit No: 0")
        void allStaffOtOn_explicitNo_zero() {
            assertOtDay(classify(DayType.SUNDAY, true, true, Boolean.FALSE, 7, 40, 17, 40), 0);
        }

        @Test
        @DisplayName("All Staff OT off, rows exist, none for this employee: 0")
        void allStaffOtOff_otherEmployeeTicked_zero() {
            assertOtDay(classify(DayType.SUNDAY, false, true, null, 7, 40, 17, 40), 0);
        }

        @Test
        @DisplayName("All Staff OT off, this employee has Yes: all hours are OT")
        void allStaffOtOff_yesRow_allHoursOt() {
            assertOtDay(classify(DayType.SUNDAY, false, true, Boolean.TRUE, 7, 40, 17, 40), 540);
        }

        @Test
        @DisplayName("All Staff OT off, no rows: nobody paid")
        void allStaffOtOff_noRows_zero() {
            assertOtDay(classify(DayType.SUNDAY, false, false, null, 7, 40, 17, 40), 0);
        }
    }
}
