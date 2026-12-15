package com.familyfund.event.internal.anniversary;

import com.familyfund.genealogy.api.dto.LunarDateDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the stored lunar anniversary string and resolves it to solar dates (US-40).
 *
 * <p>{@code members.death_date_lunar} is written by US-27 as {@code "dd/MM Can Chi"} (or
 * {@code "dd/MM Nhuận Can Chi"} for a leap month), e.g. {@code "15/02 Giáp Thìn"}. This component turns that back
 * into {@code (day, month, leap)} and then looks for the solar date whose lunar rendering matches.</p>
 *
 * <p><b>Why the search is a window and not a calendar year.</b> A lunar date does not stay inside one solar year:
 * lunar month 12 falls in January or February of the <i>next</i> solar year, and lunar month 1 can fall in the last
 * days of the previous one. Scanning {@code [01/01, 31/12]} of a single solar year therefore loses every anniversary
 * in lunar months 11–12 — the reminder simply never fires. The search here walks a window around the reference day
 * ({@code [today - 400, today + 400]} by default), which always contains the next occurrence.</p>
 *
 * <p><b>Leap months.</b> A leap-month anniversary ({@code "15/02 Nhuận …"}) only exists in lunar years that actually
 * have that leap month — roughly once every three years. In the other years the anniversary is celebrated on the
 * ordinary month of the same number, which is the customary practice; returning "no anniversary this year" would mean
 * the family is never reminded. {@link #resolveNextOccurrence} encodes that fallback explicitly, while
 * {@link #resolveSolarDate} keeps the strict behaviour for callers that need an exact match.</p>
 */
@Slf4j
@Component
public class LunarAnniversaryResolver {

    /** {@code dd/MM [Nhuận] Can Chi} — the format produced by {@code VietnameseLunarDate.toShortAnniversaryString()}. */
    private static final Pattern ANNIVERSARY_PATTERN =
            Pattern.compile("^\\s*(\\d{1,2})\\s*/\\s*(\\d{1,2})\\s*(Nhuận|Nhuan)?\\b.*$", Pattern.CASE_INSENSITIVE);

    /**
     * Half-width of the search window used by {@link #resolveNextOccurrence}.
     *
     * <p>400 days is comfortably more than one lunar year (354–384 days) plus the drift between the lunar and the
     * solar calendar, so the window always contains at least one occurrence of every lunar day/month pair.</p>
     */
    public static final int DEFAULT_SEARCH_DAYS = 400;

    /** A lunar day/month parsed out of the stored string. */
    public record LunarAnniversary(int day, int month, boolean leap) {}

    /**
     * One resolved occurrence of an anniversary.
     *
     * @param solarDate solar date the anniversary falls on
     * @param leapMonth {@code true} when this occurrence is the leap month itself, {@code false} when a leap-month
     *                  anniversary fell back to the ordinary month (see the class comment)
     */
    public record Occurrence(LocalDate solarDate, boolean leapMonth) {}

    /**
     * @param deathDateLunar stored string, e.g. {@code "15/02 Giáp Thìn"}
     * @return the parsed anniversary, or empty when the string is missing or does not start with {@code dd/MM}
     */
    public Optional<LunarAnniversary> parse(String deathDateLunar) {
        // Intentionally NOT cached: the resolver is a stateless component and the pass touches few members.
        if (deathDateLunar == null || deathDateLunar.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = ANNIVERSARY_PATTERN.matcher(deathDateLunar);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        int day = Integer.parseInt(matcher.group(1));
        int month = Integer.parseInt(matcher.group(2));
        if (day < 1 || day > 30 || month < 1 || month > 12) {
            return Optional.empty();
        }
        boolean leap = matcher.group(3) != null;
        return Optional.of(new LunarAnniversary(day, month, leap));
    }

    /**
     * Finds the solar date in {@code year} whose lunar date equals the anniversary exactly.
     *
     * <p>Kept for callers that need an exact calendar match. Prefer {@link #resolveNextOccurrence} for reminder
     * logic: this method cannot see an occurrence that belongs to the neighbouring solar year.</p>
     *
     * @param anniversary parsed lunar anniversary
     * @param year        solar year to resolve in
     * @param converter   lunar converter (from {@code genealogy::api})
     * @return the solar date of the anniversary in that year, or empty when the year has no such lunar day
     */
    public Optional<LocalDate> resolveSolarDate(LunarAnniversary anniversary, int year,
                                                LunarCalendarPort converter) {
        if (anniversary == null) {
            return Optional.empty();
        }
        LocalDate cursor = LocalDate.of(year, 1, 1);
        LocalDate end = LocalDate.of(year, 12, 31);
        while (!cursor.isAfter(end)) {
            if (matches(converter.convertSolarToLunar(cursor), anniversary, anniversary.leap())) {
                return Optional.of(cursor);
            }
            cursor = cursor.plusDays(1);
        }
        return Optional.empty();
    }

    /**
     * Finds the next occurrence of the anniversary on or after {@code from}, searching
     * {@code ±DEFAULT_SEARCH_DAYS} days around it.
     *
     * <p>Resolution order:</p>
     * <ol>
     *   <li>an exact match (same day, month and leap flag) — the normal case;</li>
     *   <li>for a leap-month anniversary in a lunar year without that leap month, the ordinary month of the same
     *       number, so the family is still reminded;</li>
     *   <li>nothing, when the stored day does not exist in that month of any nearby lunar year (e.g. day 30 of a
     *       29-day month in every year of the window).</li>
     * </ol>
     *
     * @param anniversary parsed lunar anniversary
     * @param from        first day that may be returned (normally the reference day of the pass)
     * @param converter   lunar converter (from {@code genealogy::api})
     * @return the next occurrence, or empty when the window has none
     */
    public Optional<Occurrence> resolveNextOccurrence(LunarAnniversary anniversary, LocalDate from,
                                                      LunarCalendarPort converter) {
        return resolveNextOccurrence(anniversary, from, DEFAULT_SEARCH_DAYS, converter);
    }

    /**
     * Same as {@link #resolveNextOccurrence(LunarAnniversary, LocalDate, LunarCalendarPort)} with an explicit window.
     */
    public Optional<Occurrence> resolveNextOccurrence(LunarAnniversary anniversary, LocalDate from, int searchDays,
                                                      LunarCalendarPort converter) {
        if (anniversary == null || from == null) {
            return Optional.empty();
        }
        int halfWindow = Math.max(searchDays, 1);

        // Pass 1: exact match (leap flag as stored). Pass 2: leap-month fallback to the ordinary month.
        Optional<LocalDate> exact = scan(anniversary, from, halfWindow, anniversary.leap(), converter);
        if (exact.isPresent()) {
            return Optional.of(new Occurrence(exact.get(), anniversary.leap()));
        }
        if (!anniversary.leap()) {
            return Optional.empty();
        }
        Optional<LocalDate> fallback = scan(anniversary, from, halfWindow, false, converter);
        return fallback.map(date -> new Occurrence(date, false));
    }

    /**
     * Every occurrence of the anniversary inside {@code [from, to]}, in chronological order.
     *
     * <p>Used by the read-side API to answer "which anniversaries fall in the next N days" without assuming that a
     * lunar date maps into the current solar year.</p>
     */
    public List<Occurrence> resolveOccurrencesInWindow(LunarAnniversary anniversary, LocalDate from, LocalDate to,
                                                       LunarCalendarPort converter) {
        List<Occurrence> occurrences = new ArrayList<>();
        if (anniversary == null || from == null || to == null || to.isBefore(from)) {
            return occurrences;
        }
        LocalDate cursor = from;
        while (!cursor.isAfter(to)) {
            LunarDateDto lunar = converter.convertSolarToLunar(cursor);
            if (matches(lunar, anniversary, anniversary.leap())) {
                occurrences.add(new Occurrence(cursor, anniversary.leap()));
            } else if (anniversary.leap() && matches(lunar, anniversary, false)) {
                // leap-month anniversary in a year without that leap month: the ordinary month is the celebration
                occurrences.add(new Occurrence(cursor, false));
            } else if (matchesLastDayOfShortMonth(lunar, anniversary, cursor, converter)) {
                // giỗ 30 of a 29-day month: celebrated on the last day, per custom
                occurrences.add(new Occurrence(cursor, anniversary.leap()));
            }
            cursor = cursor.plusDays(1);
        }
        return occurrences;
    }

    /**
     * Giỗ on day 30 of a lunar month that has only 29 days in this lunar year.
     *
     * <p>Vietnamese custom celebrates the anniversary on the last day of the month in that case (giỗ "ngày 30" làm
     * vào ngày 29 khi tháng thiếu). Without this, such an anniversary would never fire in roughly half the years.
     * The check is deliberately narrow: the stored day is 30, the candidate is the last day of the same lunar month,
     * and the next solar day starts a new lunar month.</p>
     */
    private boolean matchesLastDayOfShortMonth(LunarDateDto lunar, LunarAnniversary anniversary, LocalDate solarDate,
                                               LunarCalendarPort converter) {
        if (lunar == null || anniversary.day() != 30 || lunar.day() != 29
                || lunar.month() != anniversary.month() || lunar.leap() != anniversary.leap()) {
            return false;
        }
        LunarDateDto next = converter.convertSolarToLunar(solarDate.plusDays(1));
        return next != null && next.month() != lunar.month();
    }

    /**
     * First matching day at or after {@code from}, then (only if the window is shorter than a lunar year) the tail of
     * the previous cycle before {@code from}.
     */
    private Optional<LocalDate> scan(LunarAnniversary anniversary, LocalDate from, int halfWindow,
                                     boolean requireLeap, LunarCalendarPort converter) {
        LocalDate end = from.plusDays(halfWindow);
        LocalDate cursor = from;
        while (!cursor.isAfter(end)) {
            LunarDateDto lunar = converter.convertSolarToLunar(cursor);
            if (matches(lunar, anniversary, requireLeap)
                    || matchesLastDayOfShortMonth(lunar, anniversary, cursor, converter)) {
                return Optional.of(cursor);
            }
            cursor = cursor.plusDays(1);
        }
        LocalDate start = from.minusDays(halfWindow);
        cursor = start;
        while (cursor.isBefore(from)) {
            LunarDateDto lunar = converter.convertSolarToLunar(cursor);
            if (matches(lunar, anniversary, requireLeap)
                    || matchesLastDayOfShortMonth(lunar, anniversary, cursor, converter)) {
                return Optional.of(cursor);
            }
            cursor = cursor.plusDays(1);
        }
        return Optional.empty();
    }

    private static boolean matches(LunarDateDto lunar, LunarAnniversary anniversary, boolean requireLeap) {
        return lunar != null
                && lunar.day() == anniversary.day()
                && lunar.month() == anniversary.month()
                && lunar.leap() == requireLeap;
    }
}