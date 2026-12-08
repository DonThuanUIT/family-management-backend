package com.familyfund.event.internal.controller;
import com.familyfund.core.dto.ApiResponse;
import com.familyfund.event.internal.dto.response.TaskProgressReport;
import com.familyfund.event.internal.service.TaskProgressReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/reports/task-progress")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('CLAN_HEAD','BRANCH_HEAD','MEMBER','ADMIN')")
public class TaskProgressReportController {
    private final TaskProgressReportService service;
    @GetMapping public ApiResponse<TaskProgressReport> report(@RequestParam String eventId,@RequestParam(required=false) String status) {return ApiResponse.success(service.report(eventId,status));}
    @GetMapping("/export") public ResponseEntity<byte[]> export(@RequestParam String eventId,@RequestParam(required=false) String status,@RequestParam(defaultValue="xlsx") String format) {
        var f=service.export(eventId,status,format);
        return ResponseEntity.ok().header("Content-Type",f.contentType()).header("Content-Disposition","attachment; filename=\""+f.filename()+"\"").header("Cache-Control","no-store").body(f.content());
    }
}
