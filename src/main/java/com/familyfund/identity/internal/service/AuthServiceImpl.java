package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.security.JwtTokenProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.ClanBankingInfoDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.identity.internal.dto.request.LoginRequest;
import com.familyfund.identity.internal.dto.request.RefreshTokenRequest;
import com.familyfund.identity.internal.dto.response.AuthTokenResponse;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.SystemRole;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthServiceImpl implements AuthService {

    public static final int MAX_FAILED_LOGIN_ATTEMPTS = 5;
    public static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);

    private final UserAccountRepository userAccountRepository;
    private final GenealogyQueryService genealogyQueryService;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    @Override
    @Transactional(noRollbackFor = BadRequestException.class)
    public AuthTokenResponse login(LoginRequest request) {
        String identifier = request.loginIdentifier().trim();
        Optional<UserAccount> userAccountOpt = userAccountRepository.findByPhoneNumber(identifier);
        if (userAccountOpt.isEmpty()) {
            userAccountOpt = userAccountRepository.findByEmail(identifier);
        }

        UserAccount userAccount = userAccountOpt.orElseThrow(() ->
                new BadRequestException("Số điện thoại/Email hoặc mật khẩu không chính xác"));

        Instant now = Instant.now();
        if (userAccount.getAccountStatus() == AccountStatus.Suspended && userAccount.getLockedUntil() != null) {
            if (userAccount.getLockedUntil().isAfter(now)) {
                long remainingMinutes = Math.max(1L, Duration.between(now, userAccount.getLockedUntil()).toMinutes() + 1);
                throw new BadRequestException(
                        "Tài khoản đã bị tạm khóa do nhập sai mật khẩu quá " + MAX_FAILED_LOGIN_ATTEMPTS
                                + " lần. Vui lòng thử lại sau " + remainingMinutes + " phút.");
            }
            userAccount.setAccountStatus(AccountStatus.Active);
            userAccount.setFailedLoginAttempts(0);
            userAccount.setLockedUntil(null);
            userAccountRepository.save(userAccount);
        }

        if (!passwordEncoder.matches(request.password().trim(), userAccount.getPasswordHash())) {
            int nextAttempts = userAccount.getFailedLoginAttempts() + 1;
            userAccount.setFailedLoginAttempts(nextAttempts);
            if (nextAttempts >= MAX_FAILED_LOGIN_ATTEMPTS) {
                userAccount.setAccountStatus(AccountStatus.Suspended);
                userAccount.setLockedUntil(now.plus(LOCKOUT_DURATION));
                userAccount.setSessionVersion(userAccount.getSessionVersion() + 1);
                userAccountRepository.save(userAccount);
                log.warn("Account [{}] suspended after {} failed login attempts",
                        userAccount.getAccountId(), nextAttempts);
                throw new BadRequestException(
                        "Tài khoản đã bị tạm khóa 15 phút do nhập sai mật khẩu "
                                + MAX_FAILED_LOGIN_ATTEMPTS + " lần liên tiếp.");
            }
            userAccountRepository.save(userAccount);
            int remaining = MAX_FAILED_LOGIN_ATTEMPTS - nextAttempts;
            throw new BadRequestException(
                    "Số điện thoại/Email hoặc mật khẩu không chính xác (còn " + remaining + " lần thử).");
        }

        if (userAccount.getAccountStatus() != AccountStatus.Active) {
            throw new BadRequestException("Tài khoản đang ở trạng thái: " + userAccount.getAccountStatus() +
                    ". Vui lòng liên hệ quản trị viên để được kích hoạt.");
        }

        if (userAccount.getFailedLoginAttempts() > 0 || userAccount.getLockedUntil() != null) {
            userAccount.setFailedLoginAttempts(0);
            userAccount.setLockedUntil(null);
            userAccountRepository.save(userAccount);
        }

        return buildAuthTokenResponse(userAccount, null);
    }

    @Override
    @Transactional
    public void logout(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return;
        }
        userAccountRepository.findById(accountId.trim()).ifPresent(account -> {
            account.setSessionVersion(account.getSessionVersion() + 1);
            userAccountRepository.save(account);
            log.info("Logged out account [{}], incremented sessionVersion to {}",
                    account.getAccountId(), account.getSessionVersion());
        });
    }

    @Override
    public AuthTokenResponse refreshToken(RefreshTokenRequest request) {
        String token = request.refreshToken().trim();
        if (!jwtTokenProvider.validateToken(token) || !jwtTokenProvider.isRefreshToken(token)) {
            throw new BadRequestException("Refresh token không hợp lệ hoặc đã hết hạn");
        }

        String accountId = jwtTokenProvider.getAccountId(token);
        UserAccount userAccount = userAccountRepository.findById(accountId)
                .orElseThrow(() -> new BadRequestException("Tài khoản không tồn tại"));

        if (userAccount.getSessionVersion() != jwtTokenProvider.getSessionVersion(token)) {
            throw new BadRequestException("Phiên đăng nhập đã hết hiệu lực. Vui lòng đăng nhập lại.");
        }

        if (userAccount.getAccountStatus() != AccountStatus.Active) {
            throw new BadRequestException("Tài khoản không hoạt động");
        }

        return buildAuthTokenResponse(userAccount, token);
    }

    private AuthTokenResponse buildAuthTokenResponse(UserAccount userAccount, String existingRefreshToken) {
        MemberSummaryDto member = null;
        if (userAccount.getMemberId() != null) {
            member = genealogyQueryService.findMemberSummary(userAccount.getMemberId()).orElse(null);
        }

        Set<String> roles = userAccount.getRoles().stream()
                .map(SystemRole::getRoleId)
                .collect(Collectors.toSet());

        String clanId = member != null ? member.clanId() : null;
        boolean isSystemAdmin = roles.contains(SystemRoles.ADMIN);
        if (!isSystemAdmin && clanId != null && !clanId.isBlank()
                && genealogyQueryService.isClanSuspended(clanId)) {
            throw new BadRequestException(
                    "Dòng họ hiện đang bị tạm ngưng hoạt động. Vui lòng liên hệ quản trị viên hệ thống.");
        }
        String clanName = (clanId != null && !clanId.isBlank())
                ? Optional.ofNullable(genealogyQueryService.getClanBankingInfo(clanId))
                        .flatMap(opt -> opt)
                        .map(ClanBankingInfoDto::clanName)
                        .orElse(null)
                : null;
        String memberId = member != null ? member.memberId() : userAccount.getMemberId();
        String fullName = member != null
                ? member.fullName()
                : (roles.contains(com.familyfund.core.security.SystemRoles.ADMIN)
                        ? "Quản trị viên Hệ thống"
                        : userAccount.getPhoneNumber());

        long version = userAccount.getSessionVersion();
        String accessToken = version == 0
                ? jwtTokenProvider.generateAccessToken(userAccount.getAccountId(), clanId, memberId, fullName, roles)
                : jwtTokenProvider.generateAccessToken(userAccount.getAccountId(), clanId, memberId, fullName, roles, version);

        String refreshToken = existingRefreshToken != null
                ? existingRefreshToken
                : (version == 0 ? jwtTokenProvider.generateRefreshToken(userAccount.getAccountId())
                        : jwtTokenProvider.generateRefreshToken(userAccount.getAccountId(), version));

        log.info("Issued JWT tokens for account [{}], clan [{}], roles {}",
                userAccount.getAccountId(), clanId, roles);

        return new AuthTokenResponse(
                accessToken,
                refreshToken,
                "Bearer",
                jwtTokenProvider.getAccessTokenExpirationSeconds(),
                userAccount.getAccountId(),
                userAccount.getPhoneNumber(),
                userAccount.getEmail(),
                fullName,
                clanId,
                memberId,
                roles,
                clanName
        );
    }
}
