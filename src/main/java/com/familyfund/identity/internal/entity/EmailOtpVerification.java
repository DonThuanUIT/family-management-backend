package com.familyfund.identity.internal.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Entity
@Table(name = "email_otp_verifications")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EmailOtpVerification {

    public static final String PURPOSE_REGISTER_CREATOR = "REGISTER_CREATOR";
    public static final String PURPOSE_REGISTER_MEMBER = "REGISTER_MEMBER";

    @Id
    @Column(name = "otp_id", length = 36, nullable = false, updatable = false)
    private String otpId;

    @Column(name = "email", length = 150, nullable = false)
    private String email;

    @Column(name = "purpose", length = 30, nullable = false)
    private String purpose;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "code_digest", length = 64, nullable = false, columnDefinition = "CHAR(64)")
    private String codeDigest;

    @Column(name = "attempt_count", nullable = false)
    @Builder.Default
    private int attemptCount = 0;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
