package com.familyfund.event.api;

import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.event.api.dto.RegistrationSummaryDto;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Public query service provided by the Event module for cross-module consumption.
 */
public interface EventQueryService {

    /**
     * Finds summary of an event by ID.
     */
    Optional<EventSummaryDto> findEventSummary(String eventId);

    /**
     * Checks if the event is closed.
     */
    boolean isEventClosed(String eventId);

    /**
     * Gets active (non-read-only) contextual roles held by a member for a given event.
     * Kept for backward compatibility with write-path authorization checks.
     */
    Set<EventRole> getMemberRolesInEvent(String eventId, String memberId);

    /**
     * Gets active (non-read-only) contextual roles held by a member for write/mutation operations
     * on an event that has not been closed (S4-02).
     */
    default Set<EventRole> getActiveWriteRolesInEvent(String eventId, String memberId) {
        return getMemberRolesInEvent(eventId, memberId);
    }

    /**
     * Gets all contextual roles held by a member for read-only inspection and post-closure US-15
     * adjustment proposals, including assignments marked {@code isReadOnly = true} after event closure (S4-02).
     */
    default Set<EventRole> getMemberRolesInEventForRead(String eventId, String memberId) {
        return getMemberRolesInEvent(eventId, memberId);
    }

    /**
     * Retrieves aggregated attendee and meal metrics for an event (US-06).
     */
    Optional<RegistrationSummaryDto> getRegistrationSummary(String eventId);

    /**
     * Finds summary of an event task by ID for cross-module advance vouchers (US-46).
     */
    Optional<com.familyfund.event.api.dto.EventTaskSummaryDto> findTaskSummary(String taskId);

    /**
     * Resolves member IDs of all event personnel / organizers (HeadOfOrganizer, OrganizerMember, EventTreasurer)
     * for a given event (US-48).
     */
    Set<String> findOrganizerMemberIds(String eventId);

    /**
     * Resolves member IDs of event treasurers (EventTreasurer) for a given event (US-54).
     */
    default Set<String> findTreasurerMemberIds(String eventId) {
        return Set.of();
    }

    /**
     * Checks whether a member currently holds a specific contextual event role (e.g., {@code EventTreasurer})
     * in any event belonging to the specified clan (US-60).
     */
    boolean hasEventRoleInClan(String clanId, String memberId, EventRole eventRole);

    /**
     * Batch-resolves event names for a collection of event IDs (US-62).
     *
     * @param eventIds collection of event IDs
     * @return map of eventId to eventName
     */
    Map<String, String> findEventNamesByIds(Collection<String> eventIds);

    /**
     * Lists the IDs of every event of one clan.
     *
     * <p>Report endpoints across modules need to scope their own tables by tenant; since those tables only carry
     * {@code event_id} (US-68), the caller resolves the clan's events here instead of joining {@code events}
     * through the {@code event} module's internals.</p>
     *
     * @param clanId tenant clan
     * @return event ids of the clan; empty when the clan has no event
     */
    List<String> findEventIdsByClan(String clanId);
}
