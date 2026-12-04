package com.familyfund.contribution.internal.dto.response;

import com.familyfund.contribution.api.dto.ContributionType;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of the contributions report (US-68): who gave what, how much money it is worth, and — for in-kind items —
 * the lifecycle state of the offering.
 *
 * <p>A row is exactly one {@code contributions} record, so a row carries either the cash columns or the in-kind
 * columns; {@link #contributionType()} says which. {@link #totalMonetaryValue()} is always the money value booked in
 * {@code contributions.total_monetary_value}, which is the column that feeds the report totals.</p>
 *
 * @param contributionId      {@code contributions.contribution_id}
 * @param contributionDate    when the contribution was recorded
 * @param eventId             event the contribution belongs to
 * @param eventName           event name, resolved in one batch for the page
 * @param memberId            contributor ({@code contributions.payer_member_id})
 * @param memberFullName      contributor full name — "họ tên người dâng cúng"
 * @param branchId            contributor's branch
 * @param branchName          contributor's branch name
 * @param contributionType    {@code Cash} or {@code InKind}
 * @param cashAmount          {@code cash_contributions.amount} (cash rows only)
 * @param paymentMethod       {@code Cash} / {@code BankTransfer} (cash rows only)
 * @param receiptNumber       receipt number of the child row (both types issue one)
 * @param itemName            {@code in_kind_contributions.item_name} (in-kind rows only)
 * @param quantity            quantity of the offering (in-kind rows only)
 * @param unit                unit of measure, e.g. {@code "kg"}, {@code "mâm"} (in-kind rows only)
 * @param estimatedValue      value estimated before conversion (in-kind rows only)
 * @param convertedMonetaryValue converted value used for accounting (in-kind rows only)
 * @param conversionMethod    {@code BtcBenchmark} / {@code Invoice} / {@code Agreement} (in-kind rows only)
 * @param inKindStatus        {@code Pending} / {@code Consumed} / {@code Returned} / {@code AddedToCommonAssets}
 * @param totalMonetaryValue  money total of this row, the same value used by the report summary
 */
public record ContributionReportRow(
        String contributionId,
        Instant contributionDate,
        String eventId,
        String eventName,
        String memberId,
        String memberFullName,
        String branchId,
        String branchName,
        ContributionType contributionType,
        BigDecimal cashAmount,
        String paymentMethod,
        String receiptNumber,
        String itemName,
        BigDecimal quantity,
        String unit,
        BigDecimal estimatedValue,
        BigDecimal convertedMonetaryValue,
        String conversionMethod,
        String inKindStatus,
        BigDecimal totalMonetaryValue
) {}
