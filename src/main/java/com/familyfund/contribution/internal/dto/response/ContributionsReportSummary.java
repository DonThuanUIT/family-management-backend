package com.familyfund.contribution.internal.dto.response;

import java.math.BigDecimal;

/**
 * Totals of the contributions report over the whole filtered set — not only the page being returned (US-68).
 *
 * <p>Cash and in-kind are reported separately because they answer different questions ("how much money came in" vs
 * "how much value arrived as offerings"), while {@code grandTotal} is the number the treasurer books.</p>
 *
 * @param contributionCount number of contributions matching the filter
 * @param cashCount         how many of them are cash / bank transfer
 * @param inKindCount       how many of them are in-kind offerings
 * @param cashTotal         sum of money contributions
 * @param inKindTotal       sum of converted in-kind values
 * @param grandTotal        {@code cashTotal + inKindTotal}
 */
public record ContributionsReportSummary(
        long contributionCount,
        long cashCount,
        long inKindCount,
        BigDecimal cashTotal,
        BigDecimal inKindTotal,
        BigDecimal grandTotal
) {}
