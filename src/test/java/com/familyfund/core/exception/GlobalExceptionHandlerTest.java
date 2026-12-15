package com.familyfund.core.exception;

import com.familyfund.core.dto.ApiResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("unit")
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("#274: DataAccessException 500 does not leak SQL or internal exception details")
    void handleDataAccessException_hidesSqlDetails() {
        DataAccessResourceFailureException ex =
                new DataAccessResourceFailureException("SELECT * FROM user_accounts WHERE secret='leak'");

        ResponseEntity<ApiResponse<Void>> response = handler.handleDataAccessException(ex);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().isSuccess());
        assertFalse(response.getBody().getMessage().contains("SELECT"));
        assertFalse(response.getBody().getMessage().contains("user_accounts"));
        assertEquals("Đã xảy ra lỗi hệ thống nội bộ. Vui lòng thử lại sau.", response.getBody().getMessage());
    }

    @Test
    @DisplayName("#274: Generic Exception 500 does not leak internal exception message")
    void handleGenericException_hidesInternalDetails() {
        RuntimeException ex = new RuntimeException("NullPointer at com.familyfund.SecretKey:42");

        ResponseEntity<ApiResponse<Void>> response = handler.handleGenericException(ex);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().getMessage().contains("SecretKey"));
        assertEquals("Đã xảy ra lỗi hệ thống nội bộ. Vui lòng thử lại sau.", response.getBody().getMessage());
    }

    @Test
    @DisplayName("#274: HandlerMethodValidationException returns HTTP 400 Bad Request")
    void handleHandlerMethodValidationException_returns400() {
        HandlerMethodValidationException ex = mock(HandlerMethodValidationException.class);
        when(ex.getValueResults()).thenReturn(List.of());

        ResponseEntity<ApiResponse<Void>> response = handler.handleHandlerMethodValidationException(ex);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().isSuccess());
    }
}
