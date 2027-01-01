package com.familyfund.admin.internal.service;

import com.familyfund.admin.internal.dto.AdminAccountPageResponse;
import com.familyfund.admin.internal.dto.AdminAccountSummaryResponse;
import com.familyfund.admin.internal.dto.AdminClanPageResponse;
import com.familyfund.admin.internal.dto.AdminClanSummaryResponse;
import com.familyfund.admin.internal.dto.AdminDashboardSummaryResponse;
import com.familyfund.admin.internal.dto.UpdateAccountStatusRequest;
import com.familyfund.admin.internal.dto.UpdateClanStatusRequest;
import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.identity.api.IdentityRoleCommandService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Global system administration service operating across all clans (S4-06).
 * Uses only public module APIs ({@link IdentityRoleCommandService}) and SQL read/write queries
 * via {@link NamedParameterJdbcTemplate} to preserve Spring Modulith module boundaries.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SystemAdminServiceImpl implements SystemAdminService {

    private static final Set<String> VALID_CLAN_STATUSES = Set.of("Active", "Suspended");
    private static final Set<String> VALID_ACCOUNT_STATUSES = Set.of("Active", "Suspended", "Deactivated");

    private final NamedParameterJdbcTemplate jdbc;
    private final IdentityRoleCommandService identityRoleCommandService;
    private final CurrentUserProvider currentUserProvider;

    @Override
    @Transactional(readOnly = true)
    public AdminDashboardSummaryResponse getDashboardSummary() {
        long totalClans = queryLong("SELECT COUNT(*) FROM clans", new MapSqlParameterSource());
        long activeClans = queryLong(
                "SELECT COUNT(*) FROM clans WHERE clan_status = 'Active'", new MapSqlParameterSource());
        long suspendedClans = queryLong(
                "SELECT COUNT(*) FROM clans WHERE clan_status = 'Suspended'", new MapSqlParameterSource());
        long totalAccounts = queryLong("SELECT COUNT(*) FROM user_accounts", new MapSqlParameterSource());
        long activeAccounts = queryLong(
                "SELECT COUNT(*) FROM user_accounts WHERE account_status = 'Active'", new MapSqlParameterSource());
        long totalGlobalAdmins = queryLong(
                "SELECT COUNT(DISTINCT ar.account_id) " +
                        "FROM account_roles ar " +
                        "JOIN user_accounts ua ON ua.account_id = ar.account_id " +
                        "WHERE ar.role_id = :role AND ua.account_status = 'Active'",
                new MapSqlParameterSource("role", SystemRoles.ADMIN));
        long totalMembers = queryLong("SELECT COUNT(*) FROM members", new MapSqlParameterSource());
        long totalEvents = queryLong("SELECT COUNT(*) FROM events", new MapSqlParameterSource());
        long totalAuditLogs = queryLong("SELECT COUNT(*) FROM audit_logs", new MapSqlParameterSource());

        BigDecimal totalFund = jdbc.queryForObject(
                "SELECT COALESCE(SUM(latest.running_balance), 0) " +
                        "FROM (" +
                        "  SELECT DISTINCT ON (clan_id) running_balance " +
                        "  FROM immutable_ledgers " +
                        "  ORDER BY clan_id, created_at DESC, transaction_id DESC" +
                        ") latest",
                new MapSqlParameterSource(),
                BigDecimal.class);
        if (totalFund == null) {
            totalFund = BigDecimal.ZERO;
        }

        List<AdminClanSummaryResponse> recentClans = jdbc.query(
                buildClanSelectSql("") + " ORDER BY c.created_at DESC NULLS LAST, c.clan_id ASC LIMIT 5",
                new MapSqlParameterSource(),
                this::mapClanSummary);

        return new AdminDashboardSummaryResponse(
                totalClans,
                activeClans,
                suspendedClans,
                totalAccounts,
                activeAccounts,
                totalGlobalAdmins,
                totalMembers,
                totalEvents,
                totalAuditLogs,
                totalFund,
                recentClans
        );
    }

    @Override
    @Transactional(readOnly = true)
    public AdminClanPageResponse listClans(String keyword, String status, int page, int size) {
        int boundedPage = Math.max(page, 0);
        int boundedSize = Math.min(Math.max(size, 1), 100);

        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        MapSqlParameterSource params = new MapSqlParameterSource();

        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (")
                    .append("LOWER(c.clan_id) LIKE :kw ")
                    .append("OR LOWER(c.clan_name) LIKE :kw ")
                    .append("OR LOWER(COALESCE(c.ancestor_name, '')) LIKE :kw ")
                    .append("OR LOWER(COALESCE(c.origin_location, '')) LIKE :kw")
                    .append(") ");
            params.addValue("kw", "%" + keyword.trim().toLowerCase() + "%");
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND c.clan_status = :status ");
            params.addValue("status", status.trim());
        }

        long total = queryLong("SELECT COUNT(*) FROM clans c " + where, params);
        int totalPages = total == 0 ? 0 : (int) Math.ceil((double) total / boundedSize);

        params.addValue("limit", boundedSize);
        params.addValue("offset", (long) boundedPage * boundedSize);

        List<AdminClanSummaryResponse> items = jdbc.query(
                buildClanSelectSql(where.toString())
                        + " ORDER BY c.created_at DESC NULLS LAST, c.clan_id ASC LIMIT :limit OFFSET :offset",
                params,
                this::mapClanSummary);

        return new AdminClanPageResponse(items, boundedPage, boundedSize, total, totalPages);
    }

    @Override
    @Transactional
    @Audited(
            action = AuditAction.STATUS_CHANGE,
            entityType = AuditEntityType.CLAN,
            entityId = "#clanId",
            description = "Cập nhật trạng thái hoạt động dòng họ"
    )
    public AdminClanSummaryResponse updateClanStatus(String clanId, UpdateClanStatusRequest request) {
        String cleanClanId = requireNonBlank(clanId, "Mã dòng họ không được để trống");
        String targetStatus = request != null && request.status() != null ? request.status().trim() : "";
        if (!VALID_CLAN_STATUSES.contains(targetStatus)) {
            throw new BadRequestException("Trạng thái dòng họ chỉ chấp nhận Active hoặc Suspended");
        }

        int updated = jdbc.update(
                "UPDATE clans SET clan_status = :status WHERE clan_id = :clanId",
                new MapSqlParameterSource("status", targetStatus).addValue("clanId", cleanClanId));
        if (updated == 0) {
            throw new ResourceNotFoundException("Dòng họ", "clanId", cleanClanId);
        }
        if ("Suspended".equals(targetStatus)) {
            jdbc.update(
                    "UPDATE user_accounts ua " +
                            "SET session_version = session_version + 1 " +
                            "FROM members m " +
                            "JOIN family_branches fb ON fb.branch_id = m.branch_id " +
                            "WHERE ua.member_id = m.member_id " +
                            "AND fb.clan_id = :clanId " +
                            "AND NOT EXISTS (" +
                            "  SELECT 1 FROM account_roles ar " +
                            "  WHERE ar.account_id = ua.account_id AND ar.role_id = :adminRole" +
                            ")",
                    new MapSqlParameterSource("clanId", cleanClanId).addValue("adminRole", SystemRoles.ADMIN));
        }
        log.info("S4-06: Updated clan [{}] status to [{}]", cleanClanId, targetStatus);
        return getClanSummaryById(cleanClanId);
    }

    @Override
    @Transactional(readOnly = true)
    public AdminAccountPageResponse listAccounts(
            String keyword, String clanId, String role, String status, int page, int size) {
        int boundedPage = Math.max(page, 0);
        int boundedSize = Math.min(Math.max(size, 1), 100);

        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        MapSqlParameterSource params = new MapSqlParameterSource();

        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (")
                    .append("LOWER(ua.account_id) LIKE :kw ")
                    .append("OR LOWER(ua.phone_number) LIKE :kw ")
                    .append("OR LOWER(COALESCE(ua.email, '')) LIKE :kw ")
                    .append("OR LOWER(COALESCE(m.full_name, '')) LIKE :kw")
                    .append(") ");
            params.addValue("kw", "%" + keyword.trim().toLowerCase() + "%");
        }
        if (clanId != null && !clanId.isBlank()) {
            where.append(" AND fb.clan_id = :clanId ");
            params.addValue("clanId", clanId.trim());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND ua.account_status = :status ");
            params.addValue("status", status.trim());
        }
        if (role != null && !role.isBlank()) {
            where.append(" AND EXISTS (SELECT 1 FROM account_roles arf WHERE arf.account_id = ua.account_id AND arf.role_id = :role) ");
            params.addValue("role", role.trim());
        }

        String baseFrom = " FROM user_accounts ua "
                + " LEFT JOIN members m ON m.member_id = ua.member_id "
                + " LEFT JOIN family_branches fb ON fb.branch_id = m.branch_id "
                + " LEFT JOIN clans c ON c.clan_id = fb.clan_id ";

        long total = queryLong("SELECT COUNT(*) " + baseFrom + where, params);
        int totalPages = total == 0 ? 0 : (int) Math.ceil((double) total / boundedSize);

        params.addValue("limit", boundedSize);
        params.addValue("offset", (long) boundedPage * boundedSize);

        String sql = buildAccountSelectSql(where.toString())
                + " ORDER BY ua.created_at DESC NULLS LAST, ua.account_id ASC LIMIT :limit OFFSET :offset";
        List<AdminAccountSummaryResponse> items = jdbc.query(sql, params, this::mapAccountSummary);

        return new AdminAccountPageResponse(items, boundedPage, boundedSize, total, totalPages);
    }

    @Override
    @Transactional
    @Audited(
            action = AuditAction.STATUS_CHANGE,
            entityType = AuditEntityType.SECURITY,
            entityId = "#accountId",
            description = "Thay đổi trạng thái tài khoản hệ thống"
    )
    public AdminAccountSummaryResponse updateAccountStatus(String accountId, UpdateAccountStatusRequest request) {
        String cleanAccountId = requireNonBlank(accountId, "Mã tài khoản không được để trống");
        String targetStatus = request != null && request.status() != null ? request.status().trim() : "";
        if (!VALID_ACCOUNT_STATUSES.contains(targetStatus)) {
            throw new BadRequestException("Trạng thái tài khoản chỉ chấp nhận Active, Suspended hoặc Deactivated");
        }

        AdminAccountSummaryResponse existing = getAccountSummaryById(cleanAccountId);
        String callerAccountId = currentUserProvider.currentAccountId().orElse(null);

        if (!"Active".equals(targetStatus)) {
            if (cleanAccountId.equals(callerAccountId)) {
                throw new BadRequestException("Không thể tự khóa tài khoản quản trị đang đăng nhập");
            }
            if (existing.roles().contains(SystemRoles.ADMIN)
                    && "Active".equals(existing.accountStatus())
                    && countActiveAdminsExcluding(cleanAccountId) == 0) {
                throw new BadRequestException("Không thể khóa tài khoản ROLE_ADMIN hoạt động cuối cùng của hệ thống");
            }
            jdbc.update(
                    "UPDATE user_accounts SET account_status = :status, session_version = session_version + 1 WHERE account_id = :accountId",
                    new MapSqlParameterSource("status", targetStatus).addValue("accountId", cleanAccountId));
        } else {
            jdbc.update(
                    "UPDATE user_accounts SET account_status = 'Active', failed_login_attempts = 0, locked_until = NULL WHERE account_id = :accountId",
                    new MapSqlParameterSource("accountId", cleanAccountId));
        }

        log.info("S4-06: Updated account [{}] status to [{}]", cleanAccountId, targetStatus);
        return getAccountSummaryById(cleanAccountId);
    }

    @Override
    @Transactional
    @Audited(
            action = AuditAction.ASSIGN,
            entityType = AuditEntityType.ROLE,
            entityId = "#accountId",
            description = "Cấp quyền Quản trị viên hệ thống (ROLE_ADMIN)"
    )
    public AdminAccountSummaryResponse grantAdminRole(String accountId) {
        String cleanAccountId = requireNonBlank(accountId, "Mã tài khoản không được để trống");
        AdminAccountSummaryResponse existing = getAccountSummaryById(cleanAccountId);
        if (!"Active".equals(existing.accountStatus())) {
            throw new BadRequestException("Chỉ có thể cấp quyền ROLE_ADMIN cho tài khoản đang hoạt động (Active)");
        }
        identityRoleCommandService.assignRoleToAccount(cleanAccountId, SystemRoles.ADMIN);
        log.info("S4-06: Granted ROLE_ADMIN to account [{}]", cleanAccountId);
        return getAccountSummaryById(cleanAccountId);
    }

    @Override
    @Transactional
    @Audited(
            action = AuditAction.REVOKE,
            entityType = AuditEntityType.ROLE,
            entityId = "#accountId",
            description = "Thu hồi quyền Quản trị viên hệ thống (ROLE_ADMIN)"
    )
    public AdminAccountSummaryResponse revokeAdminRole(String accountId) {
        String cleanAccountId = requireNonBlank(accountId, "Mã tài khoản không được để trống");
        AdminAccountSummaryResponse existing = getAccountSummaryById(cleanAccountId);
        String callerAccountId = currentUserProvider.currentAccountId().orElse(null);

        if (cleanAccountId.equals(callerAccountId)) {
            throw new BadRequestException("Không thể tự thu hồi quyền ROLE_ADMIN của chính mình");
        }
        if (existing.roles().contains(SystemRoles.ADMIN)
                && "Active".equals(existing.accountStatus())
                && countActiveAdminsExcluding(cleanAccountId) == 0) {
            throw new BadRequestException("Không thể thu hồi ROLE_ADMIN của quản trị viên hoạt động cuối cùng");
        }

        identityRoleCommandService.revokeRoleFromAccount(cleanAccountId, SystemRoles.ADMIN);
        log.info("S4-06: Revoked ROLE_ADMIN from account [{}]", cleanAccountId);
        return getAccountSummaryById(cleanAccountId);
    }

    private AdminClanSummaryResponse getClanSummaryById(String clanId) {
        List<AdminClanSummaryResponse> rows = jdbc.query(
                buildClanSelectSql(" WHERE c.clan_id = :clanId "),
                new MapSqlParameterSource("clanId", clanId),
                this::mapClanSummary);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Dòng họ", "clanId", clanId);
        }
        return rows.get(0);
    }

    private AdminAccountSummaryResponse getAccountSummaryById(String accountId) {
        List<AdminAccountSummaryResponse> rows = jdbc.query(
                buildAccountSelectSql(" WHERE ua.account_id = :accountId "),
                new MapSqlParameterSource("accountId", accountId),
                this::mapAccountSummary);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Tài khoản", "accountId", accountId);
        }
        return rows.get(0);
    }

    private long countActiveAdminsExcluding(String excludedAccountId) {
        return queryLong(
                "SELECT COUNT(DISTINCT ar.account_id) " +
                        "FROM account_roles ar " +
                        "JOIN user_accounts ua ON ua.account_id = ar.account_id " +
                        "WHERE ar.role_id = :role AND ua.account_status = 'Active' AND ua.account_id <> :excluded",
                new MapSqlParameterSource("role", SystemRoles.ADMIN).addValue("excluded", excludedAccountId));
    }

    private long queryLong(String sql, MapSqlParameterSource params) {
        Long value = jdbc.queryForObject(sql, params, Long.class);
        return value != null ? value : 0L;
    }

    private String buildClanSelectSql(String whereClause) {
        return "SELECT "
                + " c.clan_id, c.clan_name, c.ancestor_name, c.origin_location, c.established_year, "
                + " COALESCE(c.clan_status, 'Active') AS clan_status, c.created_at, "
                + " (SELECT COUNT(*) FROM family_branches fb WHERE fb.clan_id = c.clan_id) AS branch_count, "
                + " (SELECT COUNT(*) FROM members m JOIN family_branches fb ON fb.branch_id = m.branch_id WHERE fb.clan_id = c.clan_id) AS member_count, "
                + " (SELECT COUNT(*) FROM user_accounts ua JOIN members m ON m.member_id = ua.member_id JOIN family_branches fb ON fb.branch_id = m.branch_id WHERE fb.clan_id = c.clan_id) AS account_count, "
                + " (SELECT COUNT(*) FROM events e WHERE e.clan_id = c.clan_id) AS event_count, "
                + " COALESCE((SELECT il.running_balance FROM immutable_ledgers il WHERE il.clan_id = c.clan_id ORDER BY il.created_at DESC, il.transaction_id DESC LIMIT 1), 0) AS current_fund_balance "
                + " FROM clans c "
                + whereClause;
    }

    private String buildAccountSelectSql(String whereClause) {
        return "SELECT "
                + " ua.account_id, ua.member_id, ua.phone_number, ua.email, ua.account_status, ua.created_at, "
                + " m.full_name, fb.clan_id, c.clan_name, "
                + " (SELECT STRING_AGG(ar.role_id, ',' ORDER BY ar.role_id) FROM account_roles ar WHERE ar.account_id = ua.account_id) AS roles_csv "
                + " FROM user_accounts ua "
                + " LEFT JOIN members m ON m.member_id = ua.member_id "
                + " LEFT JOIN family_branches fb ON fb.branch_id = m.branch_id "
                + " LEFT JOIN clans c ON c.clan_id = fb.clan_id "
                + whereClause;
    }

    private AdminClanSummaryResponse mapClanSummary(ResultSet rs, int rowNum) throws SQLException {
        Integer establishedYear = rs.getObject("established_year") != null
                ? rs.getInt("established_year") : null;
        BigDecimal balance = rs.getBigDecimal("current_fund_balance");
        Timestamp createdTs = rs.getTimestamp("created_at");
        Instant createdAt = createdTs != null ? createdTs.toInstant() : null;
        return new AdminClanSummaryResponse(
                rs.getString("clan_id"),
                rs.getString("clan_name"),
                rs.getString("ancestor_name"),
                rs.getString("origin_location"),
                establishedYear,
                rs.getString("clan_status"),
                rs.getLong("member_count"),
                rs.getLong("branch_count"),
                rs.getLong("account_count"),
                rs.getLong("event_count"),
                balance != null ? balance : BigDecimal.ZERO,
                createdAt
        );
    }

    private AdminAccountSummaryResponse mapAccountSummary(ResultSet rs, int rowNum) throws SQLException {
        String rolesCsv = rs.getString("roles_csv");
        List<String> roles = (rolesCsv == null || rolesCsv.isBlank())
                ? Collections.emptyList()
                : Arrays.stream(rolesCsv.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        String clanId = rs.getString("clan_id");
        String fullName = rs.getString("full_name");
        if (fullName == null || fullName.isBlank()) {
            fullName = roles.contains(SystemRoles.ADMIN)
                    ? "Quản trị viên Hệ thống"
                    : rs.getString("phone_number");
        }
        Timestamp createdTs = rs.getTimestamp("created_at");
        Instant createdAt = createdTs != null ? createdTs.toInstant() : null;
        boolean globalAdmin = roles.contains(SystemRoles.ADMIN) && (clanId == null || clanId.isBlank());
        return new AdminAccountSummaryResponse(
                rs.getString("account_id"),
                rs.getString("member_id"),
                fullName,
                rs.getString("phone_number"),
                rs.getString("email"),
                clanId,
                rs.getString("clan_name"),
                rs.getString("account_status"),
                roles,
                globalAdmin,
                createdAt
        );
    }

    private String requireNonBlank(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(message);
        }
        return value.trim();
    }
}
