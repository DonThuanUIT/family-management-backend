package com.familyfund.event.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.event.api.event.TaskAssignedDomainEvent;
import com.familyfund.event.internal.dto.request.AssignTaskRequest;
import com.familyfund.event.internal.dto.request.CreateTaskRequest;
import com.familyfund.event.internal.dto.response.TaskResponse;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.entity.EventTask;
import com.familyfund.event.internal.mapper.TaskMapper;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.EventTaskRepository;
import com.familyfund.event.internal.util.TaskIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Service implementation for managing event tasks and assignments (US-07).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskServiceImpl implements TaskService {

    private final com.familyfund.event.internal.security.TaskAccess taskAccess;
    private final com.familyfund.event.internal.repository.EventPersonnelRepository personnel;
    private final EventRepository eventRepository;
    private final EventTaskRepository eventTaskRepository;
    private final TaskIdGenerator taskIdGenerator;
    private final TaskMapper taskMapper;
    private final CurrentUserProvider currentUserProvider;
    private final GenealogyQueryService genealogyQueryService;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional
    public TaskResponse createTask(String eventId, CreateTaskRequest request) {
        String clanId = taskAccess.clan();
        String createdByAccountId = currentUserProvider.currentAccountId()
                .orElseThrow(() -> new BadRequestException("Không tìm thấy thông tin tài khoản người tạo"));

        Event event = eventRepository.findByEventIdAndClanId(eventId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện với mã: " + eventId));

        Instant now = timestamp();
        requirePlanningWindow(event, now);

        // Deadline validation: must be in the future AND before event time
        if (request.deadline() == null || !request.deadline().isAfter(now)) {
            throw new BadRequestException("Hãy chọn hạn hoàn thành sau thời điểm hiện tại.");
        }
        if (event.getEventDatetime() != null && !request.deadline().isBefore(event.getEventDatetime())) {
            throw new BusinessRuleException("Hạn chót công việc phải trước thời gian diễn ra sự kiện");
        }

        BigDecimal advanceBudget = request.advanceBudget() != null ? request.advanceBudget() : BigDecimal.ZERO;
        if (advanceBudget.compareTo(BigDecimal.ZERO) < 0) {
            throw new BadRequestException("Ngân sách tạm ứng dự kiến phải lớn hơn hoặc bằng 0");
        }

        String assignedMemberId = normalizeIdentifier(request.assignedMemberId());
        String assignedBranchId = normalizeIdentifier(request.assignedBranchId());

        String memberName = null;
        if (assignedMemberId != null) {
            MemberSummaryDto member = genealogyQueryService.findMemberSummary(assignedMemberId)
                    .orElseThrow(() -> new ResourceNotFoundException("Thành viên không tồn tại trong gia phả: " + assignedMemberId));
            if (!clanId.equals(member.clanId())) {
                throw new BusinessRuleException(String.format("Thành viên %s không thuộc dòng họ hiện tại", assignedMemberId));
            }
            if (!genealogyQueryService.getMemberIdsByBranch(clanId, member.branchId()).contains(assignedMemberId)) {
                throw new BusinessRuleException("Chỉ có thể giao việc cho thành viên còn sống và có hồ sơ chính thức.");
            }
            memberName = member.fullName();
        }

        String branchName = null;
        if (assignedBranchId != null) {
            if (!genealogyQueryService.existsBranch(clanId, assignedBranchId)) {
                throw new ResourceNotFoundException("Chi/nhánh không tồn tại trong dòng họ: " + assignedBranchId);
            }
            branchName = genealogyQueryService.getBranchName(clanId, assignedBranchId).orElse(null);
        }

        boolean isAssigned = (assignedMemberId != null || assignedBranchId != null);
        TaskStatus status = isAssigned ? TaskStatus.InProgress : TaskStatus.Unassigned;

        String taskId = generateUniqueTaskId();

        EventTask task = EventTask.builder()
                .taskId(taskId)
                .eventId(eventId)
                .taskName(request.taskName().trim())
                .details(request.details() != null ? request.details().trim() : null)
                .advanceBudget(advanceBudget)
                .deadline(request.deadline())
                .status(status)
                .assignmentResponse(isAssigned ? "Pending" : null)
                .assignedBranchId(assignedBranchId)
                .assignedMemberId(assignedMemberId)
                .createdBy(createdByAccountId)
                .build();

        EventTask saved = eventTaskRepository.saveAndFlush(task);
        log.info("Task {} created for event {} with status {}", taskId, eventId, status);

        if (isAssigned) {
            eventPublisher.publishEvent(new TaskAssignedDomainEvent(
                    eventId,
                    clanId,
                    event.getEventName(),
                    saved.getTaskId(),
                    saved.getTaskName(),
                    saved.getAssignedMemberId(),
                    saved.getAssignedBranchId(),
                    saved.getAdvanceBudget(),
                    saved.getDeadline(),
                    createdByAccountId
            ));
            log.info("Published TaskAssignedDomainEvent for task {}", taskId);
        }

        return response(saved, branchName, memberName);
    }

    @Override
    @Transactional
    public TaskResponse assignTask(String eventId, String taskId, AssignTaskRequest request) {
        String clanId = taskAccess.clan();
        String currentAccountId = currentUserProvider.currentAccountId()
                .orElseThrow(() -> new BadRequestException("Không tìm thấy thông tin tài khoản người thực hiện"));

        Event event = eventRepository.findByEventIdAndClanId(eventId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện với mã: " + eventId));

        requirePlanningWindow(event, timestamp());

        EventTask task = findTaskForUpdate(eventId, taskId, clanId);

        if (task.getStatus() == TaskStatus.Completed) {
            throw new BusinessRuleException("Công việc đã hoàn thành, không thể phân công lại");
        }

        String assignedMemberId = normalizeIdentifier(request.assignedMemberId());
        String assignedBranchId = normalizeIdentifier(request.assignedBranchId());

        if (assignedMemberId == null && assignedBranchId == null) {
            throw new BadRequestException("Hãy chọn người hoặc nhánh gia đình phụ trách công việc.");
        }

        String memberName = null;
        if (assignedMemberId != null) {
            MemberSummaryDto member = genealogyQueryService.findMemberSummary(assignedMemberId)
                    .orElseThrow(() -> new ResourceNotFoundException("Thành viên không tồn tại trong gia phả: " + assignedMemberId));
            if (!clanId.equals(member.clanId())) {
                throw new BusinessRuleException(String.format("Thành viên %s không thuộc dòng họ hiện tại", assignedMemberId));
            }
            if (!genealogyQueryService.getMemberIdsByBranch(clanId, member.branchId()).contains(assignedMemberId)) {
                throw new BusinessRuleException("Chỉ có thể giao việc cho thành viên còn sống và có hồ sơ chính thức.");
            }
            memberName = member.fullName();
        }

        String branchName = null;
        if (assignedBranchId != null) {
            if (!genealogyQueryService.existsBranch(clanId, assignedBranchId)) {
                throw new ResourceNotFoundException("Chi/nhánh không tồn tại trong dòng họ: " + assignedBranchId);
            }
            branchName = genealogyQueryService.getBranchName(clanId, assignedBranchId).orElse(null);
        }

        task.setAssignedMemberId(assignedMemberId);
        task.setAssignedBranchId(assignedBranchId);
        task.setStatus(TaskStatus.InProgress);
        task.setAssignmentResponse("Pending");task.setAcceptedAt(null);task.setRespondedAt(null);
        task.setResponseMemberId(null);task.setRejectionReason(null);task.setProgressPercent(0);
        task.setProgressNote(null);task.setProgressUpdatedAt(null);task.setCompletedAt(null);

        EventTask updated = eventTaskRepository.saveAndFlush(task);
        log.info("Task {} assigned to member {} / branch {} with status {}",
                taskId, assignedMemberId, assignedBranchId, TaskStatus.InProgress);

        eventPublisher.publishEvent(new TaskAssignedDomainEvent(
                eventId,
                clanId,
                event.getEventName(),
                updated.getTaskId(),
                updated.getTaskName(),
                updated.getAssignedMemberId(),
                updated.getAssignedBranchId(),
                updated.getAdvanceBudget(),
                updated.getDeadline(),
                currentAccountId
        ));
        log.info("Published TaskAssignedDomainEvent for task {}", taskId);

        return response(updated, branchName, memberName);
    }

    @Override
    @Transactional
    public TaskResponse completeTask(String eventId, String taskId) {
        String clanId = taskAccess.clan();
        Event event = eventRepository.findByEventIdAndClanId(eventId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện với mã: " + eventId));
        if (event.getStatus() == EventStatus.Closed) {
            throw new BusinessRuleException("Sự kiện đã khóa sổ, không thể hoàn thành công việc");
        }

        EventTask task = findTaskForUpdate(eventId, taskId, clanId);
        if (!taskAccess.canManage(eventId) && !taskAccess.canWork(task,clanId)) throw com.familyfund.event.internal.security.TaskAccess.denied();
        if (!task.getStatus().canTransitionTo(TaskStatus.Completed)) {
            throw new BusinessRuleException("Công việc phải được phân công trước khi đánh dấu hoàn thành");
        }
        if (task.getStatus() != TaskStatus.Completed) {
            task.setStatus(TaskStatus.Completed);
            task.setCompletedAt(timestamp());task.setProgressPercent(100);
            task = eventTaskRepository.saveAndFlush(task);
        }
        return response(task, resolveBranchName(clanId, task.getAssignedBranchId()),
                resolveMemberName(task.getAssignedMemberId()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TaskResponse> getTasksByEvent(String eventId, TaskStatus status, String assignedMemberId, String assignedBranchId) {
        String clanId = taskAccess.clan();

        if (!eventRepository.existsByEventIdAndClanId(eventId, clanId)) {
            throw new ResourceNotFoundException("Không tìm thấy sự kiện với mã: " + eventId);
        }

        List<EventTask> tasks = eventTaskRepository.findAllByEvent_EventIdAndEvent_ClanIdOrderByDeadlineAsc(eventId, clanId);

        String normalizedMemberId = normalizeIdentifier(assignedMemberId);
        String normalizedBranchId = normalizeIdentifier(assignedBranchId);

        var scope = taskAccess.readScope(eventId, clanId, tasks);
        List<EventTask> filteredTasks = tasks.stream()
                .filter(scope.readable())
                .filter(t -> status == null || t.getStatus() == status)
                .filter(t -> normalizedMemberId == null || normalizedMemberId.equals(t.getAssignedMemberId()))
                .filter(t -> normalizedBranchId == null || normalizedBranchId.equals(t.getAssignedBranchId()))
                .toList();

        if (filteredTasks.isEmpty()) {
            return Collections.emptyList();
        }

        Set<String> memberIds = filteredTasks.stream()
                .map(EventTask::getAssignedMemberId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Set<String> branchIds = filteredTasks.stream()
                .map(EventTask::getAssignedBranchId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<String, String> memberNameMap = new HashMap<>();
        for (String mid : memberIds) {
            genealogyQueryService.findMemberSummary(mid)
                    .ifPresent(m -> memberNameMap.put(mid, m.fullName()));
        }

        Map<String, String> branchNameMap = new HashMap<>();
        for (String bid : branchIds) {
            genealogyQueryService.getBranchName(clanId, bid)
                    .ifPresent(b -> branchNameMap.put(bid, b));
        }

        return filteredTasks.stream()
                .map(t -> response(
                        t,
                        branchNameMap.get(t.getAssignedBranchId()),
                        memberNameMap.get(t.getAssignedMemberId()), scope.worker().test(t)
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public TaskResponse getTaskDetail(String eventId, String taskId) {
        String clanId = taskAccess.clan();

        if (!eventRepository.existsByEventIdAndClanId(eventId, clanId)) {
            throw new ResourceNotFoundException("Không tìm thấy sự kiện với mã: " + eventId);
        }

        EventTask task = eventTaskRepository.findByTaskIdAndEvent_ClanId(taskId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy công việc với mã: " + taskId));

        if (!task.getEventId().equals(eventId)) {
            throw new BadRequestException("Công việc không thuộc sự kiện: " + eventId);
        }
        var scope = taskAccess.readScope(eventId, clanId, List.of(task));
        if (!scope.readable().test(task)) {
            throw com.familyfund.event.internal.security.TaskAccess.denied();
        }

        String memberName = resolveMemberName(task.getAssignedMemberId());
        String branchName = resolveBranchName(clanId, task.getAssignedBranchId());

        return response(task, branchName, memberName, scope.worker().test(task));
    }

    @Override
    @Transactional
    public TaskResponse acceptTask(String eventId,String taskId) {
        String clan=taskAccess.clan();EventTask task=activeWork(eventId,taskId,clan);
        if(!"Accepted".equals(task.getAssignmentResponse())) {
            task.setAssignmentResponse("Accepted");task.setAcceptedAt(timestamp());
            task.setRespondedAt(task.getAcceptedAt());task.setResponseMemberId(currentUserProvider.currentMemberId().orElseThrow());
            eventTaskRepository.saveAndFlush(task);
        }
        return response(task,resolveBranchName(clan,task.getAssignedBranchId()),resolveMemberName(task.getAssignedMemberId()));
    }
    @Override
    @Transactional
    public TaskResponse rejectTask(String eventId,String taskId,com.familyfund.event.internal.dto.request.RejectTaskRequest request) {
        String clan=taskAccess.clan();EventTask task=activeWork(eventId,taskId,clan);
        task.setAssignmentResponse("Rejected");task.setRespondedAt(timestamp());
        task.setResponseMemberId(currentUserProvider.currentMemberId().orElseThrow());
        task.setRejectionReason(request.reason().trim());task.setStatus(TaskStatus.Unassigned);
        task.setAssignedMemberId(null);task.setAssignedBranchId(null);task.setAcceptedAt(null);
        task.setProgressPercent(0);task.setProgressNote(null);task.setProgressUpdatedAt(null);
        eventTaskRepository.saveAndFlush(task);
        var organizers=personnel.findAllByEventId(eventId).stream().filter(p -> !Boolean.TRUE.equals(p.getIsReadOnly()))
            .filter(p -> p.getEventRole()==com.familyfund.event.api.dto.EventRole.HeadOfOrganizer || p.getEventRole()==com.familyfund.event.api.dto.EventRole.OrganizerMember)
            .map(com.familyfund.event.internal.entity.EventPersonnel::getMemberId).distinct().toList();
        eventPublisher.publishEvent(new com.familyfund.event.api.event.TaskRejectedDomainEvent(clan,eventId,taskId,
            task.getTaskName(),task.getRejectionReason(),task.getCreatedBy(),organizers));
        return response(task,null,null);
    }
    @Override
    @Transactional
    public TaskResponse updateProgress(String eventId,String taskId,com.familyfund.event.internal.dto.request.UpdateTaskProgressRequest request) {
        String clan=taskAccess.clan();EventTask task=activeWork(eventId,taskId,clan);
        task.setProgressPercent(request.progressPercent());task.setProgressNote(request.note()==null?null:request.note().trim());
        task.setProgressUpdatedAt(timestamp());eventTaskRepository.saveAndFlush(task);
        return response(task,resolveBranchName(clan,task.getAssignedBranchId()),resolveMemberName(task.getAssignedMemberId()));
    }
    static void requirePlanningWindow(Event event, Instant now) {
        boolean planning = event.getStatus() == EventStatus.Draft
                || event.getStatus() == EventStatus.RegistrationOpen
                || event.getStatus() == EventStatus.RegistrationClosed;
        if (!planning || event.getEventDatetime() == null || !event.getEventDatetime().isAfter(now)) {
            throw new BusinessRuleException("Chỉ có thể tạo hoặc phân công việc trước khi sự kiện diễn ra và chưa kết thúc hoặc khóa sổ.");
        }
    }

    private static Instant timestamp() {
        return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }
    private EventTask activeWork(String eventId,String taskId,String clan) {
        Event event=eventRepository.findByEventIdAndClanId(eventId,clan).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện"));
        if(event.getStatus()==EventStatus.Closed)throw new BusinessRuleException("Sự kiện đã khóa sổ, không thể cập nhật công việc");
        EventTask task=findTaskForUpdate(eventId,taskId,clan);taskAccess.requireWorker(task,clan);
        if(task.getStatus()!=TaskStatus.InProgress && task.getStatus()!=TaskStatus.Overdue)
            throw new BusinessRuleException("Công việc chưa được phân công hoặc đã hoàn thành");
        return task;
    }
    private TaskResponse response(EventTask task,String branch,String member) {
        return response(task, branch, member, taskAccess.canWork(task, TenantContext.getClanId()));
    }

    private TaskResponse response(EventTask task, String branch, String member, boolean assignedToCaller) {
        TaskResponse raw=taskMapper.toResponse(task,branch,member);
        boolean closed=eventRepository.findByEventIdAndClanId(task.getEventId(),TenantContext.getClanId())
            .map(e -> e.getStatus()==EventStatus.Closed).orElse(true);
        boolean canWork=!closed && task.getStatus()!=TaskStatus.Completed && task.getStatus()!=TaskStatus.Unassigned
            && assignedToCaller;
        return new TaskResponse(raw.taskId(),raw.eventId(),raw.taskName(),raw.details(),raw.advanceBudget(),raw.deadline(),raw.status(),
            raw.assignedBranchId(),raw.assignedBranchName(),raw.assignedMemberId(),raw.assignedMemberName(),raw.createdBy(),
            task.getAssignmentResponse(),task.getAcceptedAt(),task.getRespondedAt(),task.getResponseMemberId(),task.getRejectionReason(),
            task.getProgressPercent(),task.getProgressNote(),task.getProgressUpdatedAt(),task.getCompletedAt(),canWork,canWork,assignedToCaller);
    }

    private EventTask findTaskForUpdate(String eventId, String taskId, String clanId) {
        EventTask task = eventTaskRepository.findForUpdate(taskId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy công việc với mã: " + taskId));
        if (!task.getEventId().equals(eventId)) {
            throw new BadRequestException("Công việc không thuộc sự kiện: " + eventId);
        }
        return task;
    }

    private String normalizeIdentifier(String id) {
        return (id != null && !id.isBlank()) ? id.trim() : null;
    }

    private String resolveMemberName(String memberId) {
        if (memberId == null) {
            return null;
        }
        return genealogyQueryService.findMemberSummary(memberId)
                .map(MemberSummaryDto::fullName)
                .orElse(null);
    }

    private String resolveBranchName(String clanId, String branchId) {
        if (branchId == null) {
            return null;
        }
        return genealogyQueryService.getBranchName(clanId, branchId).orElse(null);
    }

    private String generateUniqueTaskId() {
        String taskId;
        int attempts = 0;
        do {
            taskId = taskIdGenerator.generate();
            attempts++;
            if (attempts > 10) {
                throw new IllegalStateException("Không thể tạo mã định danh duy nhất cho công việc");
            }
        } while (eventTaskRepository.existsByTaskId(taskId));
        return taskId;
    }
}

