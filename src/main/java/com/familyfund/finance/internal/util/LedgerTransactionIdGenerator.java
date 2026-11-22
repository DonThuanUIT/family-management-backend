package com.familyfund.finance.internal.util;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Generator for immutable ledger transaction IDs (format: TX-YYYYMMDD-XXXXXX, <= 20 chars).
 */
@Component
public class LedgerTransactionIdGenerator {

    private static final String PREFIX = "TX-";
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    public String generate() {
        String datePart = LocalDate.now().format(DATE_FORMAT);
        char[] randomPart = new char[6];
        for (int i = 0; i < randomPart.length; i++) {
            randomPart[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return PREFIX + datePart + "-" + new String(randomPart);
    }
}
