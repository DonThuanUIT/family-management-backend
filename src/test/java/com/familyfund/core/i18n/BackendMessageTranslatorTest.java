package com.familyfund.core.i18n;

import com.familyfund.core.export.CellKind;
import com.familyfund.core.export.ExportFile;
import com.familyfund.core.export.ReportCell;
import com.familyfund.core.export.ReportColumn;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.ReportSection;
import com.familyfund.core.export.TabularReportExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("unit")
class BackendMessageTranslatorTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void leavesVietnameseMessagesUntouchedByDefault() {
        BackendMessageTranslator translator = new BackendMessageTranslator();
        String original = "Thao tác thành công";

        assertEquals(original, translator.translate(original, Locale.forLanguageTag("vi-VN")));
        assertEquals(original, translator.translate(original, null));
    }

    @Test
    void translatesExactAndDynamicMessagesInEnglish() {
        BackendMessageTranslator translator = BackendMessageTranslator.withCustomMessages(Map.of(
                "Thao tác thành công", "Operation completed successfully",
                "Tên sự kiện không được để trống", "Event name must not be blank"
        ));
        Locale en = Locale.forLanguageTag("en-US");

        assertEquals("Operation completed successfully", translator.translate("Thao tác thành công", en));
        assertEquals("Event name must not be blank", translator.translate("Tên sự kiện không được để trống", en));
        assertEquals(
                "Invalid export format: 'xml'. Accepted formats: xlsx, csv, pdf",
                translator.translate("Định dạng xuất không hợp lệ: 'xml'. Chỉ chấp nhận: xlsx, csv, pdf", en)
        );
        assertEquals(
                "Event not found with ID: EVT001",
                translator.translate("Không tìm thấy sự kiện với mã: EVT001", en)
        );
    }

    @Test
    void translatesValidationErrorMapsWithoutMutatingNonStrings() {
        BackendMessageTranslator translator = BackendMessageTranslator.withCustomMessages(Map.of(
                "Tên sự kiện không được để trống", "Event name must not be blank"
        ));
        Locale en = Locale.forLanguageTag("en-US");

        Object translated = translator.translateErrors(
                Map.of("eventName", "Tên sự kiện không được để trống", "count", 5),
                en
        );
        assertTrue(translated instanceof Map<?, ?>);
        Map<?, ?> map = (Map<?, ?>) translated;
        assertEquals("Event name must not be blank", map.get("eventName"));
        assertEquals(5, map.get("count"));
    }

    @Test
    void loadsRealClasspathEnglishBundleAndTranslatesMessages() {
        BackendMessageTranslator translator = new BackendMessageTranslator();
        Locale en = Locale.forLanguageTag("en-US");
        Locale vi = Locale.forLanguageTag("vi-VN");

        assertEquals("Operation successful", translator.translate("Thao tác thành công", en));
        assertEquals("Thao tác thành công", translator.translate("Thao tác thành công", vi));
        assertEquals("Event created successfully", translator.translate("Khởi tạo sự kiện thành công", en));
    }

    @Test
    void localizesExportedCsvInEnglishWhilePreservingDateAndAmount() {
        BackendMessageTranslator translator = BackendMessageTranslator.withCustomMessages(Map.of(
                "Báo cáo thu chi minh bạch", "Transparent Financial Report",
                "Khoản mục", "Item",
                "Số tiền (đ)", "Amount (đ)"
        ));
        TabularReportExporter exporter = new TabularReportExporter(translator);
        ReportDocument doc = new ReportDocument(
                "transparency-report",
                "Báo cáo thu chi minh bạch",
                List.of("Xuất lúc: 26/12/2026 21:30"),
                List.of(new ReportSection(
                        null,
                        List.of(
                                new ReportColumn("Khoản mục", 20, CellKind.TEXT),
                                new ReportColumn("Số tiền (đ)", 10, CellKind.MONEY)
                        ),
                        List.of(List.of(
                                ReportCell.text("Nguyễn Văn A"),
                                ReportCell.money(new BigDecimal("15000000"))
                        )),
                        null
                ))
        );

        LocaleContextHolder.setLocale(Locale.forLanguageTag("en-US"));
        ExportFile file = exporter.render(doc, "csv");
        String csv = new String(file.content(), StandardCharsets.UTF_8);

        assertTrue(csv.contains("Transparent Financial Report"));
        assertTrue(csv.contains("Exported at: 26/12/2026 21:30"));
        assertTrue(csv.contains("Amount (đ)"));
        assertTrue(csv.contains("Nguyễn Văn A"));
        assertTrue(csv.contains("15,000,000"));
    }
}
