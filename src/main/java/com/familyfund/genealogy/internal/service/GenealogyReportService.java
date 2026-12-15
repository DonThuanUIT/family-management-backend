package com.familyfund.genealogy.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.export.*;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.BranchHierarchyNodeDto;
import com.familyfund.genealogy.internal.dto.response.GenealogyReport;
import com.familyfund.genealogy.internal.dto.response.GenealogyReport.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class GenealogyReportService {
    private final GenealogyQueryService genealogy;
    private final MemberService members;
    private final CurrentUserProvider current;
    private final com.familyfund.genealogy.internal.repository.MemberRepository repository;
    private final TabularReportExporter exporter;

    public GenealogyReport tree(String branchId) { return load(branchId, null, false); }
    public GenealogyReport memberList(String branchId, String groupBy) {
        if (!Set.of("generation", "branch").contains(groupBy))
            throw new BadRequestException("Chỉ nhóm theo generation hoặc branch");
        return load(branchId, groupBy, true);
    }
    private GenealogyReport load(String requested, String groupBy, boolean restricted) {
        String clan = TenantContext.getClanId();
        current.currentJwtPrincipal().ifPresent(p -> {
            if (!Objects.equals(p.clanId(), clan)) throw new AccessDeniedException("Sai phạm vi dòng họ");
        });
        String branchId = requested == null || requested.isBlank() ? null : requested.trim();
        var forest = genealogy.findBranchForest(clan);
        Map<String, BranchHierarchyNodeDto> flat = new LinkedHashMap<>();
        forest.forEach(b -> flatten(b, flat));
        if (branchId != null && !flat.containsKey(branchId)) throw new ResourceNotFoundException("Không tìm thấy nhánh");
        Set<String> visible = new LinkedHashSet<>(flat.keySet());
        if (restricted && !fullAccess(clan)) {
            if (!current.hasAuthority(SystemRoles.BRANCH_HEAD)) throw new AccessDeniedException("Bạn không có quyền xem báo cáo thành viên");
            visible.retainAll(current.currentMemberId().map(id -> genealogy.getBranchIdsManagedByMember(clan, id)).orElse(List.of()));
            if (branchId != null && !visible.contains(branchId)) throw new AccessDeniedException("Nhánh ngoài phạm vi quản lý");
        }
        Set<String> selected = new LinkedHashSet<>();
        if (branchId != null) collect(flat.get(branchId), selected); else selected.addAll(flat.keySet());
        selected.retainAll(visible);
        List<Person> people = members.getMembersByClan().stream().filter(m -> selected.contains(m.branchId()))
            .map(m -> new Person(m.memberId(), m.fullName(), m.generation(), m.status(), m.branchId(), m.branchName()))
            .sorted(Comparator.comparing(Person::generation, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Person::fullName).thenComparing(Person::memberId)).toList();
        List<Branch> roots = flat.values().stream().filter(b -> selected.contains(b.branchId()))
            .filter(b -> branchId != null ? branchId.equals(b.branchId()) : !selected.contains(b.parentBranchId()))
            .map(b -> branch(b, selected, people)).toList();
        Map<String,List<Person>> grouped = new LinkedHashMap<>();
        for (Person p : people) {
            String key = "branch".equals(groupBy) ? p.branchId() : Objects.toString(p.generation(), "unknown");
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }
        List<Group> groups = grouped.entrySet().stream().map(e -> new Group(e.getKey(),
            "branch".equals(groupBy) ? e.getValue().getFirst().branchName() : "Đời " + ("unknown".equals(e.getKey()) ? "chưa xác định" : e.getKey()),
            e.getValue().size(), count(e.getValue(), "Living"), count(e.getValue(), "Deceased"), List.copyOf(e.getValue()))).toList();
        return new GenealogyReport(Instant.now(), branchId, groupBy, people.size(), count(people,"Living"), count(people,"Deceased"), roots, groups);
    }
    private boolean fullAccess(String clan) {
        if (current.hasAuthority(SystemRoles.CLAN_HEAD) || current.hasAuthority(SystemRoles.ADMIN)) return true;
        return current.currentMemberId().map(id -> repository.isReportOrganizer(clan,id)).orElse(false);
    }
    private static long count(List<Person> list, String status) { return list.stream().filter(p -> status.equals(p.status())).count(); }
    private static void flatten(BranchHierarchyNodeDto b, Map<String,BranchHierarchyNodeDto> flat) {
        if (flat.putIfAbsent(b.branchId(),b) != null) return;
        b.childBranches().forEach(c -> flatten(c,flat));
    }
    private static void collect(BranchHierarchyNodeDto b, Set<String> ids) {
        if (!ids.add(b.branchId())) return;
        b.childBranches().forEach(c -> collect(c,ids));
    }
    private static Branch branch(BranchHierarchyNodeDto b, Set<String> ids, List<Person> people) {
        return new Branch(b.branchId(),b.branchName(),b.generationLevel(),b.parentBranchId(),
            people.stream().filter(p -> b.branchId().equals(p.branchId())).toList(),
            b.childBranches().stream().filter(c -> ids.contains(c.branchId())).map(c -> branch(c,ids,people)).toList());
    }
    public ExportFile exportTree(String branchId, String format) { return export(tree(branchId),true,format); }
    public ExportFile exportMembers(String branchId,String groupBy,String format) { return export(memberList(branchId,groupBy),false,format); }
    private ExportFile export(GenealogyReport report,boolean tree,String format) {
        List<ReportSection> sections = new ArrayList<>();
        if (tree) report.branches().forEach(b -> appendBranch(b,"",sections));
        else for (Group g:report.groups()) sections.add(section(g.label()+" — "+g.total()+" người; sống: "+g.living()+"; mất: "+g.deceased(),g.members()));
        if (sections.isEmpty()) sections.add(section("Chưa có thành viên",List.of()));
        return exporter.render(new ReportDocument(tree?"cay-pha-he":"thanh-vien",tree?"Báo cáo cây phả hệ":"Báo cáo thành viên",
            List.of("Phạm vi: "+Objects.toString(report.branchId(),"Toàn bộ phạm vi được phép"),
                "Tổng: "+report.total()+"; sống: "+report.living()+"; mất: "+report.deceased()),sections),format);
    }
    private static void appendBranch(Branch b,String path,List<ReportSection> sections) {
        String heading=path.isEmpty()?b.branchName():path+" → "+b.branchName();
        sections.add(section(heading+" (đời "+b.generationLevel()+", mã "+b.branchId()+", cha "+Objects.toString(b.parentBranchId(),"gốc")+")",b.members()));
        b.children().forEach(c -> appendBranch(c,heading,sections));
    }
    private static ReportSection section(String heading,List<Person> people) {
        return new ReportSection(heading,List.of(new ReportColumn("Mã thành viên"),new ReportColumn("Họ tên"),new ReportColumn("Đời"),new ReportColumn("Nhánh"),new ReportColumn("Tình trạng")),
            people.stream().map(p -> List.of(ReportCell.text(p.memberId()),ReportCell.text(p.fullName()),ReportCell.number(p.generation()),ReportCell.text(p.branchName()),ReportCell.text("Deceased".equals(p.status())?"Đã mất":"Còn sống"))).toList(),null);
    }
}
