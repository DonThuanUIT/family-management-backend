package com.familyfund.event.internal.dto.response;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Một dòng của bảng kê chứng từ tài chính sự kiện (US-70): đủ cột mà màn hình "Báo cáo Chứng từ Tài chính Sự kiện"
 * hiển thị — loại chứng từ, mã phiếu, ngày lập, người liên quan, số tiền, trạng thái tất toán.
 *
 * @param voucherType       {@code Advance} (phiếu tạm ứng) / {@code Contribution} (phiếu thu công đức) / {@code Settlement} (phiếu chi quyết toán)
 * @param voucherId         khoá của chứng từ gốc
 * @param voucherCode       mã phiếu in trên chứng từ (số biên lai với phiếu thu, mã tạm ứng/quyết toán với phiếu chi)
 * @param issuedAt          ngày lập / ngày ghi nhận
 * @param relatedPersonId   thành viên liên quan (người nhận tạm ứng hoặc người dâng cúng)
 * @param relatedPersonName họ tên người liên quan
 * @param amount            số tiền của chứng từ
 * @param status            trạng thái của chứng từ (giá trị gốc trong CSDL, đã suy ra cho phiếu tạm ứng)
 * @param settled           {@code true} khi chứng từ đã tất toán (phiếu chi {@code Valid}/{@code Settled}, tạm ứng đã có phiếu chi)
 * @param referenceLabel    hạng mục công việc (tạm ứng/quyết toán) hoặc tên sự kiện (phiếu thu)
 * @param paymentMethod     {@code Cash} / {@code BankTransfer} với phiếu thu tiền mặt; {@code null} với loại khác
 * @param notes             ghi chú (cam kết của phiếu tạm ứng, tên hiện vật, ghi chú quyết toán)
 * @param invoiceUrl        đường dẫn hoá đơn đính kèm của phiếu chi
 * @param settlementDeadline hạn quyết toán của phiếu tạm ứng (để tính trạng thái quá hạn)
 */
public record FinancialVoucherRow(
        String voucherType,
        String voucherId,
        String voucherCode,
        Instant issuedAt,
        String relatedPersonId,
        String relatedPersonName,
        BigDecimal amount,
        String status,
        boolean settled,
        String referenceLabel,
        String paymentMethod,
        String notes,
        String invoiceUrl,
        Instant settlementDeadline
) {}