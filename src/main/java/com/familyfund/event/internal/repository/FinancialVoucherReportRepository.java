package com.familyfund.event.internal.repository;

import com.familyfund.event.internal.entity.Event;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Truy vấn bảng kê chứng từ tài chính của một sự kiện (US-70).
 *
 * <p>Gom ba loại chứng từ trong **một** truy vấn, cùng bộ cột để tầng service chỉ việc sắp xếp và tính cân đối:</p>
 * <ul>
 *   <li><b>Advance</b> — phiếu tạm ứng ({@code advance_vouchers}) kèm trạng thái quyết toán suy ra từ phiếu chi và hạn
 *       quyết toán.</li>
 *   <li><b>Contribution</b> — phiếu thu công đức ({@code contributions} + {@code cash_contributions} /
 *       {@code in_kind_contributions}).</li>
 *   <li><b>Settlement</b> — phiếu chi quyết toán ({@code expense_settlement_vouchers}).</li>
 * </ul>
 *
 * <p>Vì sao native SQL ở module {@code event}: đây là cách US-14/US-52 đã đọc cùng các bảng này (xem
 * {@code EventTaskRepository}, {@code EventRepository}) — báo cáo cần dữ liệu của cả {@code finance} và
 * {@code contribution} nhưng không được tạo phụ thuộc Java vòng giữa các module. Truy vấn chỉ đọc, không ghi.</p>
 */
public interface FinancialVoucherReportRepository extends Repository<Event, String> {

    /**
     * Một dòng chứng từ đã chuẩn hoá về bộ cột chung của bảng kê.
     */
    interface FinancialVoucherProjection {
        String getVoucherType();

        String getVoucherId();

        String getVoucherCode();

        Instant getIssuedAt();

        String getRelatedPersonId();

        String getRelatedPersonName();

        BigDecimal getAmount();

        String getStatus();

        String getReferenceLabel();

        String getPaymentMethod();

        String getNotes();

        String getInvoiceUrl();

        Instant getSettlementDeadline();
    }

    /**
     * Bảng kê chứng từ của một sự kiện, mới nhất trước.
     *
     * <p>Trạng thái tạm ứng được suy ra: đã có phiếu chi ⇒ trạng thái của phiếu chi; chưa có mà quá hạn ⇒ {@code Overdue};
     * còn lại ⇒ {@code PendingSettlement}. Phiếu thu hiện vật đã trả lại ({@code Returned}) vẫn được liệt kê nhưng mang
     * đúng trạng thái đó để người đọc thấy vì sao nó không được tính vào tổng thu.</p>
     */
    @Query(value = """
            SELECT * FROM (
                SELECT
                    'Advance' AS voucherType,
                    av.advance_voucher_id AS voucherId,
                    av.advance_voucher_id AS voucherCode,
                    av.received_date AS issuedAt,
                    av.recipient_member_id AS relatedPersonId,
                    m.full_name AS relatedPersonName,
                    av.advance_amount AS amount,
                    CASE
                        WHEN esv.settlement_voucher_id IS NOT NULL THEN esv.status
                        WHEN av.status = 'DaTatToan' THEN 'DaTatToan'
                        WHEN av.settlement_deadline < CURRENT_TIMESTAMP THEN 'Overdue'
                        ELSE 'PendingSettlement'
                    END AS status,
                    et.task_name AS referenceLabel,
                    CAST(NULL AS varchar) AS paymentMethod,
                    av.commitment_notes AS notes,
                    CAST(NULL AS varchar) AS invoiceUrl,
                    av.settlement_deadline AS settlementDeadline
                FROM advance_vouchers av
                JOIN event_tasks et ON et.task_id = av.task_id
                LEFT JOIN members m ON m.member_id = av.recipient_member_id
                LEFT JOIN expense_settlement_vouchers esv ON esv.advance_voucher_id = av.advance_voucher_id
                WHERE et.event_id = :eventId
                  AND av.status <> 'DaHuy'

                UNION ALL

                SELECT
                    'Contribution' AS voucherType,
                    c.contribution_id AS voucherId,
                    COALESCE(cc.receipt_number, ikc.receipt_number, c.contribution_id) AS voucherCode,
                    c.contribution_date AS issuedAt,
                    c.payer_member_id AS relatedPersonId,
                    m.full_name AS relatedPersonName,
                    CASE WHEN c.contribution_type = 'Cash' THEN cc.amount ELSE ikc.converted_monetary_value END AS amount,
                    CASE
                        WHEN c.contribution_type = 'Cash' THEN 'Received'
                        ELSE COALESCE(ikc.processing_status, 'Pending')
                    END AS status,
                    e.event_name AS referenceLabel,
                    cc.payment_method AS paymentMethod,
                    ikc.item_name AS notes,
                    CAST(NULL AS varchar) AS invoiceUrl,
                    CAST(NULL AS timestamp with time zone) AS settlementDeadline
                FROM contributions c
                JOIN events e ON e.event_id = c.event_id
                LEFT JOIN cash_contributions cc ON cc.contribution_id = c.contribution_id
                LEFT JOIN in_kind_contributions ikc ON ikc.contribution_id = c.contribution_id
                LEFT JOIN members m ON m.member_id = c.payer_member_id
                WHERE c.event_id = :eventId

                UNION ALL

                SELECT
                    'Settlement' AS voucherType,
                    esv.settlement_voucher_id AS voucherId,
                    esv.settlement_voucher_id AS voucherCode,
                    COALESCE(esv.settled_at, esv.created_at) AS issuedAt,
                    av.recipient_member_id AS relatedPersonId,
                    m.full_name AS relatedPersonName,
                    esv.actual_expense_amount AS amount,
                    esv.status AS status,
                    et.task_name AS referenceLabel,
                    CAST(NULL AS varchar) AS paymentMethod,
                    esv.expense_notes AS notes,
                    esv.invoice_attachment_url AS invoiceUrl,
                    av.settlement_deadline AS settlementDeadline
                FROM expense_settlement_vouchers esv
                JOIN advance_vouchers av ON av.advance_voucher_id = esv.advance_voucher_id
                JOIN event_tasks et ON et.task_id = av.task_id
                LEFT JOIN members m ON m.member_id = av.recipient_member_id
                WHERE et.event_id = :eventId
            ) vouchers
            ORDER BY vouchers.issuedAt DESC, vouchers.voucherCode DESC
            """, nativeQuery = true)
    List<FinancialVoucherProjection> findVouchersByEventId(@Param("eventId") String eventId);

    /**
     * Tổng thu của sự kiện, cùng công thức với báo cáo minh bạch US-14 (hiện vật {@code Returned} không tính).
     */
    @Query(value = """
            SELECT
                COALESCE(SUM(CASE WHEN c.contribution_type = 'Cash' THEN cc.amount ELSE 0 END), 0) AS cashIncome,
                COALESCE(SUM(CASE WHEN c.contribution_type = 'InKind'
                                   AND (ikc.processing_status IS NULL OR ikc.processing_status <> 'Returned')
                                  THEN ikc.converted_monetary_value ELSE 0 END), 0) AS inKindIncome
            FROM contributions c
            LEFT JOIN cash_contributions cc ON cc.contribution_id = c.contribution_id
            LEFT JOIN in_kind_contributions ikc ON ikc.contribution_id = c.contribution_id
            WHERE c.event_id = :eventId
            """, nativeQuery = true)
    IncomeProjection summarizeIncome(@Param("eventId") String eventId);

    /** Tổng thu: tiền mặt + hiện vật quy đổi. */
    interface IncomeProjection {
        BigDecimal getCashIncome();

        BigDecimal getInKindIncome();
    }
}