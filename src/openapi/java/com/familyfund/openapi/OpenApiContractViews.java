package com.familyfund.openapi;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** Synthetic weak-Map characterization inputs only; no DTO or generated-schema replacement. */
final class OpenApiContractViews {
    private OpenApiContractViews() { }
    static Map<String, Object> scalarAndNullFixture() {
        var value = new LinkedHashMap<String, Object>();
        value.put("text", "synthetic"); value.put("enabled", true);
        value.put("amount", new BigDecimal("0.01")); value.put("absent", null);
        var nested = new LinkedHashMap<String, Object>(); nested.put("absent", null);
        value.put("nested", nested);
        return value;
    }
}
