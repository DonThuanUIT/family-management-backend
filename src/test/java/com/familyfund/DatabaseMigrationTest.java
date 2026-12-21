package com.familyfund;

import org.junit.jupiter.api.Tag;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertNull;

@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Tag("migration")
class DatabaseMigrationTest {

    @Autowired
    private DataSource dataSource;

    @Test
    @Order(1)
    @DisplayName("Verify Flyway migration executes successfully")
    void runFlywayMigration() {
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .load();

        MigrateResult result = flyway.migrate();
        flyway.validate();
        assertEquals(47, flyway.info().applied().length, "All V1-V47 migrations must be applied");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement();
             var extensions = statement.executeQuery("SELECT count(*) FROM pg_extension WHERE extname IN ('uuid-ossp','pgcrypto','unaccent')")) {
            assertTrue(extensions.next());
            assertEquals(3, extensions.getInt(1), "Required PostgreSQL extensions must exist");
        } catch (java.sql.SQLException ex) {
            fail("Could not verify required extensions");
        }
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement();
             var probe = statement.executeQuery("SELECT to_regclass('public.ci01_probe')")) {
            assertTrue(probe.next());
            assertNull(probe.getString(1), "A previous smoke run's committed probe must not exist in this fresh run");
        } catch (java.sql.SQLException ex) {
            fail("Could not verify fresh database isolation");
        }
        org.slf4j.LoggerFactory.getLogger(DatabaseMigrationTest.class).info(
                "FLYWAY MIGRATION RESULT: initial={}, target={}, executed={}, success={}",
                result.initialSchemaVersion, result.targetSchemaVersion, result.migrationsExecuted, result.success
        );
        assertTrue(result.success, "Flyway migration should succeed");
    }

    @Test
    @Order(2)
    @DisplayName("Verify database schema integrity and seeded master data")
    void verifyDatabaseSchemaAndMasterData() throws Exception {
        try (var conn = dataSource.getConnection();
             var stmt = conn.createStatement()) {

            System.out.println("=== VERIFYING TABLES IN PUBLIC SCHEMA ===");
            var historyRs = stmt.executeQuery(
                    "SELECT installed_rank, version, description, script, success FROM flyway_schema_history ORDER BY installed_rank"
            );
            System.out.println("=== FLYWAY SCHEMA HISTORY ===");
            while (historyRs.next()) {
                System.out.printf("Rank %d: Version %s, Desc: %s, Script: %s, Success: %b%n",
                        historyRs.getInt("installed_rank"),
                        historyRs.getString("version"),
                        historyRs.getString("description"),
                        historyRs.getString("script"),
                        historyRs.getBoolean("success"));
            }

            var rs = stmt.executeQuery(
                    "SELECT table_name FROM information_schema.tables " +
                    "WHERE table_schema = 'public' AND table_name != 'flyway_schema_history' " +
                    "ORDER BY table_name"
            );
            Set<String> tables = new HashSet<>();
            while (rs.next()) {
                String tableName = rs.getString("table_name");
                tables.add(tableName);
                System.out.println((tables.size()) + ". " + tableName);
            }

            // Assert domain table count and core tables existence
            assertTrue(tables.size() >= 24, "Public schema should contain at least 24 domain tables");
            assertTrue(tables.containsAll(Set.of(
                    "clans",
                    "family_branches",
                    "members",
                    "invitation_codes",
                    "system_roles",
                    "user_accounts",
                    "branch_join_requests",
                    "member_privacy_settings"
            )), "Core domain tables must be present after migrations");

            // Verify clan_id column exists on branch_join_requests (Migration V6)
            var colRs = stmt.executeQuery(
                    "SELECT column_name FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'branch_join_requests' AND column_name = 'clan_id'"
            );
            assertTrue(colRs.next(), "branch_join_requests must have clan_id column from V6 migration");

            // Verify address column exists on user_accounts (Migration V17)
            var addressColRs = stmt.executeQuery(
                    "SELECT column_name FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'user_accounts' AND column_name = 'address'"
            );
            assertTrue(addressColRs.next(), "user_accounts must have address column from V17 migration");

            // Verify death_date column exists on members (Migration V18)
            var deathDateColRs = stmt.executeQuery(
                    "SELECT column_name FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'members' AND column_name = 'death_date'"
            );
            assertTrue(deathDateColRs.next(), "members must have death_date column from V18 migration");

            // V40 extends existing member rows with optional contacts; no new table or backfill.
            var contactColumns = stmt.executeQuery(
                    "SELECT column_name, is_nullable, character_maximum_length FROM information_schema.columns " +
                    "WHERE table_schema='public' AND table_name='members' AND column_name IN ('phone_number','email')");
            Set<String> contactNames = new HashSet<>();
            while (contactColumns.next()) {
                String column = contactColumns.getString("column_name");
                contactNames.add(column);
                assertEquals("YES", contactColumns.getString("is_nullable"), "Existing member rows must remain valid");
                assertEquals(column.equals("email") ? 100 : 20, contactColumns.getInt("character_maximum_length"));
            }
            assertEquals(Set.of("phone_number", "email"), contactNames);

            var workflowColumns=stmt.executeQuery("SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name='event_tasks'");
            Set<String> workflowNames=new HashSet<>();
            while(workflowColumns.next())workflowNames.add(workflowColumns.getString(1));
            assertTrue(workflowNames.containsAll(Set.of("assignment_response","accepted_at","responded_at","response_member_id","rejection_reason","progress_percent","progress_note","progress_updated_at","completed_at")));
            var percentages=stmt.executeQuery("SELECT count(*) FROM event_tasks WHERE progress_percent<0 OR progress_percent>100 OR (status='Completed' AND progress_percent<>100)");
            assertTrue(percentages.next());assertEquals(0,percentages.getInt(1));

            // Verify US-08 progress warning table exists (created by V1)
            assertTrue(tables.contains("task_progress_alerts"),
                    "task_progress_alerts table (US-08 progress warnings) must be present");

            // Verify V43 security & audit schema additions
            assertTrue(tables.contains("registration_otp_challenges"),
                    "registration_otp_challenges table (V43) must be present");
            var lockoutCols = stmt.executeQuery(
                    "SELECT column_name FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'user_accounts' " +
                    "AND column_name IN ('failed_login_attempts', 'locked_until')"
            );
            Set<String> lockoutNames = new HashSet<>();
            while (lockoutCols.next()) {
                lockoutNames.add(lockoutCols.getString("column_name"));
            }
            assertEquals(Set.of("failed_login_attempts", "locked_until"), lockoutNames,
                    "user_accounts must have V43 lockout columns");
            var auditEntityIdCol = stmt.executeQuery(
                    "SELECT character_maximum_length FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'audit_logs' AND column_name = 'entity_id'"
            );
            assertTrue(auditEntityIdCol.next(), "audit_logs.entity_id column must exist");
            assertEquals(64, auditEntityIdCol.getInt("character_maximum_length"),
                    "audit_logs.entity_id must be widened to VARCHAR(64) by V43");

            System.out.println("\n=== VERIFYING SEEDED ROLES IN system_roles ===");
            var rolesRs = stmt.executeQuery("SELECT role_id, role_name, description FROM system_roles ORDER BY role_id");
            Set<String> roles = new HashSet<>();
            while (rolesRs.next()) {
                String roleId = rolesRs.getString("role_id");
                roles.add(roleId);
                System.out.printf("[%s] %s: %s%n",
                        roleId,
                        rolesRs.getString("role_name"),
                        rolesRs.getString("description"));
            }

            // Assert system roles
            assertEquals(4, roles.size(), "system_roles must contain exactly 4 seeded roles");
            assertEquals(Set.of("ROLE_ADMIN", "ROLE_BRANCH_HEAD", "ROLE_CLAN_HEAD", "ROLE_MEMBER"), roles,
                    "Expected standard roles must be present in system_roles");

            try (var status = stmt.executeQuery("""
                    SELECT is_nullable, column_default FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'clans' AND column_name = 'clan_status'
                    """)) {
                assertTrue(status.next(), "V47 must add clans.clan_status");
                assertEquals("NO", status.getString("is_nullable"));
                assertTrue(status.getString("column_default").startsWith("'Active'"));
            }
            try (var admins = stmt.executeQuery("""
                    SELECT EXISTS (SELECT 1 FROM user_accounts a
                        JOIN account_roles r ON r.account_id = a.account_id
                        WHERE a.member_id IS NULL AND r.role_id = 'ROLE_ADMIN')
                    """)) {
                assertTrue(admins.next() && admins.getBoolean(1), "V47 must seed an independent admin");
            }
        }
    }
}
