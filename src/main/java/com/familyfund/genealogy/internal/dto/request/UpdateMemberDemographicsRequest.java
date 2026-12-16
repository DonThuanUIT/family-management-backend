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
        @NotNull @Min(1) Integer generation,
        @Size(max = 20) String parentMemberId,
        boolean parentMemberIdProvided) {

    public UpdateMemberDemographicsRequest(
            String fullName,
            LocalDate dateOfBirth,
            String gender,
            Integer generation
    ) {
        this(fullName, dateOfBirth, gender, generation, null, false);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static UpdateMemberDemographicsRequest fromJson(JsonNode node) {
        Set<String> requiredFields = Set.of("fullName", "dateOfBirth", "gender", "generation");
        int expectedSize = requiredFields.size() + (node.has("parentMemberId") ? 1 : 0);
        if (!node.isObject()
                || node.size() != expectedSize
                || !requiredFields.stream().allMatch(node::has)
                || !node.get("fullName").isString() || !node.get("gender").isString()
                || !node.get("generation").isIntegralNumber()
                || !node.get("generation").canConvertToInt()) {
            throw new IllegalArgumentException("Expected four core demographics fields (and optional parentMemberId) with valid JSON types");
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
        String parentMemberId = null;
        boolean parentProvided = false;
        if (node.has("parentMemberId")) {
            parentProvided = true;
            JsonNode parentNode = node.get("parentMemberId");
            if (!parentNode.isNull()) {
                if (!parentNode.isString()) {
                    throw new IllegalArgumentException("parentMemberId must be a string or null");
                }
                String trimmed = parentNode.asString().trim();
                if (trimmed.length() > 20) {
                    throw new IllegalArgumentException("parentMemberId must not exceed 20 characters");
                }
                parentMemberId = trimmed.isEmpty() ? null : trimmed;
            }
        }
        return new UpdateMemberDemographicsRequest(node.get("fullName").asString().trim(),
                date, node.get("gender").asString(), node.get("generation").intValue(),
                parentMemberId, parentProvided);
    }
}
