package com.familyfund.finance.internal.repository;

import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.internal.entity.ExpenseSettlementVoucher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA repository for {@link ExpenseSettlementVoucher} (US-54).
 */
@Repository
public interface ExpenseSettlementVoucherRepository extends JpaRepository<ExpenseSettlementVoucher, String> {

    Optional<ExpenseSettlementVoucher> findByAdvanceVoucherId(String advanceVoucherId);

    @Query("SELECT settlement.advanceVoucherId FROM ExpenseSettlementVoucher settlement WHERE settlement.settlementVoucherId = :id")
    Optional<String> findAdvanceVoucherIdBySettlementId(@Param("id") String settlementVoucherId);

    Optional<ExpenseSettlementVoucher> findBySettlementVoucherIdAndClanId(String settlementVoucherId, String clanId);

    List<ExpenseSettlementVoucher> findAllByClanIdOrderByCreatedAtDesc(String clanId);

    List<ExpenseSettlementVoucher> findAllByClanIdAndStatusOrderByCreatedAtDesc(String clanId, ExpenseSettlementStatus status);
}
