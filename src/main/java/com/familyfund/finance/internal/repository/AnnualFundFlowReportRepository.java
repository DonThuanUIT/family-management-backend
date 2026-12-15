package com.familyfund.finance.internal.repository;

import com.familyfund.finance.internal.entity.ImmutableLedger;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

/**
 * Truy vấn tổng hợp Sổ cái theo năm (US-71): dòng tiền quỹ của từng năm tài chính.
 *
 * <p>Năm được xác định theo giờ Việt Nam ({@code Asia/Ho_Chi_Minh}), không theo UTC, để một giao dịch lúc 23:30 ngày
 * 31/12 giờ VN không bị tính sang năm sau.</p>
 *
 * <p>Quy ước dấu trong {@code immutable_ledgers} (do các service ghi sổ quy định):</p>
 * <ul>
 *   <li>{@code SurplusTransfer} — thặng dư (hoặc âm nếu thâm hụt) của một sự kiện được kết chuyển vào quỹ.</li>
 *   <li>{@code CommonFundDisbursement} — chi từ quỹ chung, lưu dạng số <b>âm</b>.</li>
 *   <li>{@code AdjustmentTransaction} — bút toán bù trừ, dấu theo hướng điều chỉnh.</li>
 *   <li>{@code OpeningBalanceCarryForward} — bút toán khoá số dư đầu kỳ, {@code amount = 0}, chỉ mang
 *       {@code running_balance} và đánh dấu năm đã được kiểm toán chốt sổ.</li>
 * </ul>
 */
public interface AnnualFundFlowReportRepository extends Repository<ImmutableLedger, String> {

    /** Tổng hợp dòng tiền của một năm tài chính. */
    interface AnnualFundFlowProjection {
        Integer getYear();

        BigDecimal getTotalIncome();

        BigDecimal getTotalExpense();

        BigDecimal getEventSurplusTotal();

        BigDecimal getCommonFundExpense();

        BigDecimal getAdjustmentTotal();

        Integer getEntryCount();

        Integer getEventCount();

        Boolean getSealed();
    }

    /** Số dư cuối kỳ của một năm (theo bản ghi mới nhất trong năm). */
    interface AnnualClosingBalanceProjection {
        Integer getYear();

        BigDecimal getClosingBalance();
    }

    /** Một điểm trên biểu đồ đường biến động số dư Quỹ chung theo tháng. */
    interface MonthlyBalanceProjection {
        String getPeriod();

        Integer getYear();

        Integer getMonth();

        BigDecimal getIncome();

        BigDecimal getExpense();

        BigDecimal getClosingBalance();
    }

    /**
     * Chuỗi tháng để vẽ biểu đồ đường: thu/chi trong tháng và số dư cuối tháng (bút toán mới nhất của tháng).
     *
     * <p>Cùng quy ước năm/tháng theo giờ Việt Nam và cùng quy ước dấu với phần tổng hợp theo năm, nên điểm cuối của
     * đường trùng đúng số dư cuối kỳ của năm tương ứng.</p>
     */
    @Query(value = """
            WITH monthly AS (
                SELECT
                    date_trunc('month', created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS month_start,
                    COALESCE(SUM(CASE WHEN amount > 0 THEN amount ELSE 0 END), 0) AS income,
                    COALESCE(SUM(CASE WHEN amount < 0 THEN -amount ELSE 0 END), 0) AS expense
                FROM immutable_ledgers
                WHERE clan_id = :clanId
                GROUP BY date_trunc('month', created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')
            ),
            closing AS (
                SELECT DISTINCT ON (date_trunc('month', created_at AT TIME ZONE 'Asia/Ho_Chi_Minh'))
                    date_trunc('month', created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS month_start,
                    running_balance AS closing_balance
                FROM immutable_ledgers
                WHERE clan_id = :clanId
                ORDER BY date_trunc('month', created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') ASC,
                         created_at DESC,
                         transaction_id DESC
            )
            SELECT
                to_char(monthly.month_start, 'YYYY-MM') AS period,
                CAST(EXTRACT(YEAR FROM monthly.month_start) AS integer) AS year,
                CAST(EXTRACT(MONTH FROM monthly.month_start) AS integer) AS month,
                monthly.income AS income,
                monthly.expense AS expense,
                closing.closing_balance AS closingBalance
            FROM monthly
            JOIN closing ON closing.month_start = monthly.month_start
            ORDER BY monthly.month_start
            """, nativeQuery = true)
    List<MonthlyBalanceProjection> findMonthlyBalances(@Param("clanId") String clanId);

    @Query(value = """
            SELECT
                y.year AS year,
                y.totalIncome AS totalIncome,
                y.totalExpense AS totalExpense,
                y.eventSurplusTotal AS eventSurplusTotal,
                y.commonFundExpense AS commonFundExpense,
                y.adjustmentTotal AS adjustmentTotal,
                y.entryCount AS entryCount,
                y.eventCount AS eventCount,
                EXISTS (
                    SELECT 1 FROM ledger_annual_audits laa
                    WHERE laa.clan_id = :clanId
                      AND laa.audit_year = y.year
                      AND laa.audit_status = 'Matched'
                ) AS sealed
            FROM (
                SELECT
                    CAST(EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS integer) AS year,
                    COALESCE(SUM(CASE WHEN amount > 0 THEN amount ELSE 0 END), 0) AS totalIncome,
                    COALESCE(SUM(CASE WHEN amount < 0 THEN -amount ELSE 0 END), 0) AS totalExpense,
                    COALESCE(SUM(CASE WHEN transaction_type = 'SurplusTransfer' THEN amount ELSE 0 END), 0) AS eventSurplusTotal,
                    COALESCE(SUM(CASE WHEN transaction_type = 'CommonFundDisbursement' THEN -amount ELSE 0 END), 0) AS commonFundExpense,
                    COALESCE(SUM(CASE WHEN transaction_type = 'AdjustmentTransaction' THEN amount ELSE 0 END), 0) AS adjustmentTotal,
                    CAST(COUNT(*) AS integer) AS entryCount,
                    CAST(COUNT(DISTINCT CASE WHEN transaction_type = 'SurplusTransfer' THEN event_id END) AS integer) AS eventCount
                FROM immutable_ledgers
                WHERE clan_id = :clanId
                GROUP BY EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')
            ) y
            ORDER BY y.year
            """, nativeQuery = true)
    List<AnnualFundFlowProjection> aggregateByYear(@Param("clanId") String clanId);

    @Query(value = """
            SELECT DISTINCT ON (EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh'))
                CAST(EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS integer) AS year,
                running_balance AS closingBalance
            FROM immutable_ledgers
            WHERE clan_id = :clanId
            ORDER BY EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') ASC,
                     created_at DESC,
                     transaction_id DESC
            """, nativeQuery = true)
    List<AnnualClosingBalanceProjection> findClosingBalancesByYear(@Param("clanId") String clanId);
}