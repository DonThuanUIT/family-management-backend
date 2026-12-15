package com.familyfund.identity.internal.repository;

import com.familyfund.identity.internal.entity.EmailOtpVerification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface EmailOtpVerificationRepository extends JpaRepository<EmailOtpVerification, String> {

    Optional<EmailOtpVerification> findTopByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc(
            String email,
            String purpose
    );

    Optional<EmailOtpVerification> findTopByEmailIgnoreCaseAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(
            String email,
            String purpose
    );

    @Modifying
    long deleteByExpiresAtBefore(Instant cutoff);
}
