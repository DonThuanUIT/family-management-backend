package com.familyfund.genealogy.internal.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.*;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

/** Strict decoding is local to this request; no global coercion settings are changed. */
public record UpdateMemberDemographicsRequest(
        @NotBlank @Size(max = 100) String fullName,
        @PastOrPresent LocalDate dateOfBirth,
        @NotNull @Pattern(regexp = "Male|Female|Other") String gender,
        @NotNull @Min(1) Integer generation) {

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static UpdateMemberDemographicsRequest fromJson(JsonNode node) {
        Set<String> fields = Set.of("fullName", "dateOfBirth", "gender", "generation");
        if (!node.isObject() || node.size() != fields.size()
                || !fields.stream().allMatch(node::has)
                || !node.get("fullName").isString() || !node.get("gender").isString()
                || !node.get("generation").isIntegralNumber()
                || !node.get("generation").canConvertToInt()) {
            throw new IllegalArgumentException("Expected exactly four demographics fields with valid JSON types");
        }
        JsonNode dob = node.get("dateOfBirth");
        LocalDate date = null;
        if (!dob.isNull()) {
            if (!dob.isString() || !dob.asString().matches("\\d{4}-\\d{2}-\\d{2}")) {
                throw new IllegalArgumentException("dateOfBirth must be an ISO date or null");
            }
            try {
                date = LocalDate.parse(dob.asString());
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("dateOfBirth must be a valid ISO date");
            }
        }
        return new UpdateMemberDemographicsRequest(node.get("fullName").asString().trim(),
                date, node.get("gender").asString(), node.get("generation").intValue());
    }
}
