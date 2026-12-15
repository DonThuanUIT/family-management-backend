package com.familyfund.identity.internal.service;

import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

@Service
@RequiredArgsConstructor
public class PasswordRecoveryService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration VALIDITY = Duration.ofMinutes(15);

    private final JdbcClient jdbc;
    private final UserAccountRepository accounts;
    private final CurrentUserProvider currentUser;
    private final GenealogyQueryService genealogy;
    private final PasswordEncoder passwordEncoder;

    public record IssuedCode(String code, Instant expiresAt) {
        @Override public String toString() { return "IssuedCode[expiresAt=" + expiresAt + "]"; }
    }
    private record RecoveryAccount(String accountId, long sessionVersion) {}

    @Transactional
    @Audited(action = AuditAction.CREATE, entityType = AuditEntityType.SECURITY, entityId = "#identifier", description = "Cấp mã khôi phục mật khẩu tài khoản")
    public IssuedCode issue(String identifier) {
        boolean isAdmin = currentUser.hasAuthority(SystemRoles.ADMIN);
        if (!isAdmin && !currentUser.hasAuthority(SystemRoles.CLAN_HEAD)) {
            throw new AccessDeniedException("Bạn không có quyền cấp mã khôi phục");
        }
        String issuedBy = currentUser.currentAccountId()
                .orElseThrow(() -> new AccessDeniedException("Bạn không có quyền cấp mã khôi phục"));
        String value = identifier.strip();
        UserAccount target = accounts.findByPhoneNumber(value).or(() -> accounts.findByEmail(value))
                .filter(account -> account.getAccountStatus() == AccountStatus.Active)
                .filter(account -> account.getMemberId() != null)
                .filter(account -> genealogy.findMemberSummary(account.getMemberId())
                        .map(MemberSummaryDto::clanId).filter(TenantContext.getClanId()::equals).isPresent())
                .filter(account -> isAdmin || account.getRoles().stream().noneMatch(role ->
                        SystemRoles.ADMIN.equals(role.getRoleId()) || SystemRoles.CLAN_HEAD.equals(role.getRoleId())))
                .orElseThrow(() -> new BadRequestException("Không thể cấp mã khôi phục cho tài khoản này"));

        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expiresAt = Instant.now().plus(VALIDITY);
        jdbc.sql("""
                INSERT INTO account_password_recovery (account_id, code_digest, expires_at, session_version, issued_by)
                VALUES (:id, :digest, :expiry, :version, :issuer)
                ON CONFLICT (account_id) DO UPDATE SET
                  code_digest = EXCLUDED.code_digest, expires_at = EXCLUDED.expires_at,
                  session_version = EXCLUDED.session_version, issued_by = EXCLUDED.issued_by
                """)
                .param("id", target.getAccountId()).param("digest", digest(code))
                .param("expiry", Timestamp.from(expiresAt)).param("version", target.getSessionVersion())
                .param("issuer", issuedBy).update();
        return new IssuedCode(code, expiresAt);
    }

    @Transactional
    public void reset(String code, String password) {
        String newPassword = password.strip();
        if (newPassword.length() < 8 || newPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BadRequestException("Mật khẩu mới phải có ít nhất 8 ký tự và tối đa 72 byte");
        }
        RecoveryAccount recovery = jdbc.sql("""
                DELETE FROM account_password_recovery
                WHERE code_digest = :digest AND expires_at > CURRENT_TIMESTAMP
                RETURNING account_id, session_version
                """)
                .param("digest", digest(code))
                .query((row, index) -> new RecoveryAccount(row.getString(1), row.getLong(2)))
                .optional().orElseThrow(this::invalidCode);
        int updated = jdbc.sql("""
                UPDATE user_accounts SET password_hash = :hash, session_version = session_version + 1
                WHERE account_id = :id AND account_status = 'Active' AND session_version = :version
                """)
                .param("id", recovery.accountId()).param("hash", passwordEncoder.encode(newPassword))
                .param("version", recovery.sessionVersion()).update();
        if (updated != 1) throw invalidCode();
    }

    private BadRequestException invalidCode() {
        return new BadRequestException("Mã khôi phục không hợp lệ hoặc đã hết hạn");
    }

    private String digest(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
