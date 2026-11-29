package com.familyfund.finance.internal.dto.request;

import jakarta.validation.constraints.Size;

public record SendSettlementReminderRequest(
        @Size(max = 2000, message = "Nội dung đôn đốc tối đa 2000 ký tự") String customMessage
) {}
