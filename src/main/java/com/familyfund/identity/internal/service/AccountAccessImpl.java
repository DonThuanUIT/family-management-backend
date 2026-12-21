package com.familyfund.identity.internal.service;

import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.SystemRole;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AccountAccessImpl implements AccountAccess {
    private final CurrentUserProvider currentUser;
    private final UserAccountRepository accounts;
    private final GenealogyQueryService genealogy;
    private final IdentityRoleCommandService identityRoleCommandService;

    @Override
    @Transactional(readOnly = true)
    public Snapshot current() {
        String id = currentUser.currentAccountId().orElseThrow(AccountAccessImpl::denied);
        var account = accounts.findById(id).orElseThrow(AccountAccessImpl::denied);
        if (account.getAccountStatus() != AccountStatus.Active || account.getMemberId() == null) throw denied();
        var member = genealogy.findMemberSummary(account.getMemberId()).orElseThrow(AccountAccessImpl::denied);
        return new Snapshot(id, member.memberId(), member.clanId(), account.getRoles().stream()
                .map(SystemRole::getRoleId).collect(Collectors.toSet()));
    }

    @Override
    @Transactional(readOnly = true)
    public Snapshot currentAccount() {
        String id = currentUser.currentAccountId().orElseThrow(AccountAccessImpl::denied);
        var account = accounts.findById(id).orElseThrow(AccountAccessImpl::denied);
        if (account.getAccountStatus() != AccountStatus.Active) throw denied();
        var roles = account.getRoles().stream()
                .map(SystemRole::getRoleId).collect(Collectors.toSet());
        if (account.getMemberId() == null) {
            if (!roles.contains(SystemRoles.ADMIN)) throw denied();
            return new Snapshot(id, null, null, roles);
        }
        var member = genealogy.findMemberSummary(account.getMemberId()).orElseThrow(AccountAccessImpl::denied);
        return new Snapshot(id, member.memberId(), member.clanId(), roles);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<String, Contact> memberContacts(String clanId, java.util.Collection<String> memberIds) {
        if (memberIds.isEmpty()) return java.util.Map.of();
        return accounts.findContactsInClan(clanId, memberIds).stream().collect(Collectors.toMap(
                com.familyfund.identity.internal.entity.UserAccount::getMemberId,
                account -> new Contact(account.getPhoneNumber(), account.getEmail())));
    }

    @Override
    @Transactional
    public boolean updateMemberContact(String clanId, String memberId, String phone, String email) {
        var member = genealogy.findMemberSummary(memberId).orElseThrow(AccountAccessImpl::denied);
        if (!clanId.equals(member.clanId())) throw denied();
        var linked = accounts.findByMemberIdForUpdate(memberId);
        if (linked.isEmpty()) return false;
        var account = linked.get();
        if (phone == null) throw new com.familyfund.core.exception.BadRequestException("Số điện thoại tài khoản không được để trống");
        if (accounts.existsByPhoneNumberAndAccountIdNot(phone, account.getAccountId())
                || (email != null && accounts.existsByEmailAndAccountIdNot(email, account.getAccountId()))) {
            throw new com.familyfund.core.exception.DuplicateResourceException("Số điện thoại hoặc email đã được tài khoản khác sử dụng");
        }
        account.setPhoneNumber(phone); account.setEmail(email);
        accounts.saveAndFlush(account);
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasActiveAccount(String clanId, String memberId) {
        if (memberId == null || memberId.isBlank()) {
            return false;
        }
        return accounts.findByMemberId(memberId.trim())
                .filter(acc -> acc.getAccountStatus() == AccountStatus.Active)
                .isPresent();
    }

    @Override
    @Transactional
    public void syncLeadershipRole(String clanId, String previousMemberId, String newMemberId, String roleId) {
        if (roleId == null || roleId.isBlank()) {
            return;
        }
        if (previousMemberId != null && !previousMemberId.isBlank()
                && !previousMemberId.trim().equals(newMemberId == null ? null : newMemberId.trim())) {
            accounts.findByMemberId(previousMemberId.trim())
                    .ifPresent(acc -> identityRoleCommandService.revokeRoleFromAccount(acc.getAccountId(), roleId));
        }
        if (newMemberId != null && !newMemberId.isBlank()) {
            accounts.findByMemberId(newMemberId.trim())
                    .filter(acc -> acc.getAccountStatus() == AccountStatus.Active)
                    .ifPresent(acc -> identityRoleCommandService.assignRoleToAccount(acc.getAccountId(), roleId));
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Tài khoản không hoạt động hoặc chưa liên kết gia phả");
    }
}
