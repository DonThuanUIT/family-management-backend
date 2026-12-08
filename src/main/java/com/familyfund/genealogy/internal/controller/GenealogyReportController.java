package com.familyfund.genealogy.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.export.ExportFile;
import com.familyfund.genealogy.internal.dto.response.GenealogyReport;
import com.familyfund.genealogy.internal.service.GenealogyReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/reports")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('CLAN_HEAD','BRANCH_HEAD','MEMBER','ADMIN')")
public class GenealogyReportController {
    private final GenealogyReportService service;
    @GetMapping("/genealogy")
    public ApiResponse<GenealogyReport> tree(@RequestParam(required=false) String branchId) { return ApiResponse.success(service.tree(branchId)); }
    @GetMapping("/members")
    public ApiResponse<GenealogyReport> members(@RequestParam(required=false) String branchId,@RequestParam(defaultValue="generation") String groupBy) { return ApiResponse.success(service.memberList(branchId,groupBy)); }
    @GetMapping("/genealogy/export")
    public ResponseEntity<byte[]> treeFile(@RequestParam(required=false) String branchId,@RequestParam(defaultValue="pdf") String format) { return file(service.exportTree(branchId,format)); }
    @GetMapping("/members/export")
    public ResponseEntity<byte[]> membersFile(@RequestParam(required=false) String branchId,@RequestParam(defaultValue="generation") String groupBy,@RequestParam(defaultValue="xlsx") String format) { return file(service.exportMembers(branchId,groupBy,format)); }
    private static ResponseEntity<byte[]> file(ExportFile f) {
        return ResponseEntity.ok().header("Content-Type",f.contentType()).header("Content-Disposition","attachment; filename=\""+f.filename()+"\"").header("Cache-Control","no-store").body(f.content());
    }
}
