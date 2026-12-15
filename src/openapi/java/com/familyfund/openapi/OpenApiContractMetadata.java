package com.familyfund.openapi;

import tools.jackson.databind.json.JsonMapper;
import java.io.InputStream;

/** Generation-only ledger guard. Receipt-backed Python review writes a separate candidate. */
final class OpenApiContractMetadata {
    private OpenApiContractMetadata() { }

    static void verifyUnappliedLedger() {
        try (InputStream stream = OpenApiContractMetadata.class.getResourceAsStream("/openapi-contract-metadata.json")) {
            if (stream == null) throw new IllegalStateException("Contract ledger missing");
            var ledger = JsonMapper.builder().build().readTree(stream);
            if (ledger.path("version").asInt() != 1 || !ledger.path("entries").isArray()
                    || !ledger.path("pendingCandidateIds").isArray()) {
                throw new IllegalStateException("Invalid contract ledger");
            }
            // Do not apply entries here: raw generation is the independent comparator.
            // Python performs source/handler/receipt validation before writing a separate candidate.
            var ids = new java.util.HashSet<String>();
            var pointers = new java.util.HashSet<String>();
            for (var entry : ledger.path("entries")) {
                if (!entry.path("id").isTextual() || !entry.path("pointer").isTextual()
                        || !ids.add(entry.path("id").asText()) || !pointers.add(entry.path("pointer").asText())) {
                    throw new IllegalStateException("Duplicate or malformed contract ledger entry");
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Contract ledger failed closed", failure);
        }
    }
}
