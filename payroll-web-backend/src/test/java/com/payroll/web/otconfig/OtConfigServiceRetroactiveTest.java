package com.payroll.web.otconfig;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** OT-06: "past" follows the factory's calendar, not the server's UTC clock. */
class OtConfigServiceRetroactiveTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");

    @Test
    void yesterdayInColomboIsRetroactiveWhileUtcIsStillOnIt() {
        // 02:00 on 10 Dec in Colombo is 20:30 on 9 Dec in UTC.
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T20:30:00Z"), ZoneOffset.UTC);

        assertThat(OtConfigService.isRetroactive(LocalDate.of(2026, 12, 9), clock, COLOMBO)).isTrue();
        assertThat(OtConfigService.isRetroactive(LocalDate.of(2026, 12, 10), clock, COLOMBO)).isFalse();
    }

    @Test
    void todayAndFutureAreNotRetroactive() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T06:00:00Z"), ZoneOffset.UTC);

        assertThat(OtConfigService.isRetroactive(LocalDate.of(2026, 12, 10), clock, COLOMBO)).isFalse();
        assertThat(OtConfigService.isRetroactive(LocalDate.of(2026, 12, 11), clock, COLOMBO)).isFalse();
        assertThat(OtConfigService.isRetroactive(LocalDate.of(2026, 11, 30), clock, COLOMBO)).isTrue();
    }
}
