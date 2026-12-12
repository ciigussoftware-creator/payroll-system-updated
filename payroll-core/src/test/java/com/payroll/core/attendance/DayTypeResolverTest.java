package com.payroll.core.attendance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DayTypeResolverTest {

    private static final LocalDate SATURDAY = LocalDate.of(2026, 12, 12);
    private static final LocalDate SUNDAY   = LocalDate.of(2026, 12, 13);
    private static final LocalDate TUESDAY  = LocalDate.of(2026, 12, 8);

    @Test
    @DisplayName("OT-02 D1: Saturday saved as WEEKDAY by the OT Switch screen resolves to SATURDAY")
    void saturday_savedAsWeekday_resolvesToSaturday() {
        assertThat(DayTypeResolver.resolve(SATURDAY, com.payroll.core.entity.DayType.WEEKDAY))
                .isEqualTo(DayType.SATURDAY);
    }

    @Test
    @DisplayName("Saturday with no saved row resolves to SATURDAY (unchanged)")
    void saturday_noRow_resolvesToSaturday() {
        assertThat(DayTypeResolver.resolve(SATURDAY, null)).isEqualTo(DayType.SATURDAY);
    }

    @Test
    @DisplayName("Saturday saved as a holiday stays a holiday")
    void saturday_savedAsHoliday_staysHoliday() {
        assertThat(DayTypeResolver.resolve(SATURDAY, com.payroll.core.entity.DayType.MERCANTILE_HOLIDAY))
                .isEqualTo(DayType.MERCANTILE_HOLIDAY);
    }

    @Test
    @DisplayName("weekday saved as WEEKDAY stays WEEKDAY")
    void weekday_savedAsWeekday_staysWeekday() {
        assertThat(DayTypeResolver.resolve(TUESDAY, com.payroll.core.entity.DayType.WEEKDAY))
                .isEqualTo(DayType.WEEKDAY);
    }

    @Test
    @DisplayName("no saved row: calendar decides")
    void noRow_calendarDecides() {
        assertThat(DayTypeResolver.resolve(TUESDAY, null)).isEqualTo(DayType.WEEKDAY);
        assertThat(DayTypeResolver.resolve(SUNDAY, null)).isEqualTo(DayType.SUNDAY);
    }

    @Test
    @DisplayName("saved SUNDAY and SPECIAL are kept as saved")
    void savedSundayAndSpecial_kept() {
        assertThat(DayTypeResolver.resolve(SUNDAY, com.payroll.core.entity.DayType.SUNDAY))
                .isEqualTo(DayType.SUNDAY);
        assertThat(DayTypeResolver.resolve(TUESDAY, com.payroll.core.entity.DayType.SPECIAL))
                .isEqualTo(DayType.SPECIAL);
    }
}
