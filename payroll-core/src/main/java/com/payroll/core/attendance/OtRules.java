package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;

import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

public final class OtRules {

    private OtRules() {}

    /**
     * Per-employee OT gate. On working days (weekday and Saturday) ticks are ignored and everyone
     * earns OT (OT-02 decision 3). Peeling keeps the old gate: the feature is out of scope for
     * OT-04 and is due to be removed. On Sundays and holidays, once any employee has a row for the
     * date, only employees with an explicit "Yes" earn OT.
     */
    public static boolean isOtAuthorized(DayInput input) {
        if (ticksIgnored(input)) {
            return true;
        }
        if (input.isAnyPerEmployeeSwitchSetToday()) {
            return Boolean.TRUE.equals(input.getPerEmployeeOtAuthorized());
        }
        return true;
    }

    private static boolean ticksIgnored(DayInput input) {
        return switch (input.getDayType()) {
            case SATURDAY -> true;
            case WEEKDAY  -> input.getCategory() != EmployeeCategory.PEELING;
            case SUNDAY, MERCANTILE_HOLIDAY, SPECIAL -> false;
        };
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
