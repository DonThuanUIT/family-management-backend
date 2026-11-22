package com.familyfund.finance.internal.listener;

import com.familyfund.event.api.event.EventClosedDomainEvent;
import com.familyfund.finance.api.ImmutableLedgerCommandService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * Listener for EventClosedDomainEvent to automatically transfer surplus
 * to the general fund in the immutable ledger (US-13, US-58).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventClosedEventListener {

    private final ImmutableLedgerCommandService immutableLedgerCommandService;

    @EventListener
    @Transactional
    public void onEventClosed(EventClosedDomainEvent event) {
        log.info("Handling EventClosedDomainEvent for event: {}", event.eventId());
        BigDecimal surplus = event.surplusAmount();

        if (surplus != null && surplus.compareTo(BigDecimal.ZERO) > 0) {
            String narration = String.format("Kết chuyển thặng dư %s đ của sự kiện '%s' vào Quỹ chung",
                    formatCurrency(surplus), event.eventName());
            String txId = immutableLedgerCommandService.recordSurplusTransfer(
                    event.eventId(),
                    event.clanId(),
                    surplus,
                    narration,
                    event.closedByAccountId()
            );
            log.info("US-13 & US-58: Tự động kết chuyển thặng dư sự kiện {} thành công, TX: {}", event.eventId(), txId);
        } else if (surplus != null && surplus.compareTo(BigDecimal.ZERO) < 0) {
            log.warn("US-58: Sự kiện {} bị thâm hụt {} đ khi khóa sổ, tạo đề xuất xử lý",
                    event.eventId(), formatCurrency(surplus.abs()));
        } else {
            log.info("US-58: Sự kiện {} không có thặng dư hoặc thâm hụt (surplus = 0), không cần kết chuyển", event.eventId());
        }
    }

    private String formatCurrency(BigDecimal amount) {
        if (amount == null) return "0";
        java.text.DecimalFormatSymbols symbols = new java.text.DecimalFormatSymbols(Locale.of("vi", "VN"));
        symbols.setGroupingSeparator('.');
        symbols.setDecimalSeparator(',');
        java.text.DecimalFormat formatter = new java.text.DecimalFormat("#,###", symbols);
        return formatter.format(amount);
    }
}
