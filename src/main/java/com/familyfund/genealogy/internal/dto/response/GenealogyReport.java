package com.familyfund.genealogy.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** US-64/65 contain no birth dates, contacts or account identifiers. */
public record GenealogyReport(Instant generatedAt, String branchId, String groupBy,
        int total, long living, long deceased, List<Branch> branches, List<Group> groups) {
    public record Person(String memberId, String fullName, Integer generation, String status,
            String branchId, String branchName) {}
    public record Branch(String branchId, String branchName, Integer generationLevel,
            String parentBranchId, List<Person> members, List<Branch> children) {}
    public record Group(String key, String label, int total, long living, long deceased, List<Person> members) {}
}
