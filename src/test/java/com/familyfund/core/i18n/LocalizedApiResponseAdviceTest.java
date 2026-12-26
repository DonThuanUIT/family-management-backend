package com.familyfund.core.i18n;

import com.familyfund.core.dto.ApiResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.MediaType;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Tag("unit")
class LocalizedApiResponseAdviceTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void translatesApiResponseMessageAndErrorsForEnglishLocaleWithoutTouchingData() {
        BackendMessageTranslator translator = BackendMessageTranslator.withCustomMessages(Map.of(
                "Thao tác thành công", "Operation completed successfully",
                "Thiếu thông tin", "Missing required information"
        ));
        LocalizedApiResponseAdvice advice = new LocalizedApiResponseAdvice(translator);
        LocaleContextHolder.setLocale(Locale.forLanguageTag("en-US"));

        ApiResponse<Map<String, String>> response = ApiResponse.<Map<String, String>>builder()
                .success(false)
                .message("Thao tác thành công")
                .errors(Map.of("field", "Thiếu thông tin"))
                .data(Map.of("fullName", "Nguyễn Văn A"))
                .build();

        @SuppressWarnings("unchecked")
        ApiResponse<Map<String, String>> result = (ApiResponse<Map<String, String>>) advice.beforeBodyWrite(
                response, null, MediaType.APPLICATION_JSON, null, null, null
        );

        assertEquals("Operation completed successfully", result.getMessage());
        assertEquals(Map.of("field", "Missing required information"), result.getErrors());
        assertEquals("Nguyễn Văn A", result.getData().get("fullName"));
    }

    @Test
    void keepsVietnameseMessageWhenLocaleIsVietnamese() {
        BackendMessageTranslator translator = BackendMessageTranslator.withCustomMessages(Map.of(
                "Thao tác thành công", "Operation completed successfully"
        ));
        LocalizedApiResponseAdvice advice = new LocalizedApiResponseAdvice(translator);
        LocaleContextHolder.setLocale(Locale.forLanguageTag("vi-VN"));

        ApiResponse<Void> response = ApiResponse.success(null, "Thao tác thành công");

        @SuppressWarnings("unchecked")
        ApiResponse<Void> result = (ApiResponse<Void>) advice.beforeBodyWrite(
                response, null, MediaType.APPLICATION_JSON, null, null, null
        );

        assertEquals("Thao tác thành công", result.getMessage());
    }
}
