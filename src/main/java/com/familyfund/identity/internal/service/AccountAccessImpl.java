package com.familyfund.identity.internal.service;

import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.genealogy.api.GenealogyQueryService;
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

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Tài khoản không hoạt động hoặc chưa liên kết gia phả");
    }
}
