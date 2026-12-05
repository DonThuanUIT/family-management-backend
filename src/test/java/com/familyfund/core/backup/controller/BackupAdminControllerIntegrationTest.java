package com.familyfund.core.backup.controller;

import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-74: the admin endpoints through the real security filter chain.
 *
 * <p>A backup contains every clan's financial history, so the only acceptable answer for a clan head or a member is 403 —
 * and 401 without a token. The rehearsal and download paths are covered by the service-level integration tests; here the
 * point is the door.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class BackupAdminControllerIntegrationTest {

    private static final String CLAN = "CLAN_74_HTTP";
    private static final String PATH = "/api/v1/admin/backups";

    private static Path backupDir;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @DynamicPropertySource
    static void backupProperties(DynamicPropertyRegistry registry) throws IOException {
        backupDir = Files.createTempDirectory("us74-http-backups");
        registry.add("app.backup.directory", () -> backupDir.toString());
        registry.add("app.backup.passphrase", () -> "http-integration-passphrase");
    }

    @BeforeEach
    void setUp() {
        com.familyfund.core.tenant.TenantContext.setClanId(CLAN);
        // the run rows keep an FK to the requesting account, exactly like the audit trail does
        entityManager.createNativeQuery(
                        "INSERT INTO clans (clan_id, clan_name) VALUES (:id, 'Dòng họ US-74 HTTP') ON CONFLICT DO NOTHING")
                .setParameter("id", CLAN).executeUpdate();
        entityManager.createNativeQuery("""
                        INSERT INTO user_accounts (account_id, phone_number, password_hash, account_status)
                        VALUES (:id, '0999074003', '{noop}it', 'Active') ON CONFLICT DO NOTHING
                        """)
                .setParameter("id", "ACC_74_HTTP").executeUpdate();
        entityManager.flush();
    }

    @AfterEach
    void cleanup() throws IOException {
        com.familyfund.core.tenant.TenantContext.clear();
        if (backupDir != null && Files.exists(backupDir)) {
            try (var walk = Files.walk(backupDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // temp directory outside the repository
                    }
                });
            }
        }
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor auth(String... roles) {
        List<GrantedAuthority> authorities = Arrays.stream(roles)
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority(role))
                .toList();
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken("ACC_74_HTTP", "n/a", authorities));
    }

    @Test
    @DisplayName("200: an administrator reads the overview and the history")
    void adminReadsDashboard() throws Exception {
        mockMvc.perform(get(PATH + "/overview")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(auth(SystemRoles.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.encryptionConfigured").value(true))
                .andExpect(jsonPath("$.data.schemaVersionOrNothing").doesNotExist())
                .andExpect(jsonPath("$.data.retentionDays").value(90));

        mockMvc.perform(get(PATH).header(TenantFilter.HEADER_CLAN_ID, CLAN).with(auth(SystemRoles.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    @DisplayName("201: an administrator creates an archive; the download carries the encrypted file")
    void adminCreatesAndDownloads() throws Exception {
        String body = mockMvc.perform(post(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(auth(SystemRoles.ADMIN)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.triggerType").value("MANUAL"))
                .andReturn().getResponse().getContentAsString();
        String backupId = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(body).get("data").get("backupId").asString();

        byte[] file = mockMvc.perform(get(PATH + "/" + backupId + "/download")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(auth(SystemRoles.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Backup-SHA256"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("attachment; filename=\"familyfund-backup-")))
                .andReturn().getResponse().getContentAsByteArray();

        org.assertj.core.api.Assertions.assertThat(
                        new String(file, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))
                .isEqualTo("FFBK");
    }

    @Test
    @DisplayName("403: clan heads, branch heads and members are refused — a backup spans every clan")
    void refusesNonAdmins() throws Exception {
        for (String role : List.of(SystemRoles.CLAN_HEAD, SystemRoles.BRANCH_HEAD, SystemRoles.MEMBER)) {
            mockMvc.perform(get(PATH + "/overview")
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(auth(role)))
                    .andExpect(status().isForbidden());
        }

        mockMvc.perform(post(PATH).header(TenantFilter.HEADER_CLAN_ID, CLAN).with(auth(SystemRoles.CLAN_HEAD)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("401: no token, no access")
    void refusesAnonymous() throws Exception {
        mockMvc.perform(get(PATH + "/overview").header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("404: an unknown archive id")
    void reportsUnknownArchive() throws Exception {
        mockMvc.perform(get(PATH + "/BKP_NOT_EXIST_74")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(auth(SystemRoles.ADMIN)))
                .andExpect(status().isNotFound());
    }
}