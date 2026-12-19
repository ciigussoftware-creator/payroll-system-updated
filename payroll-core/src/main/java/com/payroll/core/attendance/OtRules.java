package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;

import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

public final class OtRules {

    private OtRules() {}

    /**
     * Per-employee OT gate.
     * <ul>
     *   <li>Weekday and Saturday: ticks are ignored, everyone earns OT (OT-02 decision 3). Peeling
     *       keeps the old gate: the feature is out of scope and is due to be removed.</li>
     *   <li>Sunday and holiday, All Staff OT on: everyone earns OT except employees with an
     *       explicit "No" (OT-03, owner decision Q1a for Sundays).</li>
     *   <li>Sunday and holiday, All Staff OT off: only employees with an explicit "Yes"
     *       (OT-02 decision 12).</li>
     * </ul>
     * A per-employee row is therefore an exception to the day's default, never a bulk list.
     */
    public static boolean isOtAuthorized(DayInput input) {
        Boolean thisEmployee = input.getPerEmployeeOtAuthorized();
        return switch (input.getDayType()) {
            case SATURDAY -> true;
            case WEEKDAY  -> input.getCategory() != EmployeeCategory.PEELING || legacyGate(input);
            case SUNDAY, MERCANTILE_HOLIDAY -> input.isDayLevelOtOn()
                    ? !Boolean.FALSE.equals(thisEmployee)
                    : Boolean.TRUE.equals(thisEmployee);
            case SPECIAL -> legacyGate(input);
        };
    }

    /** The pre-OT-03 gate: once any employee has a row for the date, only "Yes" rows earn OT. */
    private static boolean legacyGate(DayInput input) {
        if (input.isAnyPerEmployeeSwitchSetToday()) {
            return Boolean.TRUE.equals(input.getPerEmployeeOtAuthorized());
        }
        return true;
    }

    public static int floorToQuarterHour(int rawMinutes) {
        return (rawMinutes / 15) * 15;
    }

    public static int breakMinutesInsideWindow(
            LocalTime windowStart, LocalTime windowEnd, List<BreakPeriod> breaks) {
        int total = 0;
        for (BreakPeriod b : breaks) {
            LocalTime overlapStart = b.getStart().isAfter(windowStart) ? b.getStart() : windowStart;
            LocalTime overlapEnd   = b.getEnd().isBefore(windowEnd)    ? b.getEnd()   : windowEnd;
            if (overlapStart.isBefore(overlapEnd)) {
                total += (int) Duration.between(overlapStart, overlapEnd).toMinutes();
            }
        }
        return total;
    }
}
