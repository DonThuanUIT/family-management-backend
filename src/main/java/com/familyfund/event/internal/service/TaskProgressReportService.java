package com.familyfund.event.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.export.*;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.internal.dto.response.TaskProgressReport;
import com.familyfund.event.internal.dto.response.TaskProgressReport.Row;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.security.TaskAccess;
import com.familyfund.genealogy.api.GenealogyQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly=true)
public class TaskProgressReportService {
    private final TaskService tasks;
    private final EventRepository events;
    private final EventPersonnelRepository personnel;
    private final GenealogyQueryService genealogy;
    private final CurrentUserProvider current;
    private final TaskAccess access;
    private final TabularReportExporter exporter;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    public TaskProgressReport report(String eventId,String status) {
        String clan=access.clan();
        var event=events.findByEventIdAndClanId(eventId,clan).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện"));
        if(status!=null && !Set.of("Unassigned","InProgress","Overdue","Completed").contains(status)) throw new BadRequestException("Trạng thái không hợp lệ");
        boolean organizer=current.currentMemberId().map(id -> personnel.findAllByEventIdAndMemberId(eventId,id).stream()
            .anyMatch(p -> p.getEventRole()==EventRole.HeadOfOrganizer || p.getEventRole()==EventRole.OrganizerMember)).orElse(false);
        boolean full=current.hasAuthority(SystemRoles.ADMIN)||current.hasAuthority(SystemRoles.CLAN_HEAD)||organizer;
        if(!full && !current.hasAuthority(SystemRoles.BRANCH_HEAD)) throw new AccessDeniedException("Bạn không có quyền xem báo cáo công việc");
        Set<String> scope=full?Set.of():new HashSet<>(current.currentMemberId().map(id -> genealogy.getBranchIdsManagedByMember(clan,id)).orElse(List.of()));
        var source=tasks.getTasksByEvent(eventId,null,null,null);
        var assignees=genealogy.findMemberSummaries(source.stream().map(t -> t.assignedMemberId()).filter(Objects::nonNull).toList());
        Instant now=Instant.now();
        List<Row> rows=source.stream().filter(t -> full || scope.contains(t.assignedBranchId()) ||
            (t.assignedMemberId()!=null && assignees.containsKey(t.assignedMemberId()) && scope.contains(assignees.get(t.assignedMemberId()).branchId())))
            .map(t -> {
                boolean complete=t.status()==com.familyfund.event.api.dto.TaskStatus.Completed;
                Instant end=complete?t.completedAt():now;
                Long delay=t.deadline()==null||end==null?null:Math.max(0,Duration.between(t.deadline(),end).toMinutes());
                String effective=!complete && t.deadline()!=null && t.deadline().isBefore(now) ? "Overdue":t.status().name();
                return new Row(t.taskId(),t.taskName(),effective,t.assignedBranchId(),t.assignedBranchName(),t.assignedMemberId(),t.assignedMemberName(),t.deadline(),t.progressPercent(),t.progressNote(),t.completedAt(),delay);
            }).filter(t -> status==null || status.equals(t.status())).toList();
        var progress=rows.stream().map(Row::progressPercent).filter(Objects::nonNull).mapToInt(Integer::intValue).summaryStatistics();
        return new TaskProgressReport(eventId,event.getEventName(),now,status,rows.size(),rows.stream().filter(t -> "Completed".equals(t.status())).count(),
            rows.stream().filter(t -> !"Completed".equals(t.status()) && t.deadline()!=null && t.deadline().isBefore(now)).count(),
            progress.getCount()==0?null:progress.getAverage(),(int)progress.getCount(),rows);
    }
    public ExportFile export(String eventId,String status,String format) {
        var r=report(eventId,status);
        // Give names and timestamps enough room with both Arial and DejaVu on the existing A4 exporter.
        List<ReportColumn> columns=List.of(
            new ReportColumn("Công việc",18f,CellKind.TEXT),
            new ReportColumn("Trạng thái",12f,CellKind.TEXT),
            new ReportColumn("Người / nhánh phụ trách",14f,CellKind.TEXT),
            new ReportColumn("Hạn chót",15f,CellKind.TEXT),
            new ReportColumn("Tiến độ (%)",7f,CellKind.NUMBER),
            new ReportColumn("Ghi chú",12f,CellKind.TEXT),
            new ReportColumn("Hoàn thành lúc",15f,CellKind.TEXT),
            new ReportColumn("Trễ (phút)",7f,CellKind.TEXT));
        var rows=r.tasks().stream().map(t -> List.of(ReportCell.text(t.taskName()),ReportCell.text(label(t.status())),
            ReportCell.text(Objects.toString(t.assignedMemberName(),Objects.toString(t.assignedMemberId(),""))+" / "+Objects.toString(t.assignedBranchName(),Objects.toString(t.assignedBranchId(),"Chưa giao"))),
            ReportCell.text(date(t.deadline())),ReportCell.number(t.progressPercent()),ReportCell.text(t.progressNote()),
            ReportCell.text(date(t.completedAt())),ReportCell.text(t.delayMinutes()==null?"Chưa xác định":t.delayMinutes()))).toList();
        return exporter.render(new ReportDocument("tien-do-cong-viec","Báo cáo tiến độ — "+r.eventName(),
            List.of("Trạng thái: "+(status==null?"Tất cả":label(status)),"Tổng: "+r.total()+"; hoàn thành: "+r.completed()+"; quá hạn: "+r.overdue(),
                "Tiến độ trung bình: "+(r.averageProgress()==null?"Chưa xác định":String.format(Locale.ROOT,"%.1f%%",r.averageProgress()))+" ("+r.knownProgress()+" công việc có dữ liệu)"),
            List.of(new ReportSection("Công việc",columns,rows,null))),format);
    }
    private static String date(Instant value) {return value==null?"Chưa xác định":DATE.format(value);}
    private static String label(String value) {return switch(value) {case "Completed" -> "Hoàn thành";case "Overdue" -> "Quá hạn";case "InProgress" -> "Đang thực hiện";default -> "Chưa giao";};}
}
