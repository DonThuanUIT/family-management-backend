package com.familyfund.identity.internal.repository;

import com.familyfund.identity.internal.entity.UserAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA Repository for `UserAccount`.
 */
@Repository
public interface UserAccountRepository extends JpaRepository<UserAccount, String> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM UserAccount a WHERE a.memberId = :memberId")
    Optional<UserAccount> findByMemberIdForUpdate(@Param("memberId") String memberId);

    @Query(value = "SELECT a.* FROM user_accounts a JOIN members m ON m.member_id=a.member_id JOIN family_branches b ON b.branch_id=m.branch_id WHERE b.clan_id=:clanId AND a.member_id IN (:memberIds)", nativeQuery = true)
    List<UserAccount> findContactsInClan(@Param("clanId") String clanId, @Param("memberIds") Collection<String> memberIds);

    boolean existsByPhoneNumber(String phoneNumber);

    boolean existsByEmail(String email);

    boolean existsByPhoneNumberAndAccountIdNot(String phoneNumber, String accountId);

    boolean existsByEmailAndAccountIdNot(String email, String accountId);

    Optional<UserAccount> findByPhoneNumber(String phoneNumber);

    Optional<UserAccount> findByEmail(String email);

    Optional<UserAccount> findByMemberId(String memberId);

    @Query("SELECT account.sessionVersion FROM UserAccount account WHERE account.accountId = :id AND account.accountStatus = com.familyfund.identity.internal.entity.AccountStatus.Active")
    Optional<Long> findSessionVersion(@Param("id") String accountId);

    /** Bulk lookup used to fan a clan-wide notification out to every member account (US-39). */
    List<UserAccount> findByMemberIdIn(Collection<String> memberIds);
}
