package com.familyfund.core.i18n;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Translates backend Vietnamese user-facing messages into English when the active
 * locale language is {@code en}. Leaves Vietnamese (default) text untouched.
 * Currency units ({@code đ} / {@code VND}) and date formats ({@code dd/MM/yyyy})
 * are always preserved unchanged.
 */
@Slf4j
@Component
public class BackendMessageTranslator {

    private static final String EN_BUNDLE_PATH = "i18n/messages_en.properties";
    private final Map<String, String> exactEnMessages;
    private final List<DynamicRule> dynamicEnRules;

    public BackendMessageTranslator() {
        this.exactEnMessages = loadExactMessages();
        this.dynamicEnRules = buildDynamicRules();
    }

    /**
     * Convenience factory for unit tests without a Spring context.
     */
    public static BackendMessageTranslator withCustomMessages(Map<String, String> customMessages) {
        return new BackendMessageTranslator(customMessages);
    }

    private BackendMessageTranslator(Map<String, String> customMessages) {
        this.exactEnMessages = Collections.unmodifiableMap(new LinkedHashMap<>(customMessages));
        this.dynamicEnRules = buildDynamicRules();
    }

    public boolean isEnglish(Locale locale) {
        return locale != null && "en".equalsIgnoreCase(locale.getLanguage());
    }

    public String translate(String text) {
        return translate(text, LocaleContextHolder.getLocale());
    }

    public String translate(String text, Locale locale) {
        if (text == null || text.isBlank() || !isEnglish(locale)) {
            return text;
        }
        String exact = exactEnMessages.get(text);
        if (exact != null) {
            return exact;
        }
        String trimmed = text.trim();
        if (!trimmed.equals(text)) {
            String trimmedExact = exactEnMessages.get(trimmed);
            if (trimmedExact != null) {
                int start = text.indexOf(trimmed);
                return text.substring(0, start) + trimmedExact + text.substring(start + trimmed.length());
            }
        }
        for (DynamicRule rule : dynamicEnRules) {
            Matcher matcher = rule.pattern().matcher(trimmed);
            if (matcher.matches()) {
                return rule.replacement().apply(matcher);
            }
        }
        return text;
    }

    /**
     * Recursively translates string values inside validation error maps or collections.
     */
    public Object translateErrors(Object errors, Locale locale) {
        if (errors == null || !isEnglish(locale)) {
            return errors;
        }
        if (errors instanceof String str) {
            return translate(str, locale);
        }
        if (errors instanceof Map<?, ?> map) {
            Map<Object, Object> translated = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                translated.put(entry.getKey(), translateErrors(entry.getValue(), locale));
            }
            return translated;
        }
        if (errors instanceof Collection<?> collection) {
            List<Object> translated = new ArrayList<>(collection.size());
            for (Object item : collection) {
                translated.add(translateErrors(item, locale));
            }
            return translated;
        }
        return errors;
    }

    private Map<String, String> loadExactMessages() {
        ClassPathResource resource = new ClassPathResource(EN_BUNDLE_PATH);
        if (!resource.exists()) {
            log.warn("Missing English message bundle on classpath: {}", EN_BUNDLE_PATH);
            return Map.of();
        }
        Properties props = new Properties();
        try (InputStreamReader reader = new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ex) {
            log.error("Failed to load {}", EN_BUNDLE_PATH, ex);
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>(props.size());
        for (String name : props.stringPropertyNames()) {
            map.put(name, props.getProperty(name));
        }
        return Collections.unmodifiableMap(map);
    }

    private List<DynamicRule> buildDynamicRules() {
        return List.of(
                new DynamicRule(
                        Pattern.compile("^Định dạng xuất không hợp lệ: '(.+?)'\\. Chỉ chấp nhận: xlsx, csv, pdf$"),
                        m -> "Invalid export format: '" + m.group(1) + "'. Accepted formats: xlsx, csv, pdf"
                ),
                new DynamicRule(
                        Pattern.compile("^Không tìm thấy (.+?) với mã: (.+)$"),
                        m -> translateFragment(m.group(1)) + " not found with ID: " + m.group(2)
                ),
                new DynamicRule(
                        Pattern.compile("^Không tìm thấy (.+?): (.+)$"),
                        m -> translateFragment(m.group(1)) + " not found: " + m.group(2)
                ),
                new DynamicRule(
                        Pattern.compile("^Không tìm thấy (.+?) trong dòng họ(?: hiện tại)?\\.?$"),
                        m -> translateFragment(m.group(1)) + " not found in the current clan."
                ),
                new DynamicRule(
                        Pattern.compile("^Mã mời (.+?) không tồn tại\\.?$"),
                        m -> "Invite code " + m.group(1) + " does not exist."
                ),
                new DynamicRule(
                        Pattern.compile("^Sự kiện '(.+?)' đã khóa sổ.*$"),
                        m -> "Event '" + m.group(1) + "' is already closed."
                ),
                new DynamicRule(
                        Pattern.compile("^Báo cáo được xuất lúc: (.+)$"),
                        m -> "Report exported at: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Xuất lúc: (.+)$"),
                        m -> "Exported at: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Sự kiện: (.+)$"),
                        m -> "Event: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Dòng họ: (.+)$"),
                        m -> "Clan: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Chi họ: (.+)$"),
                        m -> "Branch: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Thời gian: (.+)$"),
                        m -> "Date/Time: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Địa điểm: (.+)$"),
                        m -> "Location: " + m.group(1)
                ),
                new DynamicRule(
                        Pattern.compile("^Trạng thái: (.+)$"),
                        m -> "Status: " + translateFragment(m.group(1))
                ),
                new DynamicRule(
                        Pattern.compile("^Tổng số (.+?): (.+)$"),
                        m -> "Total " + translateFragment(m.group(1)).toLowerCase(Locale.ROOT) + ": " + m.group(2)
                ),
                new DynamicRule(
                        Pattern.compile("^Khoảng thời gian: (.+)$"),
                        m -> "Date range: " + m.group(1)
                )
        );
    }

    private String translateFragment(String raw) {
        if (raw == null) {
            return "";
        }
        String exact = exactEnMessages.get(raw);
        if (exact != null) {
            return exact;
        }
        String trimmed = raw.trim();
        exact = exactEnMessages.get(trimmed);
        if (exact != null) {
            return exact;
        }
        return switch (trimmed.toLowerCase(Locale.ROOT)) {
            case "sự kiện" -> "Event";
            case "thành viên" -> "Member";
            case "chi họ", "chi phái", "chi nhánh" -> "Branch";
            case "dòng họ" -> "Clan";
            case "tài khoản" -> "Account";
            case "công việc" -> "Task";
            case "mã mời" -> "Invite code";
            case "đơn gia nhập" -> "Join request";
            case "phiếu tạm ứng" -> "Advance voucher";
            case "phiếu quyết toán" -> "Settlement voucher";
            case "khoản đóng góp" -> "Contribution";
            case "tài sản" -> "Asset";
            case "bản sao lưu" -> "Backup";
            case "bản ghi" -> "Record";
            case "thông báo" -> "Notification";
            case "đề xuất bù trừ", "đề xuất điều chỉnh" -> "Adjustment request";
            case "đề xuất chi quỹ chung" -> "Common fund disbursement request";
            case "biên bản kiểm kê" -> "Annual audit record";
            case "vai trò" -> "Role";
            case "định mức" -> "Benchmark";
            default -> raw;
        };
    }

    private record DynamicRule(Pattern pattern, java.util.function.Function<Matcher, String> replacement) {
    }
}
