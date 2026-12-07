package com.familyfund;

import com.familyfund.core.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Set;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real signatures, session verification, filters and committed disposable-database fixtures. */
@SpringBootTest
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@Tag("integration")
class TenantFindingJwtBoundaryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired PlatformTransactionManager transactions;

    @BeforeEach
    void committedFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
            for (String side : new String[]{"A", "B"}) {
                jdbc.update("INSERT INTO clans(clan_id,clan_name) VALUES (?,?) ON CONFLICT DO NOTHING",
                        "CLAN_TNR2_" + side, "Synthetic tenant " + side);
                jdbc.update("INSERT INTO family_branches(branch_id,clan_id,branch_name,generation_level) VALUES (?,?,?,1) ON CONFLICT DO NOTHING",
                        "BR_TNR2_" + side, "CLAN_TNR2_" + side, "Synthetic branch " + side);
                jdbc.update("INSERT INTO members(member_id,full_name,gender,generation,branch_id) VALUES (?,?,'Other',1,?) ON CONFLICT (member_id) DO UPDATE SET branch_id=EXCLUDED.branch_id",
                        "MEM_TNR2_" + side, "Synthetic member " + side, "BR_TNR2_" + side);
                jdbc.update("INSERT INTO user_accounts(account_id,member_id,phone_number,password_hash,account_status) VALUES (?,?,?,'synthetic-not-a-login-hash','Active') ON CONFLICT (account_id) DO UPDATE SET member_id=EXCLUDED.member_id,account_status='Active',session_version=0",
                        "ACC_TNR2_" + side, "MEM_TNR2_" + side, side.equals("A") ? "07000000001" : "07000000002");
                jdbc.update("DELETE FROM account_roles WHERE account_id=?", "ACC_TNR2_" + side);
                jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'ROLE_CLAN_HEAD')", "ACC_TNR2_" + side);
                jdbc.update("INSERT INTO events(event_id,clan_id,event_name,event_datetime,location,estimated_budget,status,created_by) VALUES (?,?,?,CURRENT_TIMESTAMP,'Synthetic fixture',0,'RegistrationOpen',?) ON CONFLICT DO NOTHING",
                        "EVT_TNR2_" + side, "CLAN_TNR2_" + side, "Synthetic event " + side, "ACC_TNR2_" + side);
                jdbc.update("INSERT INTO invitation_codes(invite_code,clan_id,invite_type,max_uses,used_count,is_active,created_by_account_id) VALUES (?,?,'GeneralClanInvite',10,0,true,?) ON CONFLICT DO NOTHING",
                        "INV_TNR2_" + side, "CLAN_TNR2_" + side, "ACC_TNR2_" + side);
            }
        });
    }

    String accessToken() {
        return tokens.generateAccessToken("ACC_TNR2_A", "CLAN_TNR2_A", "MEM_TNR2_A",
                "Synthetic caller", Set.of("ROLE_CLAN_HEAD"), 0);
    }

    @Test
    void foreignHeaderCannotSelectInvitationData() throws Exception {
        mvc.perform(get("/api/v1/invitations/general").header("Authorization", "Bearer " + accessToken())
                .header("X-Clan-Id", "CLAN_TNR2_B")).andExpect(status().isForbidden());
    }

    @Test
    void foreignHeaderCannotSelectTransparencyExport() throws Exception {
        mvc.perform(get("/api/v1/events/EVT_TNR2_B/transparency-report/export").param("format", "csv")
                .header("Authorization", "Bearer " + accessToken()).header("X-Clan-Id", "CLAN_TNR2_B"))
                .andExpect(status().isForbidden());
    }

    @Test
    void committedRoleRevocationInvalidatesOldTokenAuthorization() throws Exception {
        String token = accessToken();
        new TransactionTemplate(transactions).executeWithoutResult(ignored ->
                jdbc.update("DELETE FROM account_roles WHERE account_id='ACC_TNR2_A'"));
        mvc.perform(get("/api/v1/invitations/general").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    record MatrixCase(String id, String route, String role, String format, String scenario) {
        @Override public String toString() { return id + " " + role + " " + route + " " + format + " " + scenario; }
    }

    static java.util.stream.Stream<MatrixCase> originalMatrix() {
        var cases = new java.util.ArrayList<MatrixCase>();
        var routes = new java.util.ArrayList<String>();
        routes.add("/api/v1/invitations/general");
        for (String prefix : new String[]{"/api/v1/events", "/api/events"})
            for (String alias : new String[]{"transparency-report", "transparency"}) {
                routes.add(prefix + "/{eventId}/" + alias);
                routes.add(prefix + "/{eventId}/" + alias + "/export");
            }
        String[] scenarios = {"own-default", "own-header", "own-query", "own-both", "foreign-header", "foreign-query",
                "foreign-both", "foreign-query-wins", "own-query-over-foreign-header", "foreign-event-own-context",
                "foreign-event-no-selector", "missing-trusted-clan"};
        for (String route : routes) {
            boolean invitation = route.contains("invitations");
            for (String role : invitation ? new String[]{"CLAN_HEAD","ADMIN"} : new String[]{"CLAN_HEAD","BRANCH_HEAD","MEMBER","ADMIN"})
                for (String format : route.endsWith("/export") ? new String[]{"csv","xlsx","pdf"} : new String[]{null})
                    for (String scenario : scenarios) {
                        if (invitation && scenario.startsWith("foreign-event")) continue;
                        cases.add(new MatrixCase(String.format("T%04d", cases.size()+1),route,role,format,scenario));
                    }
        }
        org.assertj.core.api.Assertions.assertThat(cases).hasSize(788);
        return cases.stream();
    }

    void committed(Runnable action) {
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> action.run());
    }
    void roles(String... roles) {
        jdbc.update("DELETE FROM account_roles WHERE account_id='ACC_TNR2_A'");
        for (String role : roles) jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES ('ACC_TNR2_A',?)", role);
    }
    String token(String clan, String... roles) {
        return tokens.generateAccessToken("ACC_TNR2_A",clan,"MEM_TNR2_A","Synthetic caller",Set.of(roles),0);
    }

    @org.junit.jupiter.params.ParameterizedTest(name="{0}")
    @org.junit.jupiter.params.provider.MethodSource("originalMatrix")
    void matrix(MatrixCase c) throws Exception {
        committed(() -> roles("ROLE_" + c.role()));
        String scenario = c.scenario();
        boolean foreignEvent = scenario.startsWith("foreign-event");
        String route = c.route().replace("{eventId}", foreignEvent || scenario.startsWith("foreign-") || scenario.equals("missing-trusted-clan")
                ? "EVT_TNR2_B" : "EVT_TNR2_A");
        String header = null, query = null;
        switch (scenario) {
            case "own-header", "foreign-event-own-context" -> header="CLAN_TNR2_A";
            case "own-query" -> query="CLAN_TNR2_A";
            case "own-both" -> { header="CLAN_TNR2_A"; query="CLAN_TNR2_A"; }
            case "foreign-header", "missing-trusted-clan" -> header="CLAN_TNR2_B";
            case "foreign-query" -> query="CLAN_TNR2_B";
            case "foreign-both" -> { header="CLAN_TNR2_B"; query="CLAN_TNR2_B"; }
            case "foreign-query-wins" -> { header="CLAN_TNR2_A"; query="CLAN_TNR2_B"; }
            case "own-query-over-foreign-header" -> { header="CLAN_TNR2_B"; query="CLAN_TNR2_A"; }
        }
        var request = get(route).header("Authorization","Bearer " + token(scenario.equals("missing-trusted-clan") ? null : "CLAN_TNR2_A", "ROLE_" + c.role()));
        if (header!=null) request.header("X-Clan-Id",header);
        if (query!=null) request.param("clanId",query);
        if (c.format()!=null) request.param("format",c.format());
        int expected = foreignEvent ? 404 : scenario.startsWith("foreign-") || scenario.equals("missing-trusted-clan") ? 403 : 200;
        var response=mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
        if (expected==200 && c.format()!=null) assertExport(response.getContentAsByteArray(),response.getContentType(),response.getHeader("Content-Disposition"),c.format());
        else {
            String body=response.getContentAsString();
            org.assertj.core.api.Assertions.assertThat(body).doesNotContain("INV_TNR2_B","Synthetic event B");
            if (expected==200) org.assertj.core.api.Assertions.assertThat(body)
                    .contains(route.contains("invitations") ? "INV_TNR2_A" : "EVT_TNR2_A");
        }
        org.assertj.core.api.Assertions.assertThat(com.familyfund.core.tenant.TenantContext.getClanId()).isEqualTo("CLAN_DEFAULT");
        org.assertj.core.api.Assertions.assertThat(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    void assertExport(byte[] bytes, String type, String disposition, String format) throws Exception {
        org.assertj.core.api.Assertions.assertThat(disposition).contains("attachment;").endsWith("."+format+"\"");
        String text;
        if (format.equals("pdf")) {
            org.assertj.core.api.Assertions.assertThat(type).startsWith("application/pdf");
            try (var pdf=org.apache.pdfbox.Loader.loadPDF(bytes)) { text=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf); }
        } else if (format.equals("xlsx")) {
            org.assertj.core.api.Assertions.assertThat(type).contains("spreadsheetml");
            StringBuilder data=new StringBuilder();
            try (var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
                var formatter=new org.apache.poi.ss.usermodel.DataFormatter();
                for (var sheet:book) for (var row:sheet) for (var cell:row) data.append(formatter.formatCellValue(cell)).append(' ');
            }
            text=data.toString();
        } else {
            org.assertj.core.api.Assertions.assertThat(type).startsWith("text/csv");
            text=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
        }
        org.assertj.core.api.Assertions.assertThat(text).contains("Synthetic event A").doesNotContain("Synthetic event B");
        org.assertj.core.api.Assertions.assertThat(text).contains("0");
    }

    @org.junit.jupiter.params.ParameterizedTest(name="D4 {0}")
    @org.junit.jupiter.params.provider.ValueSource(strings={"revoked-role","Suspended","Deactivated","PendingApproval","unlinked","rebound","moved-clan","new-role-not-in-token","scoped-admin-revoked"})
    void fresh(String change) throws Exception {
        boolean member=change.equals("new-role-not-in-token"), admin=change.equals("scoped-admin-revoked");
        String role=member?"ROLE_MEMBER":admin?"ROLE_ADMIN":"ROLE_CLAN_HEAD";
        committed(() -> roles(role));
        String oldToken=token("CLAN_TNR2_A",role);
        String path="/api/v1/events/EVT_TNR2_A/transparency-report";
        mvc.perform(get(path).header("Authorization","Bearer "+oldToken)).andExpect(status().isOk());
        committed(() -> {
            switch(change) {
                case "revoked-role", "scoped-admin-revoked" -> roles();
                case "new-role-not-in-token" -> roles("ROLE_CLAN_HEAD");
                case "unlinked" -> jdbc.update("UPDATE user_accounts SET member_id=NULL WHERE account_id='ACC_TNR2_A'");
                case "rebound" -> {
                    jdbc.update("INSERT INTO members(member_id,full_name,gender,generation,branch_id) VALUES ('MEM_TNR2_C','Synthetic rebound','Other',1,'BR_TNR2_A') ON CONFLICT DO NOTHING");
                    jdbc.update("UPDATE user_accounts SET member_id='MEM_TNR2_C' WHERE account_id='ACC_TNR2_A'");
                }
                case "moved-clan" -> jdbc.update("UPDATE members SET branch_id='BR_TNR2_B' WHERE member_id='MEM_TNR2_A'");
                default -> jdbc.update("UPDATE user_accounts SET account_status=? WHERE account_id='ACC_TNR2_A'",change);
            }
        });
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT session_version FROM user_accounts WHERE account_id='ACC_TNR2_A'",Long.class)).isZero();
        org.assertj.core.api.Assertions.assertThat(tokens.validateToken(oldToken)).isTrue();
        mvc.perform(get(path).header("Authorization","Bearer "+oldToken)).andExpect(status().isForbidden());
    }

    @Test void remainingCurrentRolePreservesReportAccessWithoutElevatingOldToken() throws Exception {
        committed(() -> roles("ROLE_CLAN_HEAD","ROLE_MEMBER"));
        String token=token("CLAN_TNR2_A","ROLE_CLAN_HEAD","ROLE_MEMBER");
        committed(() -> roles("ROLE_MEMBER"));
        mvc.perform(get("/api/v1/events/EVT_TNR2_A/transparency-report").header("Authorization","Bearer "+token)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/invitations/general").header("Authorization","Bearer "+token)).andExpect(status().isForbidden());
    }

    @Test void targetTenantPositiveControlAndEmptyOwnListing() throws Exception {
        String b=tokens.generateAccessToken("ACC_TNR2_B","CLAN_TNR2_B","MEM_TNR2_B","Synthetic B",Set.of("ROLE_CLAN_HEAD"),0);
        mvc.perform(get("/api/v1/events/EVT_TNR2_B/transparency-report").header("Authorization","Bearer "+b)).andExpect(status().isOk());
        committed(() -> jdbc.update("UPDATE invitation_codes SET is_active=false WHERE clan_id='CLAN_TNR2_A'"));
        mvc.perform(get("/api/v1/invitations/general").header("Authorization","Bearer "+accessToken()))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data").isEmpty());
        committed(() -> jdbc.update("UPDATE invitation_codes SET is_active=true WHERE clan_id='CLAN_TNR2_A'"));
    }

    @Test void authenticationFailuresDoNotReturnProtectedData() throws Exception {
        String secret=environment.getProperty("app.jwt.secret");
        org.assertj.core.api.Assertions.assertThat(secret).startsWith("ci01-synthetic-");
        var expiredProvider=new JwtTokenProvider(secret,-1000,1000);
        String expired=expiredProvider.generateAccessToken("ACC_TNR2_A","CLAN_TNR2_A","MEM_TNR2_A","Synthetic",Set.of("ROLE_CLAN_HEAD"),0);
        for (String rejected:new String[]{"",accessToken()+"x",tokens.generateRefreshToken("ACC_TNR2_A",0),expired,
                tokens.generateAccessToken("ACC_TNR2_A","CLAN_TNR2_A","MEM_TNR2_A","Synthetic",Set.of("ROLE_CLAN_HEAD"),1)}) {
            var request=get("/api/v1/events/EVT_TNR2_A/transparency-report");
            if (!rejected.isEmpty()) request.header("Authorization","Bearer "+rejected);
            var response=mvc.perform(request).andReturn().getResponse();
            org.assertj.core.api.Assertions.assertThat(response.getStatus()).isIn(401,403);
            org.assertj.core.api.Assertions.assertThat(response.getContentAsString()).doesNotContain("EVT_TNR2_A","INV_TNR2_A");
        }
    }

    @Test void publicOnboardingPreviewAndTreeRemainPublic() throws Exception {
        mvc.perform(get("/api/v1/invitations/INV_TNR2_A")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/invitations/INV_TNR2_A/tree")).andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/invitations/INV_TNR2_A/join")
                .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
    }

    @Test void databaseRejectsMissingBranchOrClanInsteadOfCreatingOrphanMembership() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> committed(() -> jdbc.update("DELETE FROM family_branches WHERE branch_id='BR_TNR2_A'")))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> committed(() -> jdbc.update("DELETE FROM clans WHERE clan_id='CLAN_TNR2_A'")))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Autowired org.springframework.core.env.Environment environment;


    static java.util.stream.Stream<String> routes() {
        return originalMatrix().map(MatrixCase::route).distinct();
    }
    @org.junit.jupiter.params.ParameterizedTest(name="unrelated role {0}")
    @org.junit.jupiter.params.provider.MethodSource("routes")
    void denyRole(String route) throws Exception {
        String unrelated=token("CLAN_TNR2_A","ROLE_UNRELATED");
        var response=mvc.perform(get(route.replace("{eventId}","EVT_TNR2_A"))
            .header("Authorization","Bearer "+unrelated)).andExpect(status().isForbidden()).andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getContentAsString()).doesNotContain("INV_TNR2_A","EVT_TNR2_A");
    }
    @Test void defaultsAndMissingResources() throws Exception {
        var response=mvc.perform(get("/api/v1/events/EVT_TNR2_A/transparency-report/export")
            .header("Authorization","Bearer "+accessToken())).andExpect(status().isOk()).andReturn().getResponse();
        assertExport(response.getContentAsByteArray(),response.getContentType(),response.getHeader("Content-Disposition"),"xlsx");
        mvc.perform(get("/api/v1/events/EVT_TNR2_MISSING/transparency-report")
            .header("Authorization","Bearer "+accessToken())).andExpect(status().isNotFound());
    }
    @Test void missingAndSentinelClaimsDeny() throws Exception {
        for (String clan:new String[]{null,"CLAN_DEFAULT","bad/clan"}) {
            mvc.perform(get("/api/v1/invitations/general").header("Authorization","Bearer "+token(clan,"ROLE_CLAN_HEAD")))
                .andExpect(status().isForbidden());
        }
        String missingMember=tokens.generateAccessToken("ACC_TNR2_A","CLAN_TNR2_A",null,"Synthetic",Set.of("ROLE_CLAN_HEAD"),0);
        mvc.perform(get("/api/v1/invitations/general").header("Authorization","Bearer "+missingMember)).andExpect(status().isForbidden());
    }
    @Test void removedAccountDeniedByExistingSessionLookup() throws Exception {
        String token=accessToken();
        committed(() -> {
            jdbc.update("DELETE FROM invitation_codes WHERE created_by_account_id='ACC_TNR2_A'");
            jdbc.update("DELETE FROM events WHERE created_by='ACC_TNR2_A'");
            jdbc.update("DELETE FROM user_accounts WHERE account_id='ACC_TNR2_A'");
        });
        org.assertj.core.api.Assertions.assertThat(tokens.validateToken(token)).isTrue();
        var response=mvc.perform(get("/api/v1/invitations/general").header("Authorization","Bearer "+token)).andReturn().getResponse();
        org.assertj.core.api.Assertions.assertThat(response.getStatus()).isIn(401,403);
        org.assertj.core.api.Assertions.assertThat(response.getContentAsString()).doesNotContain("INV_TNR2_B");
    }
    @Autowired com.familyfund.core.security.AccountAccess liveIdentity;
    @Autowired jakarta.persistence.EntityManagerFactory entityManagers;
    @Test void identityReadCost() {
        var stats=entityManagers.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        boolean enabled=stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new com.familyfund.core.security.JwtPrincipal("ACC_TNR2_A","MEM_TNR2_A","CLAN_TNR2_A"),null,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CLAN_HEAD"))));
        try {
            long before=stats.getPrepareStatementCount(), started=System.nanoTime();
            var first=liveIdentity.current();
            var second=liveIdentity.current();
            long elapsed=System.nanoTime()-started, reads=stats.getPrepareStatementCount()-before;
            org.assertj.core.api.Assertions.assertThat(first).isEqualTo(second);
            org.assertj.core.api.Assertions.assertThat(first.clanId()).isEqualTo("CLAN_TNR2_A");
            org.assertj.core.api.Assertions.assertThat(reads).isGreaterThanOrEqualTo(2);
            System.out.println("TNR2_IDENTITY_COST calls=2 preparedStatements="+reads+" elapsedNanos="+elapsed);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            stats.setStatisticsEnabled(enabled);
        }
    }
}
