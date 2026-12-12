package com.payroll.core.attendance;

import com.payroll.core.entity.EmployeeCategory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

public class AttendanceEngine {

    private static final BigDecimal HALF  = new BigDecimal("0.5");
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private static final DayResult ABSENT_CLEAN =
            new DayResult(DayClassification.ABSENT, BigDecimal.ZERO, 0, BigDecimal.ZERO, Set.of());

    // OT_CLEAN removed — all OT-day paths now compute real OT minutes.

    private final SessionBuilder sessionBuilder = new SessionBuilder();

    public DayResult classifyDay(DayInput input) {
        SessionResult sr = sessionBuilder.buildSessions(input.getScans());

        if (sr.hasMissingClockOut()) {
            return new DayResult(
                    DayClassification.ABSENT,
                    BigDecimal.ZERO,
                    0,
                    BigDecimal.ZERO,
                    Set.of(DayFlag.MISSING_CLOCK_OUT));
        }

        if (sr.getSessions().isEmpty()) {
            return ABSENT_CLEAN;
        }

        return switch (input.getDayType()) {
            case SUNDAY             -> classifySunday(input, sr.getSessions());
            case SATURDAY           -> classifySaturday(input, sr.getSessions());
            case MERCANTILE_HOLIDAY -> classifyMercantileHoliday(input, sr.getSessions());
            case SPECIAL            -> ABSENT_CLEAN; // TODO: SPECIAL branch
            case WEEKDAY            -> input.getCategory() == EmployeeCategory.PEELING
                                        ? classifyPeeling(input, sr.getSessions())
                                        : classifyWeekday(input, sr.getSessions());
        };
    }

    private DayResult classifyPeeling(DayInput input, List<Session> sessions) {
        LocalDateTime firstEntry = sessions.get(0).getStart();
        LocalDateTime lastExit   = sessions.get(sessions.size() - 1).getEnd();
        Duration totalPresence   = Duration.between(firstEntry, lastExit);
        LocalDateTime midpoint   = firstEntry.plus(totalPresence.dividedBy(2));
        int raw = rawNetMinutes(input, midpoint, lastExit);
        int ot  = OtRules.floorToQuarterHour(raw);
        if (!OtRules.isOtAuthorized(input)) ot = 0;
        return fullDayResult(ot);
    }

    private DayResult classifyWeekday(DayInput input, List<Session> sessions) {
        LocalDateTime firstStart = sessions.get(0).getStart();
        LocalTime arrivalTime    = firstStart.toLocalTime();

        // Early arrival: entry strictly before the flex window (07:00). Pre-shift OT is conditional.
        if (arrivalTime.isBefore(AttendanceConstants.FLEX_ARRIVAL_START)) {
            return classifyWeekdayEarly(input, sessions, firstStart);
        }

        // Normal path (arrival within or after flex window)
        LocalDateTime shiftEnd = AttendanceConstants.shiftEnd(firstStart);

        // FULL_DAY: arrival session must run continuously through shiftEnd.
        // A gap (employee left and returned) disqualifies — only the first session's end is checked.
        if (!arrivalTime.isAfter(AttendanceConstants.FLEX_ARRIVAL_END)
                && !sessions.get(0).getEnd().isBefore(shiftEnd)) {
            return buildFullDayResult(input, firstStart, shiftEnd, sessions);
        }

        if (!arrivalTime.isAfter(AttendanceConstants.AM_HALF_ARRIVAL_END)
                && !sessions.get(0).getEnd().isBefore(firstStart.plus(AttendanceConstants.AM_HALF_DURATION))) {
            LocalDateTime creditEnd = firstStart.plus(AttendanceConstants.AM_HALF_DURATION);
            return buildHalfDayResult(input, DayClassification.HALF_DAY_AM, firstStart, creditEnd, sessions);
        }

        for (Session s : sessions) {
            LocalTime sStart = s.getStart().toLocalTime();
            if (!sStart.isBefore(AttendanceConstants.PM_HALF_START_EARLIEST)
                    && !sStart.isAfter(AttendanceConstants.PM_HALF_START_LATEST)
                    && !s.getEnd().isBefore(s.getStart().plus(AttendanceConstants.PM_HALF_DURATION))) {
                LocalDateTime creditEnd = s.getStart().plus(AttendanceConstants.PM_HALF_DURATION);
                return buildHalfDayResult(input, DayClassification.HALF_DAY_PM, s.getStart(), creditEnd, sessions);
            }
        }

        return absentWithPreShiftOt(input, sessions);
    }

    /**
     * Handles the case where the first session starts before 07:00.
     * Credit classification uses 07:00 as the effective start of the early session.
     * OT = worked minutes outside the earned credit span across all sessions.
     */
    private DayResult classifyWeekdayEarly(DayInput input, List<Session> sessions, LocalDateTime earlyStart) {
        LocalDate date           = earlyStart.toLocalDate();
        LocalDateTime adjStart   = date.atTime(AttendanceConstants.FLEX_ARRIVAL_START);    // 07:00
        LocalDateTime shiftBound = date.atTime(AttendanceConstants.SHIFT_START_BOUNDARY); // 07:30
        LocalDateTime shiftEnd   = AttendanceConstants.shiftEnd(adjStart);                // 16:00
        LocalDateTime earlyEnd   = sessions.get(0).getEnd();
        LocalDateTime lastEnd    = sessions.get(sessions.size() - 1).getEnd();

        // FULL_DAY: early session's portion from 07:00 runs through shiftEnd (16:00)
        if (!earlyEnd.isBefore(shiftEnd)) {
            int preOt  = computeNetOtMinutes(input, earlyStart, shiftBound);
            int postOt = computeNetOtMinutes(input, shiftEnd, lastEnd);
            return fullDayResult(preOt + postOt);
        }

        // AM_HALF: early session's portion from 07:00 lasts >= 4h15m
        // OT = everything outside the AM credit span [07:00, 07:00+4h15m]
        if (!earlyEnd.isBefore(adjStart.plus(AttendanceConstants.AM_HALF_DURATION))) {
            LocalDateTime creditEnd = adjStart.plus(AttendanceConstants.AM_HALF_DURATION);
            return buildHalfDayResult(input, DayClassification.HALF_DAY_AM, adjStart, creditEnd, sessions);
        }

        // PM_HALF: any session starts in [11:15, 11:45] and lasts >= 4h45m
        // OT = everything outside the PM credit span [pmStart, pmStart+4h45m]
        for (Session s : sessions) {
            LocalTime sStart = s.getStart().toLocalTime();
            if (!sStart.isBefore(AttendanceConstants.PM_HALF_START_EARLIEST)
                    && !sStart.isAfter(AttendanceConstants.PM_HALF_START_LATEST)
                    && !s.getEnd().isBefore(s.getStart().plus(AttendanceConstants.PM_HALF_DURATION))) {
                LocalDateTime creditEnd = s.getStart().plus(AttendanceConstants.PM_HALF_DURATION);
                return buildHalfDayResult(input, DayClassification.HALF_DAY_PM, s.getStart(), creditEnd, sessions);
            }
        }

        return absentWithPreShiftOt(input, sessions);
    }

    // -------------------------------------------------------------------------
    // Result builders
    // -------------------------------------------------------------------------

    private DayResult buildFullDayResult(DayInput input,
                                         LocalDateTime creditStart, LocalDateTime creditEnd,
                                         List<Session> sessions) {
        return fullDayResult(computeOtOutsideCredit(input, creditStart, creditEnd, sessions));
    }

    private DayResult buildHalfDayResult(DayInput input, DayClassification cls,
                                          LocalDateTime creditStart, LocalDateTime creditEnd,
                                          List<Session> sessions) {
        return halfDayResult(cls, computeOtOutsideCredit(input, creditStart, creditEnd, sessions));
    }

    private DayResult fullDayResult(int otMinutes) {
        BigDecimal otHours = BigDecimal.valueOf(otMinutes).divide(SIXTY, 2, RoundingMode.HALF_UP);
        return new DayResult(DayClassification.FULL_DAY, BigDecimal.ONE, otMinutes, otHours, Set.of());
    }

    private DayResult halfDayResult(DayClassification cls, int otMinutes) {
        BigDecimal otHours = BigDecimal.valueOf(otMinutes).divide(SIXTY, 2, RoundingMode.HALF_UP);
        return new DayResult(cls, HALF, otMinutes, otHours, Set.of());
    }

    // -------------------------------------------------------------------------
    // OT computation
    // -------------------------------------------------------------------------

    /**
     * Sum of worked session minutes falling outside [creditStart, creditEnd],
     * with break deduction per sub-window, then a single 15-min floor and auth gate.
     */
    private int computeOtOutsideCredit(DayInput input,
                                        LocalDateTime creditStart, LocalDateTime creditEnd,
                                        List<Session> sessions) {
        int totalRaw = 0;
        for (Session s : sessions) {
            if (s.getStart().isBefore(creditStart)) {
                LocalDateTime otEnd = s.getEnd().isBefore(creditStart) ? s.getEnd() : creditStart;
                totalRaw += rawNetMinutes(input, s.getStart(), otEnd);
            }
            if (s.getEnd().isAfter(creditEnd)) {
                LocalDateTime otStart = s.getStart().isAfter(creditEnd) ? s.getStart() : creditEnd;
                totalRaw += rawNetMinutes(input, otStart, s.getEnd());
            }
        }
        int ot = OtRules.floorToQuarterHour(totalRaw);
        return OtRules.isOtAuthorized(input) ? ot : 0;
    }

    /**
     * ABSENT result with pre-shift OT: sums each session's slice before SHIFT_START_BOUNDARY (07:30),
     * deducts breaks, floors the total to 15 min, applies auth gate. dayCredit is always 0.
     */
    private DayResult absentWithPreShiftOt(DayInput input, List<Session> sessions) {
        LocalDateTime boundary = sessions.get(0).getStart().toLocalDate()
                .atTime(AttendanceConstants.SHIFT_START_BOUNDARY);
        int totalRaw = 0;
        for (Session s : sessions) {
            if (s.getStart().isBefore(boundary)) {
                LocalDateTime otEnd = s.getEnd().isBefore(boundary) ? s.getEnd() : boundary;
                totalRaw += rawNetMinutes(input, s.getStart(), otEnd);
            }
        }
        int ot = OtRules.floorToQuarterHour(totalRaw);
        if (!OtRules.isOtAuthorized(input)) ot = 0;
        BigDecimal otHours = BigDecimal.valueOf(ot).divide(SIXTY, 2, RoundingMode.HALF_UP);
        return new DayResult(DayClassification.ABSENT, BigDecimal.ZERO, ot, otHours, Set.of());
    }

    /** Raw session minutes in [start, end] minus breaks — no floor, no auth gate. */
    private int rawNetMinutes(DayInput input, LocalDateTime start, LocalDateTime end) {
        if (!end.isAfter(start)) return 0;
        int raw = (int) Duration.between(start, end).toMinutes();
        raw -= OtRules.breakMinutesInsideWindow(start.toLocalTime(), end.toLocalTime(),
                input.getBreakSchedule());
        return Math.max(raw, 0);
    }

    /** Net OT minutes for a single window: raw − breaks, floored, zeroed if unauthorized.
     *  Used by the early-arrival FULL_DAY pre/post-shift path only. */
    private int computeNetOtMinutes(DayInput input, LocalDateTime windowStart, LocalDateTime windowEnd) {
        if (!windowEnd.isAfter(windowStart)) return 0;
        int raw = (int) Duration.between(windowStart, windowEnd).toMinutes();
        raw -= OtRules.breakMinutesInsideWindow(
                windowStart.toLocalTime(), windowEnd.toLocalTime(), input.getBreakSchedule());
        raw = OtRules.floorToQuarterHour(raw);
        return OtRules.isOtAuthorized(input) ? raw : 0;
    }

    // -------------------------------------------------------------------------
    // Non-weekday branches
    // -------------------------------------------------------------------------

    private DayResult classifySunday(DayInput input, List<Session> sessions) {
        return otDayResult(computeAllSessionsOt(input, sessions));
    }

    private DayResult classifySaturday(DayInput input, List<Session> sessions) {
        LocalTime arrival  = sessions.get(0).getStart().toLocalTime();
        LocalTime lastExit = sessions.get(sessions.size() - 1).getEnd().toLocalTime();

        if (!arrival.isAfter(AttendanceConstants.FLEX_ARRIVAL_END)
                && !lastExit.isBefore(AttendanceConstants.SATURDAY_END)) {
            LocalDateTime firstStart = sessions.get(0).getStart();
            LocalDateTime creditEnd  = firstStart.toLocalDate().atTime(AttendanceConstants.SATURDAY_END);

            if (arrival.isBefore(AttendanceConstants.FLEX_ARRIVAL_START)) {
                // OT-02 decision 13: early arrival works like a weekday (classifyWeekdayEarly):
                // OT from arrival to 07:30 plus time after SATURDAY_END, each window floored separately.
                LocalDateTime shiftBound = firstStart.toLocalDate().atTime(AttendanceConstants.SHIFT_START_BOUNDARY);
                LocalDateTime lastEnd    = sessions.get(sessions.size() - 1).getEnd();
                int preOt  = computeOtOutsideCredit(input, shiftBound, lastEnd, sessions);  // before 07:30 only
                int postOt = computeOtOutsideCredit(input, firstStart, creditEnd, sessions); // after 13:20 only
                return fullDayResult(preOt + postOt);
            }

            // FULL_DAY: credit 1.0, OT = any time worked past SATURDAY_END
            return buildFullDayResult(input, firstStart, creditEnd, sessions);
        }

        if (arrival.isAfter(AttendanceConstants.FLEX_ARRIVAL_END)) {
            return otDayResult(computeAllSessionsOt(input, sessions));
        }

        // TODO: arrived on time but left before SATURDAY_END — no business rule yet
        return ABSENT_CLEAN;
    }

    private DayResult classifyMercantileHoliday(DayInput input, List<Session> sessions) {
        // OT-02 decision 12: with All Staff OT off, only an explicit "Yes" earns OT; nobody
        // ticked = nobody paid. With All Staff OT on, the per-employee gate applies as before.
        if (!input.isDayLevelOtOn() && !Boolean.TRUE.equals(input.getPerEmployeeOtAuthorized())) {
            return ABSENT_CLEAN;
        }
        return otDayResult(computeAllSessionsOt(input, sessions));
    }

    private DayResult otDayResult(int otMinutes) {
        BigDecimal otHours = BigDecimal.valueOf(otMinutes).divide(SIXTY, 2, RoundingMode.HALF_UP);
        return new DayResult(DayClassification.OT_DAY, BigDecimal.ZERO, otMinutes, otHours, Set.of());
    }

    /** Sum of all session worked minutes (break-adjusted), floored to 15 min, auth-gated. */
    private int computeAllSessionsOt(DayInput input, List<Session> sessions) {
        int totalRaw = 0;
        for (Session s : sessions) {
            totalRaw += rawNetMinutes(input, s.getStart(), s.getEnd());
        }
        int ot = OtRules.floorToQuarterHour(totalRaw);
        return OtRules.isOtAuthorized(input) ? ot : 0;
    }
}
