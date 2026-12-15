package com.familyfund.event.internal.anniversary;

import org.junit.jupiter.api.Tag;

import com.familyfund.genealogy.api.dto.LunarDateDto;
import com.familyfund.genealogy.internal.util.VietnameseLunarCalendarConverter;
import com.familyfund.genealogy.internal.util.VietnameseLunarDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests of {@link LunarAnniversaryResolver} (US-40): parsing the stored {@code "dd/MM Can Chi"} string and
 * resolving it back to a solar date with the real US-27 converter.
 */
@Tag("unit")
class LunarAnniversaryResolverTest {

    private final LunarAnniversaryResolver resolver = new LunarAnniversaryResolver();
    private final VietnameseLunarCalendarConverter converter = new VietnameseLunarCalendarConverter();

    /** Adapter to the narrow port the resolver consumes (same mapping as {@code LunarCalendarServiceImpl}). */
    private LunarDateDto lunarOf(java.time.LocalDate solarDate) {
        VietnameseLunarDate lunar = converter.convertSolarToLunar(solarDate);
        return lunar == null ? null : LunarDateDto.builder()
                .day(lunar.day()).month(lunar.month()).year(lunar.year())
                .leap(lunar.leap()).canChi(lunar.canChiYear()).build();
    }

    @Test
    @DisplayName("parses the canonical anniversary string written by US-27")
    void parsesCanonicalString() {
        Optional<LunarAnniversaryResolver.LunarAnniversary> parsed = resolver.parse("15/02 Giáp Thìn");

        assertThat(parsed).isPresent();
        assertThat(parsed.get().day()).isEqualTo(15);
        assertThat(parsed.get().month()).isEqualTo(2);
        assertThat(parsed.get().leap()).isFalse();
    }

    @Test
    @DisplayName("parses a leap-month anniversary")
    void parsesLeapMonth() {
        Optional<LunarAnniversaryResolver.LunarAnniversary> parsed = resolver.parse("15/02 Nhuận Giáp Thìn");

        assertThat(parsed).isPresent();
        assertThat(parsed.get().leap()).isTrue();
    }

    @Test
    @DisplayName("tolerates padding, spacing and a missing Can Chi")
    void parsesLooseFormats() {
        assertThat(resolver.parse("5/2")).isPresent();
        assertThat(resolver.parse("  05 / 02  ")).isPresent();
        assertThat(resolver.parse("05/02")).map(LunarAnniversaryResolver.LunarAnniversary::day).hasValue(5);
    }

    @Test
    @DisplayName("rejects null, blank and unparsable strings")
    void rejectsInvalidStrings() {
        assertThat(resolver.parse(null)).isEmpty();
        assertThat(resolver.parse("   ")).isEmpty();
        assertThat(resolver.parse("ngày 15 tháng 2")).isEmpty();
    }

    @Test
    @DisplayName("rejects an out-of-range day or month")
    void rejectsOutOfRange() {
        assertThat(resolver.parse("31/02 Giáp Thìn")).isEmpty();
        assertThat(resolver.parse("15/13 Giáp Thìn")).isEmpty();
        assertThat(resolver.parse("00/02 Giáp Thìn")).isEmpty();
    }

    @Test
    @DisplayName("resolves the anniversary to a solar date in a given year")
    void resolvesSolarDate() {
        Optional<LocalDate> resolved = resolver.resolveSolarDate(
                new LunarAnniversaryResolver.LunarAnniversary(15, 2, false), 2026, this::lunarOf);

        assertThat(resolved).isPresent();
        // Invariants rather than a hardcoded calendar: the resolved day really is 15/02 lunar, and it sits in the
        // first half of 2026 (lunar month 2 always falls in Feb-Apr).
        assertThat(lunarOf(resolved.get()).day()).isEqualTo(15);
        assertThat(lunarOf(resolved.get()).month()).isEqualTo(2);
        assertThat(resolved.get().getYear()).isEqualTo(2026);
        assertThat(resolved.get().getMonthValue()).isBetween(2, 4);
    }

    @Test
    @DisplayName("resolved date really renders back to the same lunar day and month")
    void resolvedDateRoundTrips() {
        Optional<LocalDate> resolved = resolver.resolveSolarDate(
                new LunarAnniversaryResolver.LunarAnniversary(10, 3, false), 2027, this::lunarOf);

        assertThat(resolved).isPresent();
        var lunar = converter.convertSolarToLunar(resolved.get());
        assertThat(lunar.day()).isEqualTo(10);
        assertThat(lunar.month()).isEqualTo(3);
    }

    @Test
    @DisplayName("returns empty when the year has no such lunar day")
    void returnsEmptyWhenUnresolvable() {
        Optional<LocalDate> resolved = resolver.resolveSolarDate(
                new LunarAnniversaryResolver.LunarAnniversary(30, 2, true), 2026, this::lunarOf);

        // 2026 has no leap month 2 at all, so nothing matches.
        assertThat(resolved).isEmpty();
    }

    @Test
    @DisplayName("a null anniversary resolves to empty")
    void nullAnniversary() {
        assertThat(resolver.resolveSolarDate(null, 2026, this::lunarOf)).isEmpty();
    }

    // ------------------------------------------------------------------ window-based resolution (issue #283)

    @Test
    @DisplayName("lunar month 12 resolves into the NEXT solar year, which a year-scoped search would miss")
    void resolvesLunarMonthTwelveAcrossTheYearBoundary() {
        // 12/12 lunar of the 2025 lunar year falls in January 2026: the old "scan 01/01..31/12 of the solar year"
        // search looked in 2025 and 2026 separately and could not see it from a December reference day.
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(12, 12, false);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, LocalDate.of(2025, 12, 1), this::lunarOf);

        assertThat(occurrence).isPresent();
        var lunar = lunarOf(occurrence.get().solarDate());
        assertThat(lunar.day()).isEqualTo(12);
        assertThat(lunar.month()).isEqualTo(12);
        assertThat(occurrence.get().solarDate()).isAfterOrEqualTo(LocalDate.of(2025, 12, 1));
        assertThat(occurrence.get().solarDate()).isBefore(LocalDate.of(2026, 3, 1));
    }

    @Test
    @DisplayName("the next occurrence is never in the past, and is within one lunar year of the reference day")
    void nextOccurrenceIsForwardLooking() {
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(1, 1, false);
        LocalDate from = LocalDate.of(2026, 6, 15);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, from, this::lunarOf);

        assertThat(occurrence).isPresent();
        assertThat(occurrence.get().solarDate()).isAfterOrEqualTo(from);
        assertThat(occurrence.get().solarDate()).isBefore(from.plusDays(400));
        var lunar = lunarOf(occurrence.get().solarDate());
        assertThat(lunar.day()).isEqualTo(1);
        assertThat(lunar.month()).isEqualTo(1);
    }

    @Test
    @DisplayName("a leap-month anniversary falls back to the ordinary month when the year has no leap month")
    void leapMonthFallsBackToOrdinaryMonth() {
        // 2026 has no leap month 4 (Bính Ngọ); the anniversary must still be found on 15/04.
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(15, 4, true);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, LocalDate.of(2026, 1, 1), this::lunarOf);

        assertThat(occurrence).isPresent();
        assertThat(occurrence.get().leapMonth()).isFalse();
        var lunar = lunarOf(occurrence.get().solarDate());
        assertThat(lunar.day()).isEqualTo(15);
        assertThat(lunar.month()).isEqualTo(4);
        assertThat(lunar.leap()).isFalse();
    }

    @Test
    @DisplayName("a leap-month anniversary prefers the real leap month when the year has one")
    void leapMonthPrefersTheRealLeapMonth() {
        // 2025 (Ất Tỵ) has a leap month 6.
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(10, 6, true);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, LocalDate.of(2025, 1, 1), this::lunarOf);

        assertThat(occurrence).isPresent();
        assertThat(occurrence.get().leapMonth()).isTrue();
        assertThat(lunarOf(occurrence.get().solarDate()).leap()).isTrue();
    }

    @Test
    @DisplayName("an ordinary-month anniversary never matches a leap month")
    void ordinaryMonthDoesNotMatchLeapMonth() {
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(10, 6, false);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, LocalDate.of(2025, 1, 1), this::lunarOf);

        assertThat(occurrence).isPresent();
        assertThat(lunarOf(occurrence.get().solarDate()).leap()).isFalse();
    }

    @Test
    @DisplayName("giỗ day 30 of a 29-day lunar month is celebrated on the last day (#283)")
    void dayThirtyOfShortMonthFallsBackToTheLastDay() {
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(30, 2, false);

        Optional<LunarAnniversaryResolver.Occurrence> occurrence =
                resolver.resolveNextOccurrence(anniversary, LocalDate.of(2026, 1, 1), this::lunarOf);

        // 2026 lunar month 2 has 29 days: the anniversary is observed on the 29th, never skipped
        assertThat(occurrence).isPresent();
        var lunar = lunarOf(occurrence.get().solarDate());
        assertThat(lunar.month()).isEqualTo(2);
        assertThat(lunar.day()).isEqualTo(29);
        assertThat(lunarOf(occurrence.get().solarDate().plusDays(1)).month()).isNotEqualTo(2);
    }

    @Test
    @DisplayName("a null anniversary or reference day resolves to empty")
    void nullInputsResolveToEmpty() {
        assertThat(resolver.resolveNextOccurrence(null, LocalDate.of(2026, 1, 1), this::lunarOf)).isEmpty();
        assertThat(resolver.resolveNextOccurrence(
                new LunarAnniversaryResolver.LunarAnniversary(1, 1, false), null, this::lunarOf)).isEmpty();
    }

    @Test
    @DisplayName("the window scan lists every occurrence inside a date range")
    void listsOccurrencesInWindow() {
        var anniversary = new LunarAnniversaryResolver.LunarAnniversary(15, 8, false);

        var occurrences = resolver.resolveOccurrencesInWindow(
                anniversary, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), this::lunarOf);

        assertThat(occurrences).isNotEmpty();
        assertThat(occurrences).allSatisfy(occurrence -> {
            var lunar = lunarOf(occurrence.solarDate());
            assertThat(lunar.day()).isEqualTo(15);
            assertThat(lunar.month()).isEqualTo(8);
        });
        assertThat(occurrences).isSortedAccordingTo(
                java.util.Comparator.comparing(LunarAnniversaryResolver.Occurrence::solarDate));
    }
}
