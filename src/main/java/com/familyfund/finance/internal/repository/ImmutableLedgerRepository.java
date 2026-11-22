package com.familyfund.finance.internal.repository;

import com.familyfund.finance.internal.entity.ImmutableLedger;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Repository interface for `immutable_ledgers` (US-13, US-58).
 */
@Repository
public interface ImmutableLedgerRepository extends JpaRepository<ImmutableLedger, String> {

    @Query("""
            SELECT l FROM ImmutableLedger l
            WHERE l.clanId = :clanId
            ORDER BY l.createdAt DESC, l.transactionId DESC
            LIMIT 1
            """)
    Optional<ImmutableLedger> findLatestByClanId(@Param("clanId") String clanId);

    Optional<ImmutableLedger> findByEventIdAndTransactionType(String eventId, String transactionType);

    List<ImmutableLedger> findAllByClanIdOrderByCreatedAtDesc(String clanId);

    List<ImmutableLedger> findAllByEventIdOrderByCreatedAtDesc(String eventId);
}
