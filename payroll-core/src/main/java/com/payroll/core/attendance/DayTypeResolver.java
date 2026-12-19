package com.payroll.core.attendance;

import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * Turns a stored day-level config's day type into the attendance engine's day type. Shared by the
 * web payroll calculation and the desktop statutory calculation so the two cannot drift apart.
 *
 * <p>The stored enum ({@link com.payroll.core.entity.DayType}) has no SATURDAY value, so the
 * OT Switch screen saves Saturdays as WEEKDAY. A stored WEEKDAY on a Saturday therefore resolves
 * to SATURDAY, which pays a full day for 07:25-13:20 (OT-02 decision 1).
 */
public final class DayTypeResolver {

    private DayTypeResolver() {}

    /**
     * @param date      the calendar date
     * @param storedType the saved day-level config's day type, or null when the date has no config
     */
    public static DayType resolve(LocalDate date, com.payroll.core.entity.DayType storedType) {
        if (storedType == null) {
            return fromCalendar(date);
        }
        return switch (storedType) {
            case SUNDAY             -> DayType.SUNDAY;
            case MERCANTILE_HOLIDAY -> DayType.MERCANTILE_HOLIDAY;
            case SPECIAL            -> DayType.SPECIAL;
            case WEEKDAY            -> date.getDayOfWeek() == DayOfWeek.SATURDAY ? DayType.SATURDAY : DayType.WEEKDAY;
        };
    }

    /**
     * The All Staff OT flag the engine should use for a date. A saved config's flag wins. With no
     * saved config, a Sunday defaults to on (everyone who works earns OT, as it always has) and any
     * other day to off. Matches the web OT screen's derived default.
     *
     * @param storedAllStaffOt the saved config's flag, or null when the date has no config
     */
    public static boolean allStaffOtOn(LocalDate date, Boolean storedAllStaffOt) {
        if (storedAllStaffOt != null) {
            return storedAllStaffOt;
        }
        return date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    /** True for days where per-employee ticks decide OT: Sunday and holiday. */
    public static boolean isRestDay(DayType dayType) {
        return dayType == DayType.SUNDAY || dayType == DayType.MERCANTILE_HOLIDAY;
    }

    private static DayType fromCalendar(LocalDate date) {
        return switch (date.getDayOfWeek()) {
            case SUNDAY   -> DayType.SUNDAY;
            case SATURDAY -> DayType.SATURDAY;
            default       -> DayType.WEEKDAY;
        };
    }
}
