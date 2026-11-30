package com.familyfund.finance.internal.controller;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.dto.response.SettlementResponse;
import com.familyfund.finance.internal.service.SettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;

import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class SettlementControllerTest {

    private MockMvc mockMvc;

    @Mock
    private SettlementService settlementService;

    @InjectMocks
    private SettlementController controller;

    private static final String SETTLEMENT_ID = "STL_TEST_01";
    private static final String VOUCHER_ID = "ADV_TEST_01";

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private SettlementResponse createMockResponse() {
        Instant now = Instant.now();
        return new SettlementResponse(
                SETTLEMENT_ID,
                VOUCHER_ID,
                "TSK_01",
                "Mua lễ vật",
                "EVT_01",
                "Giỗ Tổ",
                "CLN_01",
                "MEM_01",
                "Nguyễn Văn Nhận",
                new BigDecimal("10000000.00"),
                new BigDecimal("11500000.00"),
                new BigDecimal("1500000.00"),
                "CHUNG_TU_CHI/CLN_01/ADV_TEST_01/receipt.jpg",
                "Chi tiêu thực tế thêm tiền hoa",
                AdvanceVoucherStatus.ChoDoiSoat,
                ExpenseSettlementStatus.ChoDoiSoat,
                "ACC_01",
                "ACC_TREASURER",
                "Thủ quỹ Nguyễn Văn Q",
                null,
                null,
                now,
                now
        );
    }

    @Test
    @DisplayName("US-54: POST /api/settlements/submit-receipts (JSON) trả về 201 Created và trạng thái ChoDoiSoat")
    void submitReceipts_Json_Success() throws Exception {
        SettlementResponse response = createMockResponse();
        when(settlementService.submitReceipts(any(SubmitReceiptsRequest.class))).thenReturn(response);

        String jsonPayload = """
                {
                    "advanceVoucherId": "ADV_TEST_01",
                    "actualExpenseAmount": 11500000.00,
                    "expenseNotes": "Chi tiêu thực tế thêm tiền hoa",
                    "invoiceAttachmentUrl": "https://storage.familyfund.vn/receipt.jpg"
                }
                """;

        mockMvc.perform(post("/api/settlements/submit-receipts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.settlementVoucherId", is(SETTLEMENT_ID)))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)))
                .andExpect(jsonPath("$.data.advanceVoucherStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.settlementStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.actualExpenseAmount", is(11500000.00)))
                .andExpect(jsonPath("$.data.differenceAmount", is(1500000.00)));

        verify(settlementService).submitReceipts(any(SubmitReceiptsRequest.class));
    }

    @Test
    @DisplayName("US-54: POST /api/v1/settlements/submit-receipts (Multipart) tải tệp ảnh thành công trả về 201 Created")
    void submitReceipts_Multipart_Success() throws Exception {
        SettlementResponse response = createMockResponse();
        when(settlementService.submitReceipts(any(SubmitReceiptsRequest.class))).thenReturn(response);

        MockMultipartFile file = new MockMultipartFile(
                "files",
                "hoa_don_vat.jpg",
                MediaType.IMAGE_JPEG_VALUE,
                "fake image content".getBytes()
        );

        mockMvc.perform(multipart("/api/v1/settlements/submit-receipts")
                        .file(file)
                        .param("advanceVoucherId", VOUCHER_ID)
                        .param("actualExpenseAmount", "11500000.00")
                        .param("expenseNotes", "Chi tiêu thực tế thêm tiền hoa"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.settlementVoucherId", is(SETTLEMENT_ID)))
                .andExpect(jsonPath("$.data.advanceVoucherStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.settlementStatus", is("ChoDoiSoat")));

        verify(settlementService).submitReceipts(any(SubmitReceiptsRequest.class));
    }

    @Test
    @DisplayName("US-54: POST /api/settlements/submit-receipts thiếu advanceVoucherId trả về 400 Bad Request")
    void submitReceipts_ValidationFailure_BlankVoucherId() throws Exception {
        String invalidJson = """
                {
                    "advanceVoucherId": "",
                    "actualExpenseAmount": 5000000.00
                }
                """;

        mockMvc.perform(post("/api/settlements/submit-receipts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success", is(false)));
    }

    @Test
    @DisplayName("US-54: POST /api/settlements/submit-receipts actualExpenseAmount âm trả về 400 Bad Request")
    void submitReceipts_ValidationFailure_NegativeAmount() throws Exception {
        String invalidJson = """
                {
                    "advanceVoucherId": "ADV_TEST_01",
                    "actualExpenseAmount": -100.00
                }
                """;

        mockMvc.perform(post("/api/settlements/submit-receipts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success", is(false)));
    }

    @Test
    @DisplayName("US-54: GET /api/settlements/{id} tra cứu thành công")
    void getSettlementById_Success() throws Exception {
        SettlementResponse response = createMockResponse();
        when(settlementService.getSettlementById(SETTLEMENT_ID)).thenReturn(response);

        mockMvc.perform(get("/api/settlements/" + SETTLEMENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.settlementVoucherId", is(SETTLEMENT_ID)))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)));
    }

    @Test
    @DisplayName("US-54: GET /api/settlements/by-advance/{advanceVoucherId} tra cứu thành công")
    void getSettlementByAdvanceVoucherId_Success() throws Exception {
        SettlementResponse response = createMockResponse();
        when(settlementService.getSettlementByAdvanceVoucherId(VOUCHER_ID)).thenReturn(response);

        mockMvc.perform(get("/api/settlements/by-advance/" + VOUCHER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)));
    }
}
