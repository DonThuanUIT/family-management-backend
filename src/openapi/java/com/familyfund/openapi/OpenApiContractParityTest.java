package com.familyfund.openapi;

import com.familyfund.core.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Full guarded context, real filters/binding/mapper; inherited generation retains safety checks. */
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@org.junit.jupiter.api.TestMethodOrder(org.junit.jupiter.api.MethodOrderer.MethodName.class)
class OpenApiContractParityTest extends OpenApiGenerationTest {
    private void requireRegistered(org.springframework.web.bind.annotation.RequestMethod method, String path) {
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        assertTrue(mappings.getHandlerMethods().keySet().stream().anyMatch(mapping ->
                mapping.getPatternValues().contains(path) && mapping.getMethodsCondition().getMethods().contains(method)),
                "Fixture must target a registered mapping: " + method + " " + path);
    }

    private void receipt(String name, Object facts) throws Exception {
        var target = com.familyfund.testsupport.IsolatedDatabasePolicy.target(System.getenv());
        String run = applicationMapper.readTree(Files.readString(target.manifest())).path("runId").asText();
        Path out = Path.of("build/api01b/fixtures", run); Files.createDirectories(out);
        Files.writeString(out.resolve(name + ".json"), applicationMapper.writeValueAsString(Map.of(
                "evidenceLevel", "NEW_FIXTURE_OBSERVED", "scope", "CHARACTERIZATION_ONLY_NO_OVERRIDE_APPROVAL",
                "runId", run, "facts", facts)));
    }

    @Test
    void actualMapperPreservesScalarAndNestedNullMapEntries() throws Exception {
        var raw = applicationMapper.writeValueAsString(ApiResponse.success(OpenApiContractViews.scalarAndNullFixture()));
        var tree = applicationMapper.readTree(raw);
        assertTrue(tree.path("data").path("enabled").asBoolean());
        assertEquals("synthetic", tree.path("data").path("text").asText());
        assertTrue(tree.path("data").has("absent"));
        assertTrue(tree.path("data").path("absent").isNull());
        assertTrue(tree.path("data").path("nested").path("absent").isNull());
        assertFalse(tree.has("errors")); assertFalse(tree.has("code"));
        receipt("weak-map", Map.of("serialized", raw, "axis", "G-R", "schemaVerdict", "UNKNOWN_PENDING_TARGET_FIXTURE"));
    }

    @Test
    void anonymousReportAndBackupUseActualAuthenticationEntryPoint() throws Exception {
        var observations = new ArrayList<Map<String, Object>>();
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        for (String path : java.util.List.of("/api/v1/reports/contributions-list", "/api/v1/admin/backups")) {
            assertTrue(mappings.getHandlerMethods().keySet().stream().anyMatch(mapping ->
                    mapping.getPatternValues().contains(path)
                            && mapping.getMethodsCondition().getMethods()
                            .contains(org.springframework.web.bind.annotation.RequestMethod.GET)),
                    "Authentication fixture must target a registered GET handler: " + path);
            var response = mvc.perform(get(path)).andExpect(status().isUnauthorized()).andReturn().getResponse();
            var body = applicationMapper.readTree(response.getContentAsByteArray());
            assertFalse(body.path("success").asBoolean());
            assertFalse(body.has("timestamp"));
            observations.add(Map.of("path", path, "status", response.getStatus(), "contentType", response.getContentType(),
                    "body", response.getContentAsString()));
        }
        receipt("unauthenticated-errors", observations);
    }

    @Test
    void invalidPublicRegistrationUsesRealValidationWithoutCreatingAccount() throws Exception {
        var response = mvc.perform(post("/api/v1/auth/register-creator")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
        var body = applicationMapper.readTree(response.getContentAsByteArray());
        assertFalse(body.path("success").asBoolean()); assertTrue(body.has("errors"));
        receipt("registration-validation", Map.of("status", response.getStatus(), "contentType", response.getContentType(),
                "body", response.getContentAsString()));
    }

    @Test
    void decimalMapperRetainsFractionalAndLargeValuesWithoutNewMoneyPolicy() throws Exception {
        var observations = new ArrayList<Map<String, Object>>();
        for (String text : java.util.List.of("0", "0.009", "0.01", "0.49", "0.50", "1.49", "1.50", "-0.01", "9007199254740993.01")) {
            var value = new BigDecimal(text);
            String json = applicationMapper.writeValueAsString(Map.of("amount", value));
            var decoded = applicationMapper.readValue(json,
                    new tools.jackson.core.type.TypeReference<Map<String, BigDecimal>>() { });
            // Compare exact wire decimals, without inserting an untyped double-valued tree oracle.
            assertEquals(0, value.compareTo(decoded.get("amount")));
            String untyped = applicationMapper.readTree(json).path("amount").asText();
            observations.add(Map.of("input", text, "serialized", json, "typedBigDecimal", decoded.get("amount").toPlainString(),
                    "untypedTreeText", untyped, "untypedTreeRetainsValue", value.compareTo(new BigDecimal(untyped)) == 0));
        }
        receipt("decimal-serialization", Map.of("values", observations,
                "validation", "NOT_PROVEN_BY_SERIALIZATION", "databaseRoundtrip", "NOT_RUN",
                "exporters", "NOT_RUN", "dart", "NOT_RUN_NOT_AUTHORIZED"));
    }

    @Test
    void actualAdvanceAmountConstraintsRetainDecimalMinimumAndNullRules() throws Exception {
        var validator = context.getBean(jakarta.validation.Validator.class);
        var observations = new ArrayList<Map<String, Object>>();
        var now = java.time.Instant.parse("2026-01-01T00:00:00Z");
        for (String text : java.util.List.of("0", "0.009", "0.01", "0.49", "0.50", "1.49", "1.50", "-0.01", "9007199254740993.01", "null")) {
            BigDecimal value = text.equals("null") ? null : new BigDecimal(text);
            var request = new com.familyfund.finance.internal.dto.request.CreateAdvanceVoucherRequest(
                    null, "TASK_SYNTHETIC", "MEM_SYNTHETIC", value, now, now.plusSeconds(3600), null);
            var violations = validator.validate(request).stream()
                    .filter(v -> v.getPropertyPath().toString().equals("advanceAmount")).toList();
            boolean accepted = value != null && value.compareTo(new BigDecimal("0.01")) >= 0;
            assertEquals(accepted, violations.isEmpty());
            observations.add(Map.of("input", text, "accepted", accepted,
                    "constraints", violations.stream().map(v -> v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName()).sorted().toList()));
        }
        receipt("advance-validation", observations);
    }

    @Test
    void exporterCharacterizationRecordsDisplayRoundingAndLargeNumberLoss() throws Exception {
        var exporter = context.getBean(com.familyfund.core.export.TabularReportExporter.class);
        var rows = new ArrayList<java.util.List<com.familyfund.core.export.ReportCell>>();
        for (String amount : java.util.List.of("0.49", "0.50", "1.49", "1.50", "9007199254740993.01")) {
            rows.add(java.util.List.of(com.familyfund.core.export.ReportCell.money(new BigDecimal(amount))));
        }
        var doc = new com.familyfund.core.export.ReportDocument("synthetic", "Synthetic precision fixture", java.util.List.of(),
                java.util.List.of(new com.familyfund.core.export.ReportSection(null,
                        java.util.List.of(new com.familyfund.core.export.ReportColumn("Amount")), rows, null)));
        var csv = exporter.render(doc, "csv"); var xlsx = exporter.render(doc, "xlsx"); var pdf = exporter.render(doc, "pdf");
        assertEquals("xlsx", com.familyfund.core.export.TabularReportExporter.normalizeFormat(null));
        assertEquals("text/csv; charset=UTF-8", csv.contentType()); assertEquals("application/pdf", pdf.contentType());
        assertTrue(pdf.content().length > 0);
        var numeric = new ArrayList<Map<String, Object>>();
        try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx.content()))) {
            for (var row : workbook.getSheetAt(0)) for (var cell : row) {
                if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.NUMERIC) {
                    numeric.add(Map.of("row", row.getRowNum(), "double", Double.toString(cell.getNumericCellValue()),
                            "raw", ((org.apache.poi.xssf.usermodel.XSSFCell) cell).getRawValue()));
                }
            }
        }
        assertEquals(rows.size(), numeric.size());
        String pdfText;
        try (var reader = new com.lowagie.text.pdf.PdfReader(pdf.content())) {
            pdfText = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        }
        receipt("exporter-precision", Map.of("inputs", rows.stream().map(r -> r.getFirst().value().toString()).toList(),
                "csv", new String(csv.content(), java.nio.charset.StandardCharsets.UTF_8), "xlsxCells", numeric,
                "pdfText", pdfText, "verdict", "OWNER_FINANCIAL_POLICY_REVIEW_REQUIRED",
                "httpReportRoutes", "NOT_PROVEN_BY_DIRECT_EXPORTER_FIXTURE"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void realCreatorRegistrationReturnsCreated() throws Exception {
        String path = "/api/v1/auth/register-creator";
        requireRegistered(org.springframework.web.bind.annotation.RequestMethod.POST, path);
        String request = """
                {"clanName":"Synthetic Contract Clan","fullName":"Synthetic Creator",
                 "phoneNumber":"0900000199","password":"synthetic-only-password","gender":"Other"}
                """;
        var response = mvc.perform(post(path).contentType("application/json").content(withCreatorOtp(request)))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var body = applicationMapper.readTree(response.getContentAsByteArray());
        assertTrue(body.path("success").asBoolean());
        assertTrue(body.path("data").has("account"));
        assertFalse(body.toString().contains("synthetic-only-password"));
        receipt("created-auth", Map.of("method", "POST", "path", path, "status", response.getStatus(),
                "contentType", response.getContentType(), "database", "REAL_DISPOSABLE_POSTGRES_TRANSACTION_ROLLBACK",
                "bodySuccess", body.path("success").asBoolean()));
    }

    @Test
    void settlementMediaSelectsDistinctBindingsWithoutInventedGlobalQueryRequirements() throws Exception {
        String path = "/api/v1/settlements/submit-receipts";
        requireRegistered(org.springframework.web.bind.annotation.RequestMethod.POST, path);
        var user = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("synthetic").roles("MEMBER");
        var json = mvc.perform(post(path).with(user).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
        var form = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path).with(user))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
        receipt("settlement-binding", Map.of("jsonStatus", json.getStatus(), "jsonBody", json.getContentAsString(),
                "multipartStatus", form.getStatus(), "multipartBody", form.getContentAsString(),
                "scope", "INVALID_REQUEST_BINDING_ONLY_NO_SUCCESS_OR_PERMISSION_PROOF"));
    }

    @Test
    void unrelatedRoleIsDeniedByActualGeneralInvitationMethodSecurity() throws Exception {
        String path = "/api/v1/invitations/general";
        requireRegistered(org.springframework.web.bind.annotation.RequestMethod.GET, path);
        var response = mvc.perform(get(path).with(org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.user("synthetic").roles("UNRELATED")))
                .andExpect(status().isForbidden()).andReturn().getResponse();
        receipt("method-security", Map.of("path", path, "status", response.getStatus(),
                "body", response.getContentAsString(), "contentType", response.getContentType(),
                "scope", "MOCK_AUTHENTICATED_PRINCIPAL_REAL_FILTERS_AND_METHOD_SECURITY_NOT_JWT_DECODING"));
    }

    @Test
    void tenantFilterCharacterizesQueryHeaderPrecedenceAndCleanup() throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/synthetic-filter-probe");
        request.addParameter("clanId", "SYNTHETIC_QUERY"); request.addHeader("X-Clan-Id", "SYNTHETIC_HEADER");
        var observed = new java.util.concurrent.atomic.AtomicReference<String>();
        new com.familyfund.core.tenant.TenantFilter().doFilter(request, new org.springframework.mock.web.MockHttpServletResponse(),
                (req, res) -> observed.set(com.familyfund.core.tenant.TenantContext.getClanId()));
        assertEquals("SYNTHETIC_QUERY", observed.get());
        assertNotEquals("SYNTHETIC_QUERY", com.familyfund.core.tenant.TenantContext.getClanId());
        receipt("tenant-precedence", Map.of("observed", observed.get(), "scope", "DIRECT_ACTUAL_FILTER_NOT_TENANT_AUTHORIZATION_PROOF"));
    }

    @Test
    void configuredPageableResolverPreservesDefaultsAndRepeatedSort() throws Exception {
        var mapping = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        var handler = mapping.getHandlerMethods().entrySet().stream().filter(e ->
                e.getKey().getPatternValues().contains("/api/v1/join-requests")
                        && e.getKey().getMethodsCondition().getMethods().contains(org.springframework.web.bind.annotation.RequestMethod.GET))
                .map(Map.Entry::getValue).findFirst().orElseThrow();
        int index = java.util.stream.IntStream.range(0, handler.getMethod().getParameterCount())
                .filter(i -> handler.getMethod().getParameterTypes()[i] == org.springframework.data.domain.Pageable.class)
                .findFirst().orElseThrow();
        var parameter = new org.springframework.core.MethodParameter(handler.getMethod(), index);
        var adapter = context.getBean(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter.class);
        var resolver = adapter.getArgumentResolvers().stream().filter(r -> r.supportsParameter(parameter)).findFirst().orElseThrow();
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var defaults = (org.springframework.data.domain.Pageable) resolver.resolveArgument(parameter, null,
                new org.springframework.web.context.request.ServletWebRequest(request), null);
        assertEquals(0, defaults.getPageNumber()); assertEquals(20, defaults.getPageSize());
        assertEquals("createdAt: DESC", defaults.getSort().toString());
        request.addParameter("page", "2"); request.addParameter("size", "5");
        request.addParameter("sort", "createdAt,asc", "requestId,desc");
        var explicit = (org.springframework.data.domain.Pageable) resolver.resolveArgument(parameter, null,
                new org.springframework.web.context.request.ServletWebRequest(request), null);
        assertEquals(2, explicit.getPageNumber()); assertEquals(5, explicit.getPageSize());
        assertEquals(2, explicit.getSort().stream().count());
        receipt("pageable", Map.of("defaultPage", defaults.getPageNumber(), "defaultSize", defaults.getPageSize(),
                "defaultSort", defaults.getSort().toString(), "explicitPage", explicit.getPageNumber(),
                "explicitSize", explicit.getPageSize(), "repeatedSort", explicit.getSort().toString(),
                "scope", "ACTUAL_CONFIGURED_ARGUMENT_RESOLVER_NOT_SERVICE_SCOPE_PROOF"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void disposablePostgresCharacterizesActualMonetaryColumnNumericRoundtrip() throws Exception {
        var jdbc = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        var column = jdbc.queryForMap("""
                select numeric_precision, numeric_scale from information_schema.columns
                where table_schema = 'public' and table_name = 'advance_vouchers' and column_name = 'advance_amount'
                """);
        int precision = ((Number) column.get("numeric_precision")).intValue();
        int scale = ((Number) column.get("numeric_scale")).intValue();
        assertTrue(precision > 0 && precision <= 100 && scale >= 0 && scale <= precision);
        jdbc.execute("create temporary table api01b_money_probe (value numeric(" + precision + "," + scale + ")) on commit drop");
        var observations = new ArrayList<Map<String, Object>>();
        for (String text : java.util.List.of("0", "0.009", "0.01", "0.49", "0.50", "1.49", "1.50", "-0.01", "9007199254740993.01")) {
            var input = new BigDecimal(text);
            jdbc.update("delete from api01b_money_probe");
            jdbc.update("insert into api01b_money_probe(value) values (?)", input);
            var result = jdbc.queryForObject("select value from api01b_money_probe", BigDecimal.class);
            assertNotNull(result); assertEquals(scale, result.scale());
            if (input.scale() <= scale) assertEquals(0, input.compareTo(result));
            observations.add(Map.of("input", text, "stored", result.toPlainString(), "valueRetained", input.compareTo(result) == 0));
        }
        receipt("postgres-numeric", Map.of("precision", precision, "scale", scale, "values", observations,
                "scope", "TEMP_TABLE_WITH_ACTUAL_COLUMN_NUMERIC_TYPE; NOT_BUSINESS_VALIDATION_OR_NEW_ROUNDING_POLICY"));
    }

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.familyfund.identity.internal.service.EmailDeliveryService mail;

    private String withCreatorOtp(String json) throws Exception {
        var body = (tools.jackson.databind.node.ObjectNode) applicationMapper.readTree(json);
        String email = "creator" + body.path("phoneNumber").asText() + "@example.invalid";
        var code = org.mockito.ArgumentCaptor.forClass(String.class);
        context.getBean(com.familyfund.identity.internal.service.EmailOtpService.class)
                .sendRegistrationOtp(email, "REGISTER_CREATOR");
        org.mockito.Mockito.verify(mail).sendRegistrationOtpEmail(org.mockito.ArgumentMatchers.eq(email),
                code.capture(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq("REGISTER_CREATOR"));
        return applicationMapper.writeValueAsString(body.put("email", email).put("emailOtp", code.getValue()));
    }

    private tools.jackson.databind.JsonNode r2Creator(String phone) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/register-creator").contentType("application/json")
                .content(withCreatorOtp("{\"clanName\":\"Synthetic R2 Clan\",\"fullName\":\"Synthetic R2 Creator\","
                        + "\"phoneNumber\":\"" + phone + "\",\"password\":\"synthetic-r2-password\",\"gender\":\"Other\"}")))
                .andReturn().getResponse();
        assertEquals(201, response.getStatus(), "Synthetic creator must traverse actual successful route");
        return applicationMapper.readTree(response.getContentAsByteArray()).path("data");
    }

    private String r2Token(tools.jackson.databind.JsonNode creator, String role) {
        return context.getBean(com.familyfund.core.security.JwtTokenProvider.class).generateAccessToken(
                creator.path("account").path("accountId").asText(), creator.path("clan").path("clanId").asText(),
                creator.path("member").path("memberId").asText(), "Synthetic R2", java.util.Set.of("ROLE_" + role));
    }

    @Test
    void r2EveryPrimaryMappingRecordsRealMissingAndInvalidCredentialBehavior() throws Exception {
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        var proxy = context.getBean("springSecurityFilterChain", org.springframework.security.web.FilterChainProxy.class);
        var observations = new ArrayList<Map<String, Object>>();
        for (var entry : mappings.getHandlerMethods().entrySet()) {
            var info = entry.getKey(); var handler = entry.getValue();
            if (!handler.getBeanType().getName().startsWith("com.familyfund.")) continue;
            for (String path : new java.util.TreeSet<>(info.getPatternValues())) {
                if (!path.startsWith("/api/v1/")) continue;
                for (var method : info.getMethodsCondition().getMethods()) {
                    if (path.equals("/api/v1/contributions/vietqr/webhook")) {
                        observations.add(Map.of("method", method.name(), "path", path, "handler", handler.getMethod().toGenericString(),
                                "requiresBearer", false, "metadataValue", java.util.List.of(), "scope", "NOT_EXECUTED_OWNER_HOLD_WEBHOOK"));
                        continue;
                    }
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                    String concrete = path.replaceAll("\\{[^}]+}", "API01B_SYNTHETIC_ABSENT");
                    var servlet = new org.springframework.mock.web.MockHttpServletRequest(method.name(), concrete);
                    servlet.setServletPath(concrete);
                    var chain = proxy.getFilterChains().stream().filter(ch -> ch.matches(servlet)).findFirst().orElseThrow();
                    assertTrue(chain.getFilters().stream().anyMatch(f -> f instanceof com.familyfund.core.security.JwtAuthenticationFilter));
                    var noCredential = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .request(org.springframework.http.HttpMethod.valueOf(method.name()), concrete)
                            .contentType("application/json").content("{}")).andReturn().getResponse();
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                    var invalid = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .request(org.springframework.http.HttpMethod.valueOf(method.name()), concrete)
                            .header("Authorization", "Bearer synthetic-invalid-token")
                            .contentType("application/json").content("{}")).andReturn().getResponse();
                    if (method.name().equals("GET") && path.equals("/api/v1/health")) {
                        assertEquals(200, noCredential.getStatus());
                        assertEquals(200, invalid.getStatus());
                    } else {
                    assertTrue(noCredential.getStatus() >= 400 && noCredential.getStatus() < 500,
                            "Anonymous probe must not mutate data or succeed: " + method + " " + path);
                    assertTrue(invalid.getStatus() >= 400 && invalid.getStatus() < 500);
                    }
                    var authorization = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                            handler.getMethod(), org.springframework.security.access.prepost.PreAuthorize.class);
                    if (authorization == null) authorization = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                            handler.getBeanType(), org.springframework.security.access.prepost.PreAuthorize.class);
                    var row = new java.util.LinkedHashMap<String, Object>();
                    row.put("method", method.name()); row.put("path", path); row.put("handler", handler.getMethod().toGenericString());
                    row.put("controller", handler.getBeanType().getName());
                    row.put("consumes", info.getConsumesCondition().getConsumableMediaTypes().stream().map(Object::toString).sorted().toList());
                    row.put("missingCredentialsStatus", noCredential.getStatus()); row.put("invalidCredentialsStatus", invalid.getStatus());
                    row.put("missingContentType", String.valueOf(noCredential.getContentType()));
                    row.put("methodAuthorization", authorization == null ? "NONE" : authorization.value());
                    row.put("filters", chain.getFilters().stream().map(f -> f.getClass().getName()).toList());
                    boolean requires = noCredential.getStatus() == 401 && invalid.getStatus() == 401;
                    row.put("requiresBearer", requires);
                    row.put("metadataValue", requires ? java.util.List.of(Map.of("BearerAuth", java.util.List.of())) : java.util.List.of());
                    row.put("scope", "AUTHENTICATION_ONLY_NOT_TARGET_ROLE_TENANT_OR_SUCCESS_PROOF");
                    observations.add(row);
                }
            }
        }
        assertTrue(observations.size() >= 193);
        observations.sort(java.util.Comparator.comparing(r -> r.get("method") + " " + r.get("path") + " " + r.get("handler")));
        receipt("r2-authentication-mappings", Map.of("observations", observations,
                "invalidCredential", "SYNTHETIC_NON_JWT_NO_REAL_CREDENTIAL", "businessAuthorization", "NOT_INFERRED_FROM_PERMIT_ALL"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void r2ValidJwtRolePageableAndTenantObservationsUseRealRoutes() throws Exception {
        var creator = r2Creator("0900000291"); var other = r2Creator("0900000292");
        String token = r2Token(creator, "CLAN_HEAD"); String otherToken = r2Token(other, "CLAN_HEAD");
        String path = "/api/v1/invitations/general";
        var invitations = context.getBean(com.familyfund.identity.internal.repository.InvitationCodeRepository.class);
        for (var pair : java.util.List.of(Map.entry("SYNTHETIC_R2_OWN", creator), Map.entry("SYNTHETIC_R2_OTHER", other))) {
            invitations.saveAndFlush(com.familyfund.identity.internal.entity.InvitationCode.builder()
                    .inviteCode(pair.getKey()).clanId(pair.getValue().path("clan").path("clanId").asText())
                    .inviteType(com.familyfund.identity.internal.entity.InviteType.GeneralClanInvite)
                    .createdByAccountId(pair.getValue().path("account").path("accountId").asText())
                    .expiresAt(java.time.Instant.now().plusSeconds(3600)).isActive(true).build());
        }
        var authorized = mvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn();
        assertEquals(200, authorized.getResponse().getStatus());
        assertEquals("getActiveGeneralInvites", ((org.springframework.web.method.HandlerMethod) authorized.getHandler()).getMethod().getName());
        var own = applicationMapper.readTree(authorized.getResponse().getContentAsByteArray()).path("data");
        assertEquals("SYNTHETIC_R2_OWN", own.get(0).path("inviteCode").asText());
        var denied = mvc.perform(get(path).header("Authorization", "Bearer " + r2Token(creator, "UNRELATED"))).andReturn().getResponse();
        assertEquals(403, denied.getStatus());
        var refresh = context.getBean(com.familyfund.core.security.JwtTokenProvider.class)
                .generateRefreshToken(creator.path("account").path("accountId").asText());
        var refreshDenied = mvc.perform(get(path).header("Authorization", "Bearer " + refresh)).andReturn().getResponse();
        assertTrue(refreshDenied.getStatus() == 401 || refreshDenied.getStatus() == 403, "Refresh token must not grant access");
        var foreign = mvc.perform(get(path).header("Authorization", "Bearer " + token)
                .header("X-Clan-Id", other.path("clan").path("clanId").asText())).andReturn().getResponse();
        var foreignData = applicationMapper.readTree(foreign.getContentAsByteArray()).path("data");
        boolean foreignVisible = foreignData.isArray() && foreignData.size() > 0
                && foreignData.get(0).path("inviteCode").asText().equals("SYNTHETIC_R2_OTHER");
        assertEquals(403,foreign.getStatus(),"PR67 must reject conflicting foreign clan selection");
        assertFalse(foreignVisible,"PR67 must not disclose foreign invitation");
        receipt("r2-jwt-role-tenant", Map.of("path", path, "validAccessTokenStatus", 200,
                "unrelatedRoleStatus", denied.getStatus(), "refreshTokenStatus", refreshDenied.getStatus(),
                "foreignHeaderStatus", foreign.getStatus(), "foreignSyntheticInviteVisible", foreignVisible,
                "scope", "ACTUAL_JWT_SIGNATURE_SESSION_LOOKUP_FILTER_METHOD_AND_SERVICE; NO_SECURITY_ACCEPTANCE"));
        var pages = new ArrayList<Map<String, Object>>();
        for (String query : java.util.List.of("", "?page=2&size=5&sort=createdAt,asc&sort=requestId,desc")) {
            var result = mvc.perform(get("/api/v1/join-requests" + query).header("Authorization", "Bearer " + token)).andReturn();
            assertEquals(200, result.getResponse().getStatus());
            assertEquals("getJoinRequests", ((org.springframework.web.method.HandlerMethod) result.getHandler()).getMethod().getName());
            var data = applicationMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
            assertTrue(data.path("content").isArray());
            assertEquals(query.isEmpty() ? 20 : 5, data.path("size").asInt());
            assertEquals(query.isEmpty() ? 0 : 2, data.path("number").asInt());
            pages.add(Map.of("query", query, "status", 200, "contentType", result.getResponse().getContentType(),
                    "data", data));
        }
        receipt("r2-pageable-route", Map.of("path", "/api/v1/join-requests", "observations", pages,
                "scope", "ACTUAL_AUTHORIZED_FULL_CONTEXT_ROUTE_DEFAULT_AND_EXPLICIT_BINDING; BRANCH_HEAD_POLICY_NOT_PROVEN"));
        String memberPath = "/api/v1/members/" + creator.path("member").path("memberId").asText();
        var detail = mvc.perform(get(memberPath).header("Authorization", "Bearer " + token)).andReturn();
        assertEquals(200, detail.getResponse().getStatus());
        assertEquals("detail", ((org.springframework.web.method.HandlerMethod) detail.getHandler()).getMethod().getName());
        var detailBody = applicationMapper.readTree(detail.getResponse().getContentAsByteArray());
        receipt("r2-member-detail", Map.of("method", "GET", "path", memberPath, "status", 200,
                "body", detailBody, "contentType", detail.getResponse().getContentType(), "scope", "EXACT_MEMBER_MEDIA_HANDLER_REAL_SERVICE"));
        long version = detailBody.path("data").path("mediaVersion").asLong();
        var deleted = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(memberPath + "/avatar")
                .param("expectedMediaVersion", Long.toString(version)).header("Authorization", "Bearer " + token)).andReturn();
        assertEquals(200, deleted.getResponse().getStatus());
        assertEquals("deleteAvatar", ((org.springframework.web.method.HandlerMethod) deleted.getHandler()).getMethod().getName());
        var deletedBody = applicationMapper.readTree(deleted.getResponse().getContentAsByteArray());
        assertTrue(deletedBody.path("data").has("avatarUrl")); assertTrue(deletedBody.path("data").path("avatarUrl").isNull());
        assertTrue(deletedBody.path("data").path("mediaVersion").isNumber());
        receipt("r2-avatar-delete", Map.of("method", "DELETE", "path", memberPath + "/avatar", "status", 200,
                "body", deletedBody, "contentType", deleted.getResponse().getContentType(), "scope", "EXACT_HANDLER_NO_EXISTING_EXTERNAL_AVATAR"));
        var missingKey = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(memberPath + "/attachments")
                .file(new org.springframework.mock.web.MockMultipartFile("file", "synthetic.jpg", "image/jpeg", "synthetic".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .param("title", "Synthetic R2 attachment").header("Authorization", "Bearer " + token)).andReturn();
        assertEquals(400, missingKey.getResponse().getStatus());
        assertTrue(missingKey.getResolvedException() instanceof org.springframework.web.bind.MissingRequestHeaderException);
        assertEquals("Idempotency-Key", ((org.springframework.web.bind.MissingRequestHeaderException) missingKey.getResolvedException()).getHeaderName());
        receipt("r2-required-integration-header", Map.of("method", "POST", "path", memberPath + "/attachments", "status", 400,
                "missingHeader", "Idempotency-Key", "scope", "ACTUAL_BOUND_HEADER_ERROR_BEFORE_HANDLER_NO_EXTERNAL_STORAGE; NOT_SUCCESS_UPLOAD_PROOF"));


    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void r2AdvanceActualRouteCharacterizesAcceptedDomainWireAndStorage() throws Exception {
        var creator = r2Creator("0900000293"); String token = r2Token(creator, "CLAN_HEAD");
        String clan = creator.path("clan").path("clanId").asText();
        String account = creator.path("account").path("accountId").asText();
        String member = creator.path("member").path("memberId").asText();
        context.getBean(com.familyfund.event.internal.repository.EventRepository.class).saveAndFlush(
                com.familyfund.event.internal.entity.Event.builder().eventId("EVT_API01B_R2").clanId(clan)
                        .eventName("Synthetic R2 event").location("Synthetic local fixture").eventDatetime(java.time.Instant.now().plusSeconds(86400))
                        .createdBy(account).status(com.familyfund.event.api.dto.EventStatus.RegistrationOpen).build());
        context.getBean(com.familyfund.event.internal.repository.EventTaskRepository.class).saveAndFlush(
                com.familyfund.event.internal.entity.EventTask.builder().taskId("TSK_API01B_R2").eventId("EVT_API01B_R2")
                        .taskName("Synthetic R2 task").deadline(java.time.Instant.now().plusSeconds(3600)).assignedMemberId(member).createdBy(account)
                        .advanceBudget(new BigDecimal("9999999999999999.99"))
                        .status(com.familyfund.event.api.dto.TaskStatus.InProgress).build());
        var values = new ArrayList<Map<String, Object>>();
        int i = 0;
        for (String text : java.util.List.of("0", "0.009", "0.01", "0.019", "0.49", "0.50", "1.49", "1.50", "-0.01", "9007199254740993.01")) {
            String id = "ADV_API01B_R2_" + i++;
            var request = Map.of("advanceVoucherId", id, "taskId", "TSK_API01B_R2", "recipientMemberId", member,
                    "advanceAmount", new BigDecimal(text), "receivedDate", "2026-01-01T00:00:00Z",
                    "settlementDeadline", "2026-01-02T00:00:00Z");
            var result = mvc.perform(post("/api/v1/advances").header("Authorization", "Bearer " + token)
                    .contentType("application/json").content(applicationMapper.writeValueAsString(request))).andReturn();
            boolean accepted = new BigDecimal(text).compareTo(new BigDecimal("0.01")) >= 0;
            assertEquals(accepted ? 201 : 400, result.getResponse().getStatus(), "Actual input domain: " + text);
            assertEquals("createAdvanceVoucher", ((org.springframework.web.method.HandlerMethod) result.getHandler()).getMethod().getName());
            var row = new java.util.LinkedHashMap<String, Object>();
            row.put("input", text); row.put("acceptedByActualRoute", accepted); row.put("status", result.getResponse().getStatus());
            row.put("contentType", result.getResponse().getContentType());
            if (accepted) {
                context.getBean(jakarta.persistence.EntityManager.class).flush();
                BigDecimal stored = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class)
                        .queryForObject("select advance_amount from advance_vouchers where advance_voucher_id=?", BigDecimal.class, id);
                row.put("stored", stored.toPlainString());
                var wire = applicationMapper.readValue(result.getResponse().getContentAsByteArray(),
                        new tools.jackson.core.type.TypeReference<Map<String, Object>>() {});
                String json = result.getResponse().getContentAsString();
                var decimals = applicationMapper.readerFor(new tools.jackson.core.type.TypeReference<Map<String, Object>>() {})
                        .with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                        .readValue(json);
                row.put("createdWire", json); row.put("storageRetainsInput", stored.compareTo(new BigDecimal(text)) == 0);
            } else {
                var body = applicationMapper.readTree(result.getResponse().getContentAsByteArray());
                assertFalse(body.path("success").asBoolean()); assertTrue(body.has("errors"));
                row.put("errorShape", body);
            }
            values.add(row);
        }
        receipt("r2-advance-route-money", Map.of("path", "/api/v1/advances", "method", "POST", "observations", values,
                "scope", "ACTUAL_ROUTE_DTO_SERVICE_DISPOSABLE_DATABASE; SYNTHETIC_INPUTS_TRANSACTION_ROLLBACK; MONEY_POLICY_OPEN"));
        var cash = mvc.perform(post("/api/v1/contributions/cash").header("Authorization", "Bearer " + token)
                .contentType("application/json").content(applicationMapper.writeValueAsString(Map.of(
                        "eventId", "EVT_API01B_R2", "payerMemberId", member, "amount", new BigDecimal("0.50"), "paymentMethod", "Cash"))))
                .andReturn();
        assertEquals(201, cash.getResponse().getStatus());
        assertEquals("recordCashContribution", ((org.springframework.web.method.HandlerMethod) cash.getHandler()).getMethod().getName());
        receipt("r2-created-cash", Map.of("method", "POST", "path", "/api/v1/contributions/cash", "status", 201,
                "contentType", cash.getResponse().getContentType(), "body", applicationMapper.readTree(cash.getResponse().getContentAsByteArray())));
        var settlements = new ArrayList<Map<String, Object>>();
        for (String media : java.util.List.of("application/json", "multipart/form-data")) {
            String voucher = media.equals("application/json") ? "ADV_R2_JSON" : "ADV_R2_FORM";
            context.getBean(com.familyfund.finance.internal.repository.AdvanceVoucherRepository.class).saveAndFlush(
                    com.familyfund.finance.internal.entity.AdvanceVoucher.builder().advanceVoucherId(voucher)
                            .taskId("TSK_API01B_R2").clanId(clan).recipientMemberId(member).advanceAmount(new BigDecimal("1.00"))
                            .receivedDate(java.time.Instant.parse("2026-01-01T00:00:00Z"))
                            .settlementDeadline(java.time.Instant.parse("2026-01-02T00:00:00Z"))
                            .createdByAccountId(account).status(com.familyfund.finance.api.dto.AdvanceVoucherStatus.ChuaTatToan).build());
            org.springframework.test.web.servlet.MvcResult result;
            if (media.equals("application/json")) {
                result = mvc.perform(post("/api/v1/settlements/submit-receipts").header("Authorization", "Bearer " + token)
                        .contentType(media).content(applicationMapper.writeValueAsString(Map.of("advanceVoucherId", voucher,
                                "actualExpenseAmount", new BigDecimal("0.50"), "expenseNotes", "Synthetic R2 receipts")))).andReturn();
            } else {
                result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/settlements/submit-receipts")
                        .header("Authorization", "Bearer " + token).param("advanceVoucherId", voucher)
                        .param("actualExpenseAmount", "0.50").param("expenseNotes", "Synthetic R2 receipts")).andReturn();
            }
            assertEquals(201, result.getResponse().getStatus());
            String handler = ((org.springframework.web.method.HandlerMethod) result.getHandler()).getMethod().getName();
            assertEquals(media.equals("application/json") ? "submitReceiptsJson" : "submitReceiptsMultipart", handler);
            settlements.add(Map.of("requestMedia", media, "handler", handler, "status", 201,
                    "contentType", result.getResponse().getContentType(), "body", applicationMapper.readTree(result.getResponse().getContentAsByteArray()),
                    "queryParamsForJson", "NONE", "uploadedFiles", "NONE_NO_EXTERNAL_STORAGE"));
        }
        receipt("r2-created-settlement-media", Map.of("method", "POST", "path", "/api/v1/settlements/submit-receipts",
                "observations", settlements, "scope", "TWO_EXACT_REAL_HANDLERS; JSON_WITHOUT_GLOBAL_QUERY; MULTIPART_NO_REQUIRED_FILES; ACTUAL_SERVICE_AND_DB"));
        var exports = new ArrayList<Map<String, Object>>();
        for (String suffix : java.util.List.of("transparency-report/export", "transparency/export")) {
            String exportPath = "/api/v1/events/EVT_API01B_R2/" + suffix;
            for (String format : java.util.List.of("xlsx", "csv", "pdf")) {
                var result = mvc.perform(get(exportPath).param("format", format).header("Authorization", "Bearer " + token)).andReturn();
                assertEquals(200, result.getResponse().getStatus());
                assertEquals("exportTransparencyReport", ((org.springframework.web.method.HandlerMethod) result.getHandler()).getMethod().getName());
                var response = result.getResponse();
                assertEquals("no-store", response.getHeader("Cache-Control"));
                assertTrue(response.getHeader("Content-Disposition").contains("attachment"));
                var observation = new java.util.LinkedHashMap<String, Object>();
                observation.put("path", exportPath); observation.put("format", format); observation.put("status", 200);
                observation.put("contentType", response.getContentType()); observation.put("contentDisposition", response.getHeader("Content-Disposition"));
                observation.put("cacheControl", response.getHeader("Cache-Control")); observation.put("bytes", response.getContentAsByteArray().length);
                if (format.equals("csv")) observation.put("csv", response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
                else if (format.equals("xlsx")) {
                    var numbers = new ArrayList<String>();
                    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))) {
                        for (var sheet : book) for (var row : sheet) for (var cell : row)
                            if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.NUMERIC)
                                numbers.add(((org.apache.poi.xssf.usermodel.XSSFCell) cell).getRawValue());
                    }
                    observation.put("numericCells", numbers);
                } else {
                    try (var reader = new com.lowagie.text.pdf.PdfReader(response.getContentAsByteArray())) {
                        observation.put("pdfText", new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1));
                    }
                }
                exports.add(observation);
            }
        }
        receipt("r2-event-export-routes", Map.of("observations", exports,
                "scope", "TWO_EXACT_ALIASES_THREE_FORMATS_ACTUAL_GUARDED_HTTP_AND_EXPORTER; MONEY_POLICY_AND_PUBLICATION_OPEN"));
        var foreignCreator = r2Creator("0900000294"); String foreignToken = r2Token(foreignCreator, "CLAN_HEAD");
        var tenantExports = new ArrayList<Map<String, Object>>();
        for (String suffix : java.util.List.of("transparency-report/export", "transparency/export")) {
            String exportPath = "/api/v1/events/EVT_API01B_R2/" + suffix;
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            var isolated = mvc.perform(get(exportPath).param("format", "csv")
                    .header("Authorization", "Bearer " + foreignToken)).andReturn().getResponse();
            assertEquals(404,isolated.getStatus(),"Foreign trusted clan cannot read target event");
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            var selected = mvc.perform(get(exportPath).param("format", "csv")
                    .header("Authorization", "Bearer " + foreignToken).header("X-Clan-Id", clan)).andReturn().getResponse();
            assertEquals(403,selected.getStatus(),"PR67 must reject conflicting clan header");
            tenantExports.add(Map.of("path", exportPath, "foreignJwtWithoutHeaderStatus", isolated.getStatus(),
                    "foreignJwtWithTargetClanHeaderStatus", selected.getStatus(), "foreignJwtWithHeaderCanRead", selected.getStatus() == 200,
                    "scope", "SYNTHETIC_TWO_CLANS_REAL_SIGNATURE_SESSION_FILTER_AND_EXPORT_SERVICE; OUT_OF_SCOPE_RUNTIME_FINDING"));
        }
        receipt("r2-export-tenant-boundaries", Map.of("observations", tenantExports));


    }


    @Test
    void r2SourceBoundRequestHeadersParametersAndValidationDescriptors() throws Exception {
        var mappings = context.getBean("requestMappingHandlerMapping",
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        var validator = context.getBean(jakarta.validation.Validator.class);
        var observations = new ArrayList<Map<String, Object>>();
        for (var entry : mappings.getHandlerMethods().entrySet()) {
            if (!entry.getValue().getBeanType().getName().startsWith("com.familyfund.")) continue;
            var parameters = new ArrayList<Map<String, Object>>();
            for (var parameter : entry.getValue().getMethodParameters()) {
                var fact = new java.util.LinkedHashMap<String, Object>();
                fact.put("javaType", parameter.getGenericParameterType().getTypeName());
                var header = parameter.getParameterAnnotation(org.springframework.web.bind.annotation.RequestHeader.class);
                if (header != null) fact.put("header", Map.of("name", !header.name().isEmpty() ? header.name() : !header.value().isEmpty() ? header.value() : String.valueOf(parameter.getParameterName()), "required", header.required()));
                var query = parameter.getParameterAnnotation(org.springframework.web.bind.annotation.RequestParam.class);
                if (query != null) fact.put("query", Map.of("name", !query.name().isEmpty() ? query.name() : !query.value().isEmpty() ? query.value() : String.valueOf(parameter.getParameterName()),
                        "required", query.required(), "defaultValue", query.defaultValue().equals(org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE) ? "NO_DEFAULT" : query.defaultValue()));
                var part = parameter.getParameterAnnotation(org.springframework.web.bind.annotation.RequestPart.class);
                if (part != null) fact.put("multipartPart", Map.of("name", !part.name().isEmpty() ? part.name() : part.value(), "required", part.required()));
                var body = parameter.getParameterAnnotation(org.springframework.web.bind.annotation.RequestBody.class);
                if (body != null) {
                    fact.put("bodyRequired", body.required());
                    var props = new java.util.TreeMap<String, Object>();
                    for (var property : validator.getConstraintsForClass(parameter.getParameterType()).getConstrainedProperties()) {
                        props.put(property.getPropertyName(), property.getConstraintDescriptors().stream().map(c -> Map.of(
                                "annotation", c.getAnnotation().annotationType().getName(), "attributes", c.getAttributes().entrySet().stream()
                                        .filter(e -> !java.util.Set.of("message", "groups", "payload").contains(e.getKey()))
                                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> String.valueOf(e.getValue()))))).toList());
                    }
                    fact.put("beanValidationProperties", props);
                }
                parameters.add(fact);
            }
            observations.add(Map.of("handler", entry.getValue().getMethod().toGenericString(),
                    "paths", new java.util.TreeSet<>(entry.getKey().getPatternValues()),
                    "methods", entry.getKey().getMethodsCondition().getMethods().stream().map(Enum::name).sorted().toList(),
                    "consumes", entry.getKey().getConsumesCondition().getConsumableMediaTypes().stream().map(Object::toString).sorted().toList(),
                    "parameters", parameters));
        }
        observations.sort(java.util.Comparator.comparing(r -> r.get("handler").toString()));
        receipt("r2-request-bindings", Map.of("observations", observations,
                "scope", "ACTUAL_REGISTERED_METHOD_PARAMETERS_AND_VALIDATOR_DESCRIPTORS; NO_ENDPOINT_SUCCESS_INFERENCE"));
    }


    private Map<String, Object> r3ReportProbe(String name,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            int expected, java.util.List<Map<String, Object>> evidence) throws Exception {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        var result = mvc.perform(request).andReturn();
        var response = result.getResponse();
        if (expected != 0) assertEquals(expected, response.getStatus(), name);
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("case", name); row.put("status", response.getStatus());
        row.put("contentType", String.valueOf(response.getContentType()));
        row.put("handler", result.getHandler() instanceof org.springframework.web.method.HandlerMethod h
                ? h.getMethod().toGenericString() : "FILTER_OR_FRAMEWORK");
        var headers = new java.util.LinkedHashMap<String, Object>();
        for (String h : response.getHeaderNames()) headers.put(h, response.getHeaders(h));
        row.put("responseHeaders", headers);
        byte[] bytes = response.getContentAsByteArray();
        row.put("bytes", bytes.length);
        row.put("sha256", java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        if (String.valueOf(response.getContentType()).contains("json")) {
            row.put("rawJson", response.getContentAsString());
            row.put("body", applicationMapper.readTree(bytes));
        } else if (response.getStatus() == 200) {
            assertEquals("no-store", response.getHeader("Cache-Control"));
            assertTrue(response.getHeader("Content-Disposition").contains("attachment"));
            if (String.valueOf(response.getContentType()).contains("spreadsheetml")) {
                var cells = new ArrayList<String>();
                try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
                    assertTrue(book.getNumberOfSheets() > 0);
                    for (var sheet : book) for (var line : sheet) for (var cell : line)
                        cells.add(cell.toString());
                }
                row.put("decodedCells", cells); row.put("formatValidated", "xlsx");
            } else if (String.valueOf(response.getContentType()).contains("pdf")) {
                try (var reader = new com.lowagie.text.pdf.PdfReader(bytes)) {
                    assertTrue(reader.getNumberOfPages() > 0);
                    row.put("decodedText", new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1));
                }
                row.put("formatValidated", "pdf");
            } else {
                assertTrue(String.valueOf(response.getContentType()).contains("csv"));
                row.put("decodedText", response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
                row.put("formatValidated", "csv");
            }
            // Exact synthetic response bytes retained; never include Authorization request headers.
            row.put("rawBytesBase64", java.util.Base64.getEncoder().encodeToString(bytes));
        }
        evidence.add(row); return row;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void r3ExactFinancialReportRoutes() throws Exception {
        var creator = r2Creator("0900000391"); var foreign = r2Creator("0900000392");
        String token = r2Token(creator, "CLAN_HEAD"); String foreignToken = r2Token(foreign, "CLAN_HEAD");
        String branchToken = r2Token(creator, "BRANCH_HEAD");
        String clan = creator.path("clan").path("clanId").asText();
        String member = creator.path("member").path("memberId").asText();
        String account = creator.path("account").path("accountId").asText();
        var members = context.getBean(com.familyfund.genealogy.internal.repository.MemberRepository.class);
        var branches = context.getBean(com.familyfund.genealogy.internal.repository.FamilyBranchRepository.class);
        var root = members.findById(member).orElseThrow().getBranch();
        var sibling = branches.saveAndFlush(com.familyfund.genealogy.internal.entity.FamilyBranch.builder()
                .branchId("BR_API01B_R3_OTHER").clanId(clan).branchName("Synthetic sibling R3").generationLevel(1).build());
        var siblingMember = members.saveAndFlush(com.familyfund.genealogy.internal.entity.Member.builder()
                .memberId("MB_API01B_R3_OTHER").fullName("Synthetic sibling R3").gender("Male").generation(1).branch(sibling).build());
        var child = branches.saveAndFlush(com.familyfund.genealogy.internal.entity.FamilyBranch.builder()
                .branchId("BR_API01B_R3_CHILD").clanId(clan).branchName("Synthetic child R3").generationLevel(2).parentBranch(root).build());
        var childMember = members.saveAndFlush(com.familyfund.genealogy.internal.entity.Member.builder()
                .memberId("MB_API01B_R3_CHILD").fullName("Synthetic child R3").gender("Male").generation(2).branch(child).build());
        var events = context.getBean(com.familyfund.event.internal.repository.EventRepository.class);
        events.saveAndFlush(com.familyfund.event.internal.entity.Event.builder().eventId("EVT_API01B_R3").clanId(clan)
                .eventName("Synthetic report R3").location("Synthetic local fixture").eventDatetime(java.time.Instant.now().plusSeconds(86400))
                .createdBy(account).status(com.familyfund.event.api.dto.EventStatus.RegistrationOpen).build());
        for (var payer : java.util.List.of(member, siblingMember.getMemberId(), childMember.getMemberId())) {
            var cash = mvc.perform(post("/api/v1/contributions/cash").header("Authorization", "Bearer " + token)
                    .contentType("application/json").content(applicationMapper.writeValueAsString(Map.of(
                            "eventId", "EVT_API01B_R3", "payerMemberId", payer, "amount", new BigDecimal("0.50"), "paymentMethod", "Cash")))).andReturn();
            assertEquals(201, cash.getResponse().getStatus());
        }
        var jdbc = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        for (int year : java.util.List.of(2025, 2026)) {
            jdbc.update("INSERT INTO immutable_ledgers (transaction_id,clan_id,event_id,transaction_type,amount,running_balance,description,created_by_account_id,approved_by_account_id,created_at) VALUES (?,?,?,'SurplusTransfer',?,?,?, ?,?,?)",
                    "LDG_R3_" + year, clan, "EVT_API01B_R3", new BigDecimal("0.50"),
                    new BigDecimal(year == 2025 ? "0.50" : "1.00"), "Synthetic R3 ledger", account, account,
                    java.sql.Timestamp.from(java.time.Instant.parse(year + "-06-15T02:00:00Z")));
        }
        var facts = new ArrayList<Map<String, Object>>();
        String[] families = {"annual-fund-flow", "branch-contributions", "contributions-list", "financial-vouchers"};
        String[] getHandlers = {"getAnnualFundFlow", "getBranchContributions", "getContributionsList", "getFinancialVouchers"};
        String[] exportHandlers = {"exportAnnualFundFlow", "exportBranchContributions", "exportContributionsList", "exportFinancialVouchers"};
        for (int i=0; i<families.length; i++) {
            String path = "/api/v1/reports/" + families[i];
            for (String suffix : java.util.List.of("", "/export")) {
                String route = path + suffix; boolean export = !suffix.isEmpty();
                requireRegistered(org.springframework.web.bind.annotation.RequestMethod.GET, route);
                var success = get(route).header("Authorization", "Bearer " + token);
                if (i==3) success.param("eventId", "EVT_API01B_R3");
                var defaultResult = r3ReportProbe(route + " defaults", success, 200, facts);
                assertTrue(defaultResult.get("handler").toString().contains(export ? exportHandlers[i] : getHandlers[i]));
                if (export) {
                    assertEquals("xlsx", defaultResult.get("formatValidated"));
                    for (String format : java.util.List.of("xlsx", "csv", "pdf")) {
                        var req = get(route).header("Authorization", "Bearer " + token).param("format", format);
                        if (i==0) req.param("fromYear", "2026").param("toYear", "2026");
                        if (i==1) req.param("maSuKien", "EVT_API01B_R3").param("branchId", root.getBranchId());
                        if (i==2) req.param("eventId", "EVT_API01B_R3").param("type", "Cash").param("branchId", root.getBranchId());
                        if (i==3) req.param("eventId", "EVT_API01B_R3").param("voucherType", "Contribution");
                        var result = r3ReportProbe(route + " filtered " + format, req, 200, facts);
                        assertEquals(format, result.get("formatValidated"));
                    }
                } else {
                    var req = get(route).header("Authorization", "Bearer " + token);
                    if (i==0) req.param("fromYear", "2026").param("toYear", "2026");
                    if (i==1) req.param("maSuKien", "EVT_API01B_R3").param("year", Integer.toString(java.time.Year.now().getValue())).param("branchId", root.getBranchId());
                    if (i==2) req.param("eventId", "EVT_API01B_R3").param("type", "Cash").param("branchId", root.getBranchId()).param("page", "0").param("size", "1").param("from", "2020-01-01").param("to", "2030-01-01");
                    if (i==3) req.param("eventId", "EVT_API01B_R3").param("voucherType", "Contribution").param("size", "1");
                    var filtered = r3ReportProbe(route + " explicit filters", req, 200, facts);
                    var body = (tools.jackson.databind.JsonNode) filtered.get("body");
                    if (i==0) { assertEquals(1, body.path("data").path("years").size()); assertEquals(2026,body.path("data").path("years").get(0).path("year").asInt()); }
                    if (i==1) assertEquals(root.getBranchId(), body.path("data").path("filters").path("branchId").asText());
                    if (i==2 || i==3) assertEquals(1, body.path("data").path("page").path("size").asInt());
                    if (i==2) assertEquals("Cash", body.path("data").path("filters").path("type").asText());
                    if (i==3) assertEquals("Contribution", body.path("data").path("filters").path("voucherType").asText());
                }
                r3ReportProbe(route + " anonymous", get(route), 401, facts);
                var denied = get(route).header("Authorization", "Bearer " + r2Token(creator, "UNRELATED"));
                if (i==3) denied.param("eventId", "EVT_API01B_R3");
                r3ReportProbe(route + " unrelated role", denied, 403, facts);
                var invalid = get(route).header("Authorization", "Bearer " + token);
                if (i==0) invalid.param("fromYear", "invalid");
                if (i==1) invalid.param("year", "invalid");
                if (i==2) invalid.param("from", "invalid");
                if (i==3) invalid.param("eventId", "EVT_API01B_R3").param("voucherType", "invalid");
                var error = r3ReportProbe(route + " invalid filter", invalid, 400, facts);
                assertFalse(((tools.jackson.databind.JsonNode) error.get("body")).path("success").asBoolean());
                if (export) {
                    var invalidFormat = get(route).header("Authorization", "Bearer " + token).param("format", "invalid");
                    if (i==3) invalidFormat.param("eventId", "EVT_API01B_R3");
                    r3ReportProbe(route + " invalid format", invalidFormat, 400, facts);
                }
                for (boolean spoofHeader : java.util.List.of(false, true)) {
                    var foreignReq = get(route).header("Authorization", "Bearer " + foreignToken);
                    if (i==3 || i==1 || i==2) foreignReq.param("eventId", "EVT_API01B_R3");
                    if (export) foreignReq.param("format", "csv");
                    if (spoofHeader) foreignReq.header("X-Clan-Id", clan);
                    r3ReportProbe(route + " foreign JWT targetHeader=" + spoofHeader, foreignReq, 0, facts);
                }
                var branchReq = get(route).header("Authorization", "Bearer " + branchToken);
                if (i==3) branchReq.param("eventId", "EVT_API01B_R3");
                if (export) branchReq.param("format", "csv");
                r3ReportProbe(route + " actual branch-head scope", branchReq, i==0 ? 403 : 200, facts);
                if (i==1 || i==2) {
                    var siblingReq = get(route).header("Authorization", "Bearer " + branchToken).param("branchId", sibling.getBranchId());
                    if (export) siblingReq.param("format", "csv");
                    r3ReportProbe(route + " branch-head sibling filter", siblingReq, 0, facts);
                }
            }
        }
        receipt("r3-financial-report-routes", Map.of("observations", facts, "syntheticClan", clan,
                "rootBranch", root.getBranchId(), "siblingBranch", sibling.getBranchId(), "childBranch", child.getBranchId(),
                "scope", "EXACT_EIGHT_ROUTES_REAL_JWT_HANDLERS_FILTERS_DB_EXPORTS; OBSERVED_SCOPE_IS_NOT_APPROVED_SECURITY_POLICY",
                "publication", "HOLD", "productionFixes", "NOT_AUTHORIZED"));
    }

}


/** R4 only: a separate real servlet context; inherited MOCK guards are untouched. */
@org.springframework.boot.test.context.SpringBootTest(classes = com.familyfund.FamilyfundApiApplication.class,
        webEnvironment = org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.port=0", "server.tomcat.accesslog.enabled=false",
                "app.backup.schedule.enabled=false"})
@org.springframework.test.context.TestPropertySource("classpath:openapi-generation.properties")
@org.springframework.context.annotation.Import(OpenApiSettlementWireTest.WireConfiguration.class)
@org.junit.jupiter.api.TestInstance(org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=OpenApiSettlementWireTest.CleanupListener.class, mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.junit.jupiter.api.Tag("integration")
class OpenApiSettlementWireTest {
    static final String ROUTE = "/api/v1/settlements/submit-receipts";
    static final java.util.concurrent.ConcurrentMap<String,Map<String,Object>> BINDINGS = new java.util.concurrent.ConcurrentHashMap<>();
    @org.springframework.beans.factory.annotation.Autowired org.springframework.context.ConfigurableApplicationContext context;
    @org.springframework.beans.factory.annotation.Autowired tools.jackson.databind.ObjectMapper mapper;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.familyfund.core.storage.SupabaseStorageAdapter storage;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.familyfund.notification.internal.push.LoggingPushNotificationSender push;
    int port;
    Path runtime;
    final java.util.List<Map<String,Object>> observations = new ArrayList<>();

    static Path runtimeRoot() {
        var target = com.familyfund.testsupport.IsolatedDatabasePolicy.target(System.getenv());
        try {
            String run = tools.jackson.databind.json.JsonMapper.builder().build().readTree(Files.readString(target.manifest())).path("runId").asText();
            if (!run.matches("[a-f0-9]{16}")) throw new IllegalStateException("Unsafe run identity");
            Path root = Path.of("build/api01b/diagnostic-verification-r4/form/runtime",run).toAbsolutePath();
            for (Path p = root; p != null; p = p.getParent())
                if (Files.exists(p,java.nio.file.LinkOption.NOFOLLOW_LINKS) && (Files.isSymbolicLink(p) || Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS).isOther()))
                    throw new IllegalStateException("Redirected wire output");
            return root;
        } catch (java.io.IOException e) { throw new IllegalStateException("Wire output unavailable"); }
    }
    @org.springframework.test.context.DynamicPropertySource
    static void wireDirectories(org.springframework.test.context.DynamicPropertyRegistry r) {
        Path root=runtimeRoot();
        try { Files.createDirectories(root.resolve("multipart")); } catch (java.io.IOException e) { throw new IllegalStateException("Wire temp directory unavailable"); }
        r.add("spring.servlet.multipart.location",()->root.resolve("multipart").toString());
        r.add("app.backup.directory",()->root.resolve("backup-never-used").toString());
    }
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class WireConfiguration implements org.springframework.web.servlet.config.annotation.WebMvcConfigurer {
        @org.springframework.context.annotation.Bean WireBindingGuard wireBindingGuard(org.springframework.core.env.Environment env) {return new WireBindingGuard(env);}
        @Override public void addInterceptors(org.springframework.web.servlet.config.annotation.InterceptorRegistry registry) {
            registry.addInterceptor(new org.springframework.web.servlet.HandlerInterceptor() {
                @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest req,jakarta.servlet.http.HttpServletResponse res,Object handler) throws Exception {
                    if (req.getDispatcherType()==jakarta.servlet.DispatcherType.ERROR) return true;
                    if (!req.getMethod().equals("POST") || !req.getRequestURI().equals(ROUTE)) {res.setStatus(404);return false;}
                    String id=req.getHeader("X-API01B-Case");
                    if (id==null || !id.matches("[a-z0-9-]+")) {res.setStatus(400);return false;}
                    var facts=new java.util.LinkedHashMap<String,Object>();
                    facts.put("handler",handler instanceof org.springframework.web.method.HandlerMethod h?h.getMethod().toGenericString():"FRAMEWORK");
                    facts.put("query",String.valueOf(req.getQueryString()));
                    facts.put("parameters",req.getParameterMap());
                    BINDINGS.put(id,facts);return true;
                }
            });
        }
    }
    static final class WireBindingGuard implements org.springframework.boot.web.server.WebServerFactoryCustomizer<org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory>, org.springframework.core.Ordered {
        final org.springframework.core.env.Environment env;
        WireBindingGuard(org.springframework.core.env.Environment env) {this.env=env;}
        @Override public int getOrder(){return org.springframework.core.Ordered.LOWEST_PRECEDENCE;}
        static void requireSafe(org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory factory,org.springframework.core.env.Environment env) {
            if (!"127.0.0.1".equals(env.getProperty("server.address")) || !"0".equals(env.getProperty("server.port"))
                    || factory.getAddress()==null || !"127.0.0.1".equals(factory.getAddress().getHostAddress()) || factory.getPort()!=0)
                throw com.familyfund.testsupport.IsolatedDatabasePolicy.denied(com.familyfund.testsupport.IsolatedDatabasePolicy.Reason.WIRE_FACTORY_BIND);
        }
        static void requireSafeConnector(org.apache.catalina.connector.Connector connector) {
            Object address=connector.getProperty("address");
            String text=address instanceof java.net.InetAddress a?a.getHostAddress():String.valueOf(address);
            if (!"127.0.0.1".equals(text) || connector.getPort()!=0) throw com.familyfund.testsupport.IsolatedDatabasePolicy.denied(com.familyfund.testsupport.IsolatedDatabasePolicy.Reason.WIRE_CONNECTOR_BIND);
        }
        @Override public void customize(org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory factory) {
            requireSafe(factory,env);
            var target=com.familyfund.testsupport.IsolatedDatabasePolicy.target(System.getenv());
            com.familyfund.testsupport.IsolatedDatabasePolicy.validate((org.springframework.core.env.ConfigurableEnvironment)env,target,()->com.familyfund.testsupport.IsolatedDatabasePolicy.inspectDocker(target));
            factory.addConnectorCustomizers(WireBindingGuard::requireSafeConnector);
        }
    }
    void writeReceipt(String name,Object value) throws Exception {
        assertEquals(runtimeRoot(),runtime);
        Path p=runtime.resolve(name+".json");
        Files.writeString(p,mapper.writeValueAsString(value),java.nio.charset.StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE_NEW);
    }
    @Test void actualSettlementServletWireMatrix() throws Exception {
        runtime=runtimeRoot();
        writeReceipt("phase-test-entered",Map.of("phase","TEST_METHOD_ENTERED"));
        var server=((org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext)context).getWebServer();
        port=server.getPort();assertTrue(port>0);
        var tomcat=((org.springframework.boot.tomcat.TomcatWebServer)server).getTomcat();
        var connectors=tomcat.getService().findConnectors();assertEquals(1,connectors.length);
        var bound=(java.net.InetAddress)connectors[0].getProperty("address");assertEquals("127.0.0.1",bound.getHostAddress());assertEquals(port,connectors[0].getLocalPort());
        assertEquals(java.util.Set.of("isolated-test"),java.util.Set.of(context.getEnvironment().getActiveProfiles()));
        int scheduled=context.getBeansOfType(org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class).values().stream().mapToInt(p->p.getScheduledTasks().size()).sum();assertEquals(0,scheduled);
        assertTrue(context.getBeansOfType(org.springframework.ai.vectorstore.VectorStore.class).isEmpty());
        assertEquals("https://storage.example.invalid",context.getEnvironment().getProperty("app.storage.supabase-url"));
        assertEquals("log",context.getEnvironment().getProperty("app.notification.push.provider"));assertFalse(context.containsBean("moments"));
        writeReceipt("startup-safety",Map.of("address",bound.getHostAddress(),"port",port,"scheduledTasks",scheduled,"databaseGuard","VERIFIED","storage","SYNTHETIC_INVALID_ENDPOINT_NO_FILES","push","LOG_ONLY","backupLifecycle","NOT_EXECUTED"));
        seed();
        String token=context.getBean(com.familyfund.core.security.JwtTokenProvider.class).generateAccessToken("ACC_R4_WIRE","CLN_R4_WIRE","MEM_R4_WIRE","Synthetic",java.util.Set.of("ROLE_CLAN_HEAD"));
        String denied=context.getBean(com.familyfund.core.security.JwtTokenProvider.class).generateAccessToken("ACC_R4_WIRE","CLN_R4_WIRE","MEM_R4_WIRE","Synthetic",java.util.Set.of("ROLE_UNRELATED"));
        var cases=new ArrayList<Map<String,String>>();
        for(String id:java.util.List.of("json-success","json-missing-id","json-null-id","json-missing-amount","json-null-amount","json-negative","json-malformed","json-query-only","json-conflict","json-optional",
                "form-parts-only","form-query-only","form-conflict","form-missing-id","form-missing-amount","form-empty-id","form-empty-amount","form-null-amount","form-optional","form-malformed-boundary","unsupported-text","unsupported-urlencoded","auth-missing","auth-invalid","role-denied")) {
            String voucher="ADV_R4_"+cases.size();String other="ADV_R4_Q"+cases.size();seedAdvance(voucher);seedAdvance(other);
            String json="{\"advanceVoucherId\":\""+voucher+"\",\"actualExpenseAmount\":0.50}";
            String query="";String media="application/json";String body=json;String credential=token;
            switch(id) {
                case "json-missing-id"->body="{\"actualExpenseAmount\":0.50}";
                case "json-null-id"->body="{\"advanceVoucherId\":null,\"actualExpenseAmount\":0.50}";
                case "json-missing-amount"->body="{\"advanceVoucherId\":\""+voucher+"\"}";
                case "json-null-amount"->body="{\"advanceVoucherId\":\""+voucher+"\",\"actualExpenseAmount\":null}";
                case "json-negative"->body=json.replace("0.50","-0.01");
                case "json-malformed"->body="{";
                case "json-query-only"->{body="{}";query="?advanceVoucherId="+voucher+"&actualExpenseAmount=0.50";}
                case "json-conflict"->query="?advanceVoucherId="+other+"&actualExpenseAmount=0.99";
                case "json-optional"->body=json.substring(0,json.length()-1)+",\"expenseNotes\":\"synthetic optional\",\"invoiceAttachmentUrl\":\"https://receipt.example.invalid/synthetic\"}";
                case "unsupported-text"->media="text/plain";
                case "unsupported-urlencoded"->{media="application/x-www-form-urlencoded";body="advanceVoucherId="+voucher+"&actualExpenseAmount=0.50";}
                case "auth-missing"->credential="";
                case "auth-invalid"->credential="synthetic-invalid";
                case "role-denied"->credential=denied;
            }
            if(id.startsWith("form-")) {
                media="multipart/form-data; boundary=API01BR4BOUNDARY";
                var fields=new java.util.LinkedHashMap<String,String>();fields.put("advanceVoucherId",voucher);fields.put("actualExpenseAmount","0.50");
                if(id.equals("form-query-only")){fields.clear();query="?advanceVoucherId="+voucher+"&actualExpenseAmount=0.50";}
                if(id.equals("form-conflict"))query="?advanceVoucherId="+other+"&actualExpenseAmount=0.99";
                if(id.equals("form-missing-id"))fields.remove("advanceVoucherId");
                if(id.equals("form-missing-amount"))fields.remove("actualExpenseAmount");
                if(id.equals("form-empty-id"))fields.put("advanceVoucherId","");
                if(id.equals("form-empty-amount"))fields.put("actualExpenseAmount","");
                if(id.equals("form-null-amount"))fields.put("actualExpenseAmount","null");
                if(id.equals("form-optional")){fields.put("expenseNotes","synthetic optional");fields.put("invoiceAttachmentUrl","https://receipt.example.invalid/synthetic");}
                StringBuilder data=new StringBuilder();
                fields.forEach((k,v)->data.append("--API01BR4BOUNDARY\r\nContent-Disposition: form-data; name=\"").append(k).append("\"\r\n\r\n").append(v).append("\r\n"));
                data.append("--API01BR4BOUNDARY--\r\n");body=data.toString();
                if(id.equals("form-malformed-boundary"))media="multipart/form-data; boundary=DIFFERENTBOUNDARY";
            }
            perform(id,voucher,other,media,query,body,credential);
            cases.add(Map.of("id",id));
        }
        assertEquals(EXPECTED.keySet(), observations.stream().map(o -> (String)o.get("case")).collect(java.util.stream.Collectors.toSet()));
        assertEquals(25, observations.size());
        assertEquals(6, observations.stream().filter(o -> o.get("status").equals(201)).count());
        org.mockito.Mockito.verifyNoInteractions(storage);
        assertFalse(push.isEnabled());assertEquals("log",push.providerName());
        org.mockito.Mockito.verify(push,org.mockito.Mockito.never()).send(org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.any());
        writeReceipt("wire-matrix",Map.of("status","OBSERVED_NOT_FORM_ACCEPTED","observations",observations,"files","NOT_EXECUTED_BLOCKED","tokenValues","NOT_RETAINED"));
    }
    void seed() {
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(s->{
            context.getBean(com.familyfund.genealogy.internal.repository.ClanRepository.class).saveAndFlush(com.familyfund.genealogy.internal.entity.Clan.builder().clanId("CLN_R4_WIRE").clanName("Synthetic R4 Wire").build());
            var branch=context.getBean(com.familyfund.genealogy.internal.repository.FamilyBranchRepository.class).saveAndFlush(com.familyfund.genealogy.internal.entity.FamilyBranch.builder().branchId("BR_R4_WIRE").clanId("CLN_R4_WIRE").branchName("Synthetic").generationLevel(1).build());
            context.getBean(com.familyfund.genealogy.internal.repository.MemberRepository.class).saveAndFlush(com.familyfund.genealogy.internal.entity.Member.builder().memberId("MEM_R4_WIRE").fullName("Synthetic R4").gender("Other").generation(1).branch(branch).build());
            context.getBean(com.familyfund.identity.internal.repository.UserAccountRepository.class).saveAndFlush(com.familyfund.identity.internal.entity.UserAccount.builder().accountId("ACC_R4_WIRE").memberId("MEM_R4_WIRE").phoneNumber("0900000491").passwordHash("{noop}synthetic").build());
            context.getBean(com.familyfund.event.internal.repository.EventRepository.class).saveAndFlush(com.familyfund.event.internal.entity.Event.builder().eventId("EVT_R4_WIRE").clanId("CLN_R4_WIRE").eventName("Synthetic").location("Synthetic").createdBy("ACC_R4_WIRE").eventDatetime(java.time.Instant.now().plusSeconds(86400)).status(com.familyfund.event.api.dto.EventStatus.RegistrationOpen).build());
            context.getBean(com.familyfund.event.internal.repository.EventTaskRepository.class).saveAndFlush(com.familyfund.event.internal.entity.EventTask.builder().taskId("TASK_R4_WIRE").eventId("EVT_R4_WIRE").taskName("Synthetic").createdBy("ACC_R4_WIRE").assignedMemberId("MEM_R4_WIRE").deadline(java.time.Instant.now().plusSeconds(3600)).advanceBudget(new BigDecimal("100.00")).status(com.familyfund.event.api.dto.TaskStatus.InProgress).build());
        });
    }
    void seedAdvance(String id) {
        context.getBean(com.familyfund.finance.internal.repository.AdvanceVoucherRepository.class).saveAndFlush(com.familyfund.finance.internal.entity.AdvanceVoucher.builder().advanceVoucherId(id).taskId("TASK_R4_WIRE").clanId("CLN_R4_WIRE").recipientMemberId("MEM_R4_WIRE").advanceAmount(new BigDecimal("1.00")).receivedDate(java.time.Instant.parse("2026-01-01T00:00:00Z")).settlementDeadline(java.time.Instant.parse("2026-01-02T00:00:00Z")).createdByAccountId("ACC_R4_WIRE").status(com.familyfund.finance.api.dto.AdvanceVoucherStatus.ChuaTatToan).build());
    }
    void perform(String id,String voucher,String other,String media,String query,String body,String token) throws Exception {
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+ROUTE+query)).timeout(java.time.Duration.ofSeconds(20)).header("Content-Type",media).header("X-API01B-Case",id);
        if(!token.isEmpty())request.header("Authorization","Bearer "+token);
        var before=snapshot();
        var jdbc=context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        var advanceBefore=jdbc.queryForMap("select * from advance_vouchers where advance_voucher_id=?",voucher);
        try(var client=java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).followRedirects(java.net.http.HttpClient.Redirect.NEVER).proxy(new java.net.ProxySelector(){
            @Override public java.util.List<java.net.Proxy> select(java.net.URI uri){return java.util.List.of(java.net.Proxy.NO_PROXY);}
            @Override public void connectFailed(java.net.URI uri,java.net.SocketAddress address,java.io.IOException e){}
        }).build()) {
            var response=client.send(request.POST(java.net.http.HttpRequest.BodyPublishers.ofString(body,java.nio.charset.StandardCharsets.UTF_8)).build(),java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if(observations.isEmpty())writeReceipt("phase-http-executed",Map.of("phase","HTTP_RESPONSE_OBSERVED"));
            var persisted=jdbc.queryForList("select * from expense_settlement_vouchers where advance_voucher_id in (?,?) order by advance_voucher_id",voucher,other);
            var fact=new java.util.LinkedHashMap<String,Object>();fact.put("case",id);fact.put("requestContentType",media);fact.put("query",query);fact.put("requestUtf8",body);fact.put("status",response.statusCode());fact.put("responseHeaders",response.headers().map());fact.put("responseUtf8",response.body());fact.put("binding",BINDINGS.getOrDefault(id,Map.of("handler","NOT_REACHED_FILTER_OR_PARSER")));fact.put("persisted",persisted);observations.add(fact);
            writeReceipt("case-"+id,fact);
            assertCase(id,voucher,other,response,persisted,before,advanceBefore);
        }
    }
    // Characterization expectations do not approve duplicate-conflict or monetary business policy.
    static final Map<String,Integer> EXPECTED=Map.ofEntries(
            Map.entry("json-success",201),
            Map.entry("json-missing-id",400),
            Map.entry("json-null-id",400),
            Map.entry("json-missing-amount",400),
            Map.entry("json-null-amount",400),
            Map.entry("json-negative",400),
            Map.entry("json-malformed",400),
            Map.entry("json-query-only",400),
            Map.entry("json-conflict",201),
            Map.entry("json-optional",201),
            Map.entry("form-parts-only",201),
            Map.entry("form-query-only",201),
            Map.entry("form-conflict",404),
            Map.entry("form-missing-id",400),
            Map.entry("form-missing-amount",400),
            Map.entry("form-empty-id",404),
            Map.entry("form-empty-amount",400),
            Map.entry("form-null-amount",400),
            Map.entry("form-optional",201),
            Map.entry("form-malformed-boundary",400),
            Map.entry("unsupported-text",415),
            Map.entry("unsupported-urlencoded",415),
            Map.entry("auth-missing",401),
            Map.entry("auth-invalid",401),
            Map.entry("role-denied",403));
    Map<String,java.util.List<String>> snapshot() {
        var jdbc=context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        var result=new java.util.TreeMap<String,java.util.List<String>>();
        for(String table:jdbc.queryForList("select tablename from pg_tables where schemaname='public' order by tablename",String.class)) {
            assertTrue(table.matches("[a-z][a-z0-9_]*"));
            // Sensitive columns remain in memory only. Receipts expose counts/hashes, never rows.
            var hashes=new ArrayList<String>();
            for(String row:jdbc.queryForList("select to_jsonb(t)::text from public.\""+table+"\" t order by to_jsonb(t)::text",String.class)) {
                try { hashes.add(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(row.getBytes(java.nio.charset.StandardCharsets.UTF_8)))); }
                catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException("Required row digest unavailable",e);}
            }
            // Assertions compare hashes only, so a failure cannot dump credential columns into JUnit output.
            result.put(table,hashes);
        }
        return result;
    }
    Map<String,Object> snapshotSummary(Map<String,java.util.List<String>> state) throws Exception {
        var result=new java.util.TreeMap<String,Object>();
        for(var entry:state.entrySet()) result.put(entry.getKey(),Map.of("count",entry.getValue().size(),"sha256",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(entry.getValue())))));
        return result;
    }
    void assertCase(String id,String voucher,String other,java.net.http.HttpResponse<String> response,
                    java.util.List<Map<String,Object>> persisted,Map<String,java.util.List<String>> before,
                    Map<String,Object> advanceBefore) throws Exception {
        assertEquals(EXPECTED.get(id),response.statusCode(),id);
        var envelope=mapper.readTree(response.body());
        assertEquals(response.statusCode()==201,envelope.path("success").asBoolean(),id);
        assertFalse(envelope.path("message").asText().isBlank(),id);
        String expectedHandler=id.startsWith("form-")?"submitReceiptsMultipart":"submitReceiptsJson";
        String handler=(String)BINDINGS.getOrDefault(id,Map.of("handler","NOT_REACHED_FILTER_OR_PARSER")).get("handler");
        if(id.startsWith("auth-")||id.startsWith("unsupported-")) assertEquals("NOT_REACHED_FILTER_OR_PARSER",handler,id);
        else assertTrue(handler.contains("SettlementController."+expectedHandler+"("),id+" handler");
        if(id.startsWith("auth-")) {
            assertTrue(envelope.has("data")&&envelope.path("data").isNull());assertFalse(envelope.has("timestamp"));
        } else assertDoesNotThrow(()->java.time.Instant.parse(envelope.path("timestamp").asText()));
        var errorFields=new java.util.TreeSet<String>();
        if(envelope.has("errors")) envelope.path("errors").properties().forEach(e->errorFields.add(e.getKey()));
        var expectedErrors=new java.util.TreeSet<String>();
        if(java.util.Set.of("json-missing-id","json-null-id","json-query-only").contains(id))expectedErrors.add("advanceVoucherId");
        if(java.util.Set.of("json-missing-amount","json-null-amount","json-negative","json-query-only").contains(id))expectedErrors.add("actualExpenseAmount");
        assertEquals(expectedErrors,errorFields,id);
        var expectedKeys=new java.util.TreeSet<>(java.util.Set.of("message","success"));
        if(!id.startsWith("auth-"))expectedKeys.add("timestamp");
        if(id.startsWith("auth-")||response.statusCode()==201)expectedKeys.add("data");
        if(!expectedErrors.isEmpty())expectedKeys.add("errors");
        var actualKeys=new java.util.TreeSet<String>();envelope.properties().forEach(e->actualKeys.add(e.getKey()));
        assertEquals(expectedKeys,actualKeys,id+" exact envelope keys");
        var jdbc=context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        var after=snapshot();assertEquals(before.keySet(),after.keySet());
        if(response.statusCode()!=201) {
            assertTrue(persisted.isEmpty(),id);assertEquals(before,after,id+" rejected state changed");
            assertFalse(envelope.has("data")&&!envelope.path("data").isNull());
        } else {
            assertEquals(1,persisted.size(),id);var row=persisted.getFirst();
            assertEquals(voucher,row.get("advance_voucher_id"));assertEquals("CLN_R4_WIRE",row.get("clan_id"));
            assertEquals("ACC_R4_WIRE",row.get("submitted_by_account_id"));assertEquals("ChoDoiSoat",row.get("status"));
            assertEquals(0,new BigDecimal("0.50").compareTo((BigDecimal)row.get("actual_expense_amount")));
            assertEquals(0,new BigDecimal("-0.50").compareTo((BigDecimal)row.get("difference_amount")));
            String notes=id.endsWith("optional")?"synthetic optional":null;
            String url=id.endsWith("optional")?"https://receipt.example.invalid/synthetic":null;
            assertEquals(notes,row.get("expense_notes"));assertEquals(url,row.get("invoice_attachment_url"));
            var data=envelope.path("data");
            assertEquals(row.get("settlement_voucher_id"),data.path("settlementVoucherId").asText());
            assertEquals(voucher,data.path("advanceVoucherId").asText());
            assertEquals("CLN_R4_WIRE",data.path("clanId").asText());
            assertEquals("ACC_R4_WIRE",data.path("submittedByAccountId").asText());
            Map<?,?> exactEnvelope=mapper.readerFor(Map.class).with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(response.body());
            Map<?,?> exactData=(Map<?,?>)exactEnvelope.get("data");
            for(var money:Map.of("advanceAmount","1.00","actualExpenseAmount","0.50","differenceAmount","-0.50").entrySet()) {
                assertInstanceOf(BigDecimal.class,exactData.get(money.getKey()),money.getKey());
                assertEquals(0,new BigDecimal(money.getValue()).compareTo((BigDecimal)exactData.get(money.getKey())),money.getKey());
            }
            assertEquals("ChoDoiSoat",data.path("advanceVoucherStatus").asText());assertEquals("ChoDoiSoat",data.path("settlementStatus").asText());
            assertEquals(notes,data.hasNonNull("expenseNotes")?data.path("expenseNotes").asText():null);
            assertEquals(url,data.hasNonNull("invoiceAttachmentUrl")?data.path("invoiceAttachmentUrl").asText():null);
            var current=jdbc.queryForMap("select * from advance_vouchers where advance_voucher_id=?",voucher);
            assertEquals("ChoDoiSoat",current.remove("status"));advanceBefore.remove("status");
            assertNotNull(current.remove("updated_at"));advanceBefore.remove("updated_at");assertEquals(advanceBefore,current);
            for(var entry:before.entrySet()) {
                String table=entry.getKey();
                if(!java.util.Set.of("expense_settlement_vouchers","advance_vouchers","notifications").contains(table))
                    assertEquals(entry.getValue(),after.get(table),id+" unexpected mutation "+table);
            }
            // All unrelated rows in mutable tables must remain byte-identical too.
            for(String table:java.util.List.of("expense_settlement_vouchers","advance_vouchers","notifications")) {
                var removed=new ArrayList<>(before.get(table));removed.removeAll(after.get(table));
                var added=new ArrayList<>(after.get(table));added.removeAll(before.get(table));
                assertEquals(table.equals("advance_vouchers")?1:0,removed.size(),id+" removed "+table);
                assertEquals(1,added.size(),id+" added "+table);
            }
            var notification=jdbc.queryForMap("select * from notifications where reference_type='SETTLEMENT_VOUCHER' and reference_id=?",row.get("settlement_voucher_id"));
            assertEquals("ACC_R4_WIRE",notification.get("recipient_account_id"));assertEquals("Finance",notification.get("category"));
            assertEquals("CLN_R4_WIRE",notification.get("clan_id"));assertEquals(false,notification.get("is_read"));
        }
        writeReceipt("state-"+id,Map.of("before",snapshotSummary(before),"after",snapshotSummary(after),"assertions","PASS","scope","ALL_PUBLIC_TABLE_ROWS_SYNTHETIC_DB_ONLY_SEQUENCES_AND_EXTERNAL_STORAGE_EXCLUDED"));
    }
    static final class CleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        OpenApiSettlementWireTest held;
        javax.sql.DataSource datasource;
        @Override public int getOrder(){return 1000;}
        @Override public void beforeTestMethod(org.springframework.test.context.TestContext tc) {
            held=(OpenApiSettlementWireTest)tc.getTestInstance();datasource=held.context.getBean(javax.sql.DataSource.class);
            assertTrue(held.context.isActive());
            held.runtime=runtimeRoot();
            try {held.writeReceipt("phase-context-started",Map.of("phase","CONTEXT_STARTED"));}
            catch(Exception error){throw new IllegalStateException("Wire output unavailable");}
        }
        @Override public void afterTestClass(org.springframework.test.context.TestContext tc) throws Exception {
            if(held==null)return;
            // DirtiesContext (order3000) ran first in reverse after-class order. Never reload the context.
            assertFalse(held.context.isActive(),"Framework must close full context");
            assertTrue(datasource instanceof com.zaxxer.hikari.HikariDataSource);
            assertTrue(((com.zaxxer.hikari.HikariDataSource)datasource).isClosed());
            assertTrue(held.port>0);
            try(var socket=new java.net.Socket()) {
                assertThrows(java.io.IOException.class,()->socket.connect(new java.net.InetSocketAddress("127.0.0.1",held.port),1000));
            }
            held.writeReceipt("listener-cleanup",Map.of("port",held.port,"address","127.0.0.1","listenerAbsent",true,"contextInactive",true,"datasourceClosed",true,
                    "frameworkClose","DIRTIES_CONTEXT_AFTER_CLASS","pid",ProcessHandle.current().pid(),"pidExit","REQUIRES_OUTER_LAUNCHER_RECEIPT"));
        }
    }

}

/** DB-free negative bind checks are added to the existing fixed safety task. */
class OpenApiSettlementWireSafetyTest {
    static java.util.stream.Stream<String> invalidCases() {
        return java.util.stream.Stream.of("missing-effective-address","ipv4-wildcard-effective","ipv6-wildcard-effective","external-effective","non-ephemeral-effective-port","missing-effective-port",
                "missing-factory-address","factory-ipv4-wildcard","factory-ipv6-wildcard","factory-external-address","factory-port-mismatch",
                "missing-connector-address","connector-ipv4-wildcard","connector-ipv6-wildcard","connector-external-address","connector-port-mismatch");
    }
    void validate(String id) throws Exception {
        var values=new java.util.HashMap<String,Object>();values.put("server.address","127.0.0.1");values.put("server.port","0");
        var factory=new org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory();factory.setPort(0);factory.setAddress(java.net.InetAddress.getByName("127.0.0.1"));
        var connector=new org.apache.catalina.connector.Connector();connector.setPort(0);if(!id.equals("missing-connector-address"))connector.setProperty("address","127.0.0.1");
        switch(id) {
            case "missing-effective-address"->values.remove("server.address");
            case "ipv4-wildcard-effective"->values.put("server.address","0.0.0.0");
            case "ipv6-wildcard-effective"->values.put("server.address","::");
            case "external-effective"->values.put("server.address","192.0.2.1");
            case "non-ephemeral-effective-port"->values.put("server.port","8080");
            case "missing-effective-port"->values.remove("server.port");
            case "missing-factory-address"->factory.setAddress(null);
            case "factory-ipv4-wildcard"->factory.setAddress(java.net.InetAddress.getByName("0.0.0.0"));
            case "factory-ipv6-wildcard"->factory.setAddress(java.net.InetAddress.getByName("::"));
            case "factory-external-address"->factory.setAddress(java.net.InetAddress.getByName("192.0.2.1"));
            case "factory-port-mismatch"->factory.setPort(8080);
            case "missing-connector-address"->{}
            case "connector-ipv4-wildcard"->connector.setProperty("address","0.0.0.0");
            case "connector-ipv6-wildcard"->connector.setProperty("address","::");
            case "connector-external-address"->connector.setProperty("address","192.0.2.1");
            case "connector-port-mismatch"->connector.setPort(8080);
            case "positive"->{}
            default->throw new IllegalArgumentException("Unknown synthetic case");
        }
        var env=new org.springframework.core.env.StandardEnvironment();env.getPropertySources().remove("systemProperties");env.getPropertySources().remove("systemEnvironment");
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("synthetic",values));
        try {
            if(id.startsWith("connector-")||id.equals("missing-connector-address")) {
                assertDoesNotThrow(()->OpenApiSettlementWireTest.WireBindingGuard.requireSafe(factory,env));
                OpenApiSettlementWireTest.WireBindingGuard.requireSafeConnector(connector);
            } else {
                assertDoesNotThrow(()->OpenApiSettlementWireTest.WireBindingGuard.requireSafeConnector(connector));
                OpenApiSettlementWireTest.WireBindingGuard.requireSafe(factory,env);
            }
        } finally {assertEquals(-1,connector.getLocalPort(),"No bind/start in pure validation");connector.destroy();}
    }
    @org.junit.jupiter.params.ParameterizedTest(name="{0}")
    @org.junit.jupiter.params.provider.MethodSource("invalidCases")
    void independentlyRejectsEachUnsafeCondition(String id) {
        assertThrows(IllegalStateException.class,()->validate(id),id);
    }
    @Test void acceptsValidFactoryAndConnectorWithoutBind() throws Exception {assertDoesNotThrow(()->validate("positive"));}
}
