package com.familyfund.event.internal.repository;

import com.familyfund.event.internal.entity.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface EventRepository extends JpaRepository<Event, String> {

    /** Serializes registration writes and capacity checks for one event. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Event e WHERE e.eventId = :eventId AND e.clanId = :clanId")
    Optional<Event> findForRegistrationUpdate(@Param("eventId") String eventId, @Param("clanId") String clanId);

    Optional<Event> findByEventIdAndClanId(String eventId, String clanId);

    List<Event> findAllByClanIdOrderByEventDatetimeDesc(String clanId);

    /**
     * Events of one clan whose start falls inside {@code [from, to)} — used by the US-40 anniversary matcher to know
     * whether the suggested "Đám giỗ" event already exists, without loading the whole event list of the clan.
     */
    @Query("""
            SELECT e FROM Event e
            WHERE e.clanId = :clanId
              AND e.eventDatetime >= :from
              AND e.eventDatetime < :to
            """)
    List<Event> findEventsInWindow(@Param("clanId") String clanId,
                                   @Param("from") java.time.Instant from,
                                   @Param("to") java.time.Instant to);

    boolean existsByEventIdAndClanId(String eventId, String clanId);

    @Query("""
        SELECT COALESCE(SUM(r.totalAttendees), 0)
        FROM FamilyRegistration r
        WHERE r.eventId = :eventId
          AND r.event.clanId = :clanId
          AND r.status != 'Cancelled'
    """)
    long sumActiveAttendeesByEventIdAndClanId(
            @Param("eventId") String eventId,
            @Param("clanId") String clanId);

    /**
     * Projection for batch active attendee counts per event.
     */
    interface EventAttendeeCountProjection {
        String getEventId();
        long getTotalAttendees();
    }

    @Query("""
        SELECT r.eventId AS eventId, COALESCE(SUM(r.totalAttendees), 0) AS totalAttendees
        FROM FamilyRegistration r
        WHERE r.eventId IN :eventIds
          AND r.event.clanId = :clanId
          AND r.status != 'Cancelled'
        GROUP BY r.eventId
    """)
    List<EventAttendeeCountProjection> sumActiveAttendeesByEventIdsAndClanId(
            @Param("eventIds") Collection<String> eventIds,
            @Param("clanId") String clanId);

    /**
     * Projection for US-14 transparency report: aggregated cash & in-kind contributions for an event.
     */
    interface EventContributionSummaryProjection {
        BigDecimal getTotalCashAmount();
        BigDecimal getCashDirectAmount();
        BigDecimal getBankTransferAmount();
        Integer getCashContributionCount();
        BigDecimal getTotalInKindConvertedValue();
        Integer getInKindContributionCount();
    }

    /**
     * Aggregates total cash contributions (broken down by Cash vs BankTransfer) and total converted monetary value
     * of non-returned in-kind contributions for a specific event (US-14).
     */
    @Query(value = """
            SELECT
                COALESCE(SUM(CASE WHEN c.contribution_type = 'Cash' THEN cc.amount ELSE 0 END), 0) AS totalCashAmount,
                COALESCE(SUM(CASE WHEN c.contribution_type = 'Cash' AND cc.payment_method = 'Cash' THEN cc.amount ELSE 0 END), 0) AS cashDirectAmount,
                COALESCE(SUM(CASE WHEN c.contribution_type = 'Cash' AND cc.payment_method = 'BankTransfer' THEN cc.amount ELSE 0 END), 0) AS bankTransferAmount,
                CAST(COUNT(DISTINCT CASE WHEN c.contribution_type = 'Cash' THEN cc.contribution_id END) AS integer) AS cashContributionCount,
                COALESCE(SUM(CASE WHEN c.contribution_type = 'InKind' AND (ikc.processing_status IS NULL OR ikc.processing_status <> 'Returned') THEN ikc.converted_monetary_value ELSE 0 END), 0) AS totalInKindConvertedValue,
                CAST(COUNT(DISTINCT CASE WHEN c.contribution_type = 'InKind' AND (ikc.processing_status IS NULL OR ikc.processing_status <> 'Returned') THEN ikc.contribution_id END) AS integer) AS inKindContributionCount
            FROM contributions c
            LEFT JOIN cash_contributions cc ON cc.contribution_id = c.contribution_id
            LEFT JOIN in_kind_contributions ikc ON ikc.contribution_id = c.contribution_id
            WHERE c.event_id = :eventId
            """, nativeQuery = true)
    EventContributionSummaryProjection aggregateContributionsByEventId(@Param("eventId") String eventId);

    /**
     * Events in RegistrationOpen whose registration deadline or event start time has passed.
     */
    @Query("""
            SELECT e FROM Event e
            WHERE e.status = com.familyfund.event.api.dto.EventStatus.RegistrationOpen
              AND (
                (e.registrationDeadline IS NOT NULL AND e.registrationDeadline <= :now)
                OR e.eventDatetime <= :now
              )
            """)
    java.util.List<Event> findRegistrationOpenPastCutoff(@Param("now") java.time.Instant now);

    /**
     * Events in RegistrationClosed whose scheduled start time has arrived.
     */
    @Query("""
            SELECT e FROM Event e
            WHERE e.status = com.familyfund.event.api.dto.EventStatus.RegistrationClosed
              AND e.eventDatetime <= :now
            """)
    java.util.List<Event> findRegistrationClosedReachedStart(@Param("now") java.time.Instant now);
}
