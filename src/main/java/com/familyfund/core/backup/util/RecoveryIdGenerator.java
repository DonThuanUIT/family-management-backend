package com.familyfund.core.backup.util;

import com.familyfund.core.utils.MonotonicIdSupport;
import org.springframework.stereotype.Component;

/**
 * Generator for {@code database_recovery_runs.recovery_id} (VARCHAR(20)).
 *
 * <p>Format {@code RCV} + 8-char Base36 timestamp + 6-char Crockford suffix = 17 characters.</p>
 */
@Component
public class RecoveryIdGenerator {

    public static final String PREFIX = "RCV";
    public static final int MAX_LENGTH = 20;

    private final MonotonicIdSupport idSupport = new MonotonicIdSupport(PREFIX, MAX_LENGTH);

    public String generate() {
        String candidate = idSupport.generate();
        return candidate.length() <= MAX_LENGTH ? candidate : candidate.substring(0, MAX_LENGTH);
    }
}