package com.familyfund.event.internal.service;

import com.familyfund.core.security.JwtTokenProvider;
import com.familyfund.genealogy.internal.entity.*;
import com.familyfund.genealogy.internal.repository.*;
import com.familyfund.identity.internal.entity.*;
import com.familyfund.identity.internal.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP authorization, migrated PostgreSQL and persisted contact/privacy behavior. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={"server.address=127.0.0.1","app.notification.inbox.enabled=true"})
@Tag("integration")
class Feature03TaskTest {
    @LocalServerPort int port;
    @Autowired JwtTokenProvider tokens;
    @Autowired ClanRepository clans;
    @Autowired FamilyBranchRepository branches;
    @Autowired MemberRepository members;
    @Autowired UserAccountRepository accounts;
    @Autowired AccountRoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    final ObjectMapper json = new ObjectMapper();
    final HttpClient client = HttpClient.newHttpClient();
    String clan, branch, otherBranch, event, oldPhone;
    String[] people, ids;
    String suffix;
    static final String PASSWORD="Feature03-test-password";

    @Autowired TaskProgressWarningIssuer warnings;
    @Autowired TaskOverdueEscalationIssuer escalations;
    @Autowired TaskService service;
    @Autowired com.familyfund.event.internal.repository.EventTaskRepository taskRows;
    @BeforeEach void seed() {
        suffix=UUID.randomUUID().toString().replace("-", "").substring(0,8);
        clan="F03C"+suffix; branch="F03B"+suffix; otherBranch="F03X"+suffix; event="F03E"+suffix;
        people=new String[5]; ids=new String[5];
        oldPhone=phone(1);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            clans.save(Clan.builder().clanId(clan).clanName("Synthetic profile clan").build());
            var root=branches.save(FamilyBranch.builder().branchId(branch).clanId(clan).branchName("Profile branch").generationLevel(1).build());
            var other=branches.save(FamilyBranch.builder().branchId(otherBranch).clanId(clan).branchName("Other branch").generationLevel(1).build());
            for(int i=0;i<5;i++) {
                people[i]="F03M"+i+suffix; ids[i]="F03A"+i+suffix;
                members.save(Member.builder().memberId(people[i]).branch(i==4?other:root)
                    .fullName("Synthetic "+i).gender("Other").generation(2).status("Living")
                    .dateOfBirth(LocalDate.of(1990,1,1)).phoneNumber("0999999999").email("stale@example.test").build());
                accounts.save(UserAccount.builder().accountId(ids[i]).memberId(people[i]).phoneNumber(phone(i))
                    .email(i+suffix+"@example.test").passwordHash(encoder.encode(PASSWORD)).accountStatus(AccountStatus.Active).build());
                roles.save(new AccountRole(new AccountRoleId(ids[i], i==0?"ROLE_CLAN_HEAD":"ROLE_MEMBER"),Instant.now()));
            }
            root.setRepresentative(members.findById(people[0]).orElseThrow()); branches.save(root);
        });
        jdbc.update("INSERT INTO events(event_id,clan_id,event_name,event_datetime,location,status,created_by) VALUES (?,?,?,CURRENT_TIMESTAMP+INTERVAL '1 day',?,'RegistrationOpen',?)",event,clan,"Synthetic workflow event","Synthetic venue",ids[0]);
        jdbc.update("INSERT INTO event_personnel(event_id,member_id,event_role) VALUES (?,?,'OrganizerMember')",event,people[2]);
    }
    String phone(int i) { return "09"+String.format("%08d", (Long.parseLong(suffix,16)%9000000)*10+i); }
    String token(int i,String role) { return tokens.generateAccessToken(ids[i],clan,people[i],"Synthetic",Set.of("ROLE_"+role)); }
    HttpResponse<String> send(String method,String path,Object body,int person,String role) throws Exception {
        return send(method,path,body,token(person,role),clan);
    }
    HttpResponse<String> send(String method,String path,Object body,String token,String hint) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/"+path)).timeout(Duration.ofSeconds(20))
            .header("Content-Type","application/json").header("X-Clan-Id",hint);
        if(token!=null)b.header("Authorization","Bearer "+token);
        return client.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode data(HttpResponse<String> response,int status) {
        assertThat(response.statusCode()).as("HTTP response: %s",response.body()).isEqualTo(status);
        return json.readTree(response.body()).path("data");
    }
    JsonNode member(String memberId,int caller,String role) throws Exception {
        for(var node:data(send("GET","members",null,caller,role),200))if(node.path("memberId").asText().equals(memberId))return node;
        throw new AssertionError("Member missing from clan list");
    }
    Map<String,Object> contact(String phone,String email) { var map=new HashMap<String,Object>();map.put("phoneNumber",phone);map.put("email",email);return map; }
    void consent(boolean phone,boolean email) throws Exception {
        data(send("PUT","members/me/privacy-settings",Map.of("shareDateOfBirth",false,"sharePhoneNumber",phone,"shareEmail",email),1,"MEMBER"),200);
    }
    String path(String task,String action){return "events/"+event+"/tasks/"+task+"/"+action;}
    JsonNode create(String member,String branchId) throws Exception {
        var payload=new HashMap<String,Object>();payload.put("taskName","Synthetic preparation");payload.put("details","Synthetic details");
        payload.put("deadline",Instant.now().plusSeconds(3600).toString());payload.put("advanceBudget",10000);
        payload.put("assignedMemberId",member);payload.put("assignedBranchId",branchId);
        return data(send("POST","events/"+event+"/tasks",payload,0,"CLAN_HEAD"),201);
    }
    JsonNode task(String id,int caller,String role) throws Exception {return data(send("GET","events/"+event+"/tasks/"+id,null,caller,role),200);}
    void awaitInbox(String task,String account,String title) throws Exception {
        for(int attempt=0;attempt<100;attempt++){
            Integer count=jdbc.queryForObject("SELECT count(*) FROM notifications WHERE reference_id=? AND recipient_account_id=? AND title LIKE ?",Integer.class,task,account,title+"%");
            if(count!=null && count>0)return;Thread.sleep(50);
        }
        throw new AssertionError("Committed task notification missing");
    }
    @Test void expiredWorkPreservesProgressAndCanStillFinish() throws Exception {
        String id = create(people[1], null).path("taskId").asText();
        data(send("POST", path(id,"progress"), Map.of("progressPercent",40,"note","Test"),1,"MEMBER"),200);
        jdbc.update("UPDATE event_tasks SET deadline=CURRENT_TIMESTAMP-INTERVAL '1 minute' WHERE task_id=?",id);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            new ExpiredTaskTransition(taskRows).markOverdue();
            new ExpiredTaskTransition(taskRows).markOverdue();
        });
        var late = task(id,1,"MEMBER");
        assertThat(late.path("status").asText()).isEqualTo("Overdue");
        assertThat(late.path("progressPercent").asInt()).isEqualTo(40);
        assertThat(late.path("progressNote").asText()).isEqualTo("Test");
        data(send("POST",path(id,"progress"),Map.of("progressPercent",80,"note","Updated"),1,"MEMBER"),200);
        assertThat(data(send("POST",path(id,"complete"),null,1,"MEMBER"),200).path("status").asText()).isEqualTo("Completed");
    }

    @Test void memberRoundTrip() throws Exception {
        JsonNode created=create(people[1],null);String id=created.path("taskId").asText();
        assertThat(created.path("status").asText()).isEqualTo("InProgress");
        awaitInbox(id,ids[1],"Bạn được giao việc");
        assertThat(task(id,1,"MEMBER").path("assignedToMe").asBoolean()).isTrue();
        assertThat(send("GET", "events/" + event + "/tasks/" + id, null, 3, "MEMBER").statusCode())
                .isEqualTo(403);
        assertThat(task(id,2,"MEMBER").path("canRespond").asBoolean()).isFalse();
        var accepted=data(send("POST",path(id,"accept"),null,1,"MEMBER"),200);
        assertThat(accepted.path("assignmentResponse").asText()).isEqualTo("Accepted");
        assertThat(accepted.path("acceptedAt").asText()).isNotBlank();
        var update=data(send("POST",path(id,"progress"),Map.of("progressPercent",60,"note","Đã chuẩn bị vật tư"),1,"MEMBER"),200);
        assertThat(update.path("progressPercent").asInt()).isEqualTo(60);
        assertThat(task(id,0,"CLAN_HEAD").path("progressNote").asText()).isEqualTo("Đã chuẩn bị vật tư");
        var done=data(send("POST",path(id,"complete"),null,1,"MEMBER"),200);
        assertThat(done.path("status").asText()).isEqualTo("Completed");assertThat(done.path("progressPercent").asInt()).isEqualTo(100);
        String completed=done.path("completedAt").asText();assertThat(completed).isNotBlank();
        assertThat(data(send("POST",path(id,"complete"),null,1,"MEMBER"),200).path("completedAt").asText()).isEqualTo(completed);
        assertThat(task(id,1,"MEMBER").path("canUpdateProgress").asBoolean()).isFalse();
        assertThat(send("POST",path(id,"progress"),Map.of("progressPercent",20),1,"MEMBER").statusCode()).isEqualTo(400);
        assertThat(warnings.issueProgressWarning(id,Instant.now())).isFalse();
        jdbc.update("UPDATE event_tasks SET deadline=CURRENT_TIMESTAMP-INTERVAL '13 hours' WHERE task_id=?",id);
        assertThat(escalations.issueOverdueEscalation(id,Instant.now())).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_progress_alerts WHERE task_id=?",Integer.class,id)).isZero();
    }
    @Test void refusalAndReassignment() throws Exception {
        String id=create(people[1],null).path("taskId").asText();
        assertThat(send("POST",path(id,"reject"),Map.of("reason","   "),1,"MEMBER").statusCode()).isEqualTo(400);
        var rejected=data(send("POST",path(id,"reject"),Map.of("reason"," Không thể tham gia "),1,"MEMBER"),200);
        assertThat(rejected.path("status").asText()).isEqualTo("Unassigned");assertThat(rejected.path("assignedMemberId").isNull()).isTrue();
        assertThat(rejected.path("rejectionReason").asText()).isEqualTo("Không thể tham gia");
        assertThat(rejected.path("responseMemberId").asText()).isEqualTo(people[1]);assertThat(rejected.path("respondedAt").asText()).isNotBlank();
        awaitInbox(id,ids[2],"Công việc bị từ chối");awaitInbox(id,ids[0],"Công việc bị từ chối");
        var reassigned=data(send("POST",path(id,"assign"),Map.of("assignedMemberId",people[3]),2,"MEMBER"),200);
        assertThat(reassigned.path("assignmentResponse").asText()).isEqualTo("Pending");
        assertThat(reassigned.path("rejectionReason").isNull()).isTrue();
        assertThat(send("POST",path(id,"accept"),null,1,"MEMBER").statusCode()).isEqualTo(403);
        data(send("POST",path(id,"accept"),null,3,"MEMBER"),200);
        awaitInbox(id,ids[3],"Bạn được giao việc");
    }
    @Test void listAndDetailRespectTheSameReadScope() throws Exception {
        String own = create(people[1], null).path("taskId").asText();
        String outside = create(people[4], null).path("taskId").asText();
        String group = create(null, branch).path("taskId").asText();
        String path = "events/" + event + "/tasks";
        var mine = data(send("GET", path, null, 1, "MEMBER"), 200);
        assertThat(mine.size()).isEqualTo(1);
        assertThat(mine.get(0).path("taskId").asText()).isEqualTo(own);
        assertThat(data(send("GET", path + "?assignedMemberId=" + people[4], null, 1, "MEMBER"), 200).size()).isZero();
        assertThat(send("GET", path + "/" + group, null, 1, "MEMBER").statusCode()).isEqualTo(403);
        assertThat(data(send("GET", path, null, 0, "BRANCH_HEAD"), 200).size()).isEqualTo(2);
        assertThat(send("GET", path + "/" + outside, null, 0, "BRANCH_HEAD").statusCode()).isEqualTo(403);
        assertThat(data(send("GET", path, null, 2, "MEMBER"), 200).size()).isEqualTo(3);
        assertThat(data(send("GET", "reports/task-progress?eventId=" + event, null, 0, "BRANCH_HEAD"), 200)
                .path("total").asInt()).isEqualTo(2);
    }

    @Test void branchHeadCanWorkInDescendantsButNotOnIndividualAssignments() throws Exception {
        String leaf = "F03L" + suffix;
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var parent = branches.findById(branch).orElseThrow();
            var child = branches.save(FamilyBranch.builder().branchId("F03S" + suffix).clanId(clan)
                    .branchName("Child").generationLevel(2).parentBranch(parent).build());
            branches.save(FamilyBranch.builder().branchId(leaf).clanId(clan)
                    .branchName("Leaf").generationLevel(3).parentBranch(child).build());
        });
        String group = create(null, leaf).path("taskId").asText();
        String personal = create(people[1], null).path("taskId").asText();
        assertThat(task(group, 0, "BRANCH_HEAD").path("canRespond").asBoolean()).isTrue();
        assertThat(task(personal, 0, "BRANCH_HEAD").path("canRespond").asBoolean()).isFalse();
        assertThat(send("POST", path(personal, "accept"), null, 0, "BRANCH_HEAD").statusCode()).isEqualTo(403);
        data(send("POST", path(group, "accept"), null, 0, "BRANCH_HEAD"), 200);
    }

    @Test void branchRepresentativeOnly() throws Exception {
        String id=create(null,branch).path("taskId").asText();awaitInbox(id,ids[0],"Bạn được giao việc");
        assertThat(send("POST",path(id,"accept"),null,1,"MEMBER").statusCode()).isEqualTo(403);
        assertThat(send("POST",path(id,"accept"),null,1,"BRANCH_HEAD").statusCode()).isEqualTo(403);
        assertThat(send("POST",path(id,"accept"),null,0,"MEMBER").statusCode()).isEqualTo(403);
        data(send("POST",path(id,"accept"),null,0,"BRANCH_HEAD"),200);
        data(send("POST",path(id,"progress"),Map.of("progressPercent",25,"note","Nhánh đã chuẩn bị"),0,"BRANCH_HEAD"),200);
        data(send("POST",path(id,"complete"),null,0,"BRANCH_HEAD"),200);
    }
    @Test void permissionAndClosedEvent() throws Exception {
        String id=create(people[1],null).path("taskId").asText();
        for(String action:List.of("accept","complete"))assertThat(send("POST",path(id,action),null,3,"MEMBER").statusCode()).isEqualTo(403);
        assertThat(send("POST",path(id,"assign"),Map.of("assignedMemberId",people[3]),3,"MEMBER").statusCode()).isEqualTo(403);
        assertThat(send("POST",path(id,"progress"),Map.of("progressPercent",101),1,"MEMBER").statusCode()).isEqualTo(400);
        assertThat(send("POST",path(id,"progress"),Map.of("progressPercent",30),token(1,"MEMBER"),"OTHER_CLAN").statusCode()).isEqualTo(403);
        jdbc.update("UPDATE events SET status='Closed' WHERE event_id=?",event);
        for(String action:List.of("accept","complete"))assertThat(send("POST",path(id,action),null,1,"MEMBER").statusCode()).isEqualTo(400);
        assertThat(send("POST",path(id,"reject"),Map.of("reason","Cannot"),1,"MEMBER").statusCode()).isEqualTo(400);
        assertThat(send("POST",path(id,"progress"),Map.of("progressPercent",30),1,"MEMBER").statusCode()).isEqualTo(400);
        assertThat(task(id,1,"MEMBER").path("canRespond").asBoolean()).isFalse();
    }
    @Test void completionStopsBlockedWarning() throws Exception {
        String id=create(people[1],null).path("taskId").asText();
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        var started=new java.util.concurrent.CountDownLatch(1);
        var pending=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<Boolean>>();
        com.familyfund.core.tenant.TenantContext.setClanId(clan);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
              new com.familyfund.core.security.JwtPrincipal(ids[1],people[1],clan),null,
              List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MEMBER"))));
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                taskRows.findByIdForUpdate(id).orElseThrow();
                pending.set(pool.submit(() -> {started.countDown();return warnings.issueProgressWarning(id,Instant.now());}));
                try {
                    assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    Thread.sleep(100);
                } catch(InterruptedException ex) {Thread.currentThread().interrupt();throw new IllegalStateException(ex);}
                assertThat(pending.get().isDone()).isFalse();
                service.completeTask(event,id);
            });
            assertThat(pending.get().get(10,java.util.concurrent.TimeUnit.SECONDS)).isFalse();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_progress_alerts WHERE task_id=?",Integer.class,id)).isZero();
        } finally {
            com.familyfund.core.tenant.TenantContext.clear();org.springframework.security.core.context.SecurityContextHolder.clearContext();
            pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);
        }
    }
    @Test void rollbackDoesNotNotify() {
        com.familyfund.core.tenant.TenantContext.setClanId(clan);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
              new com.familyfund.core.security.JwtPrincipal(ids[0],people[0],clan),null,
              List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CLAN_HEAD"))));
        String[] id={null};
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                id[0]=service.createTask(event,new com.familyfund.event.internal.dto.request.CreateTaskRequest(
                    "Rolled back",null,java.math.BigDecimal.ZERO,Instant.now().plusSeconds(3600),null,people[1])).taskId();
                tx.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("SELECT count(*) FROM event_tasks WHERE task_id=?",Integer.class,id[0])).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE reference_id=?",Integer.class,id[0])).isZero();
        } finally {com.familyfund.core.tenant.TenantContext.clear();org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }

    @Test void standaloneAdminManagesTasksButCannotAnswerForAssignee() throws Exception {
        String admin = "F03G" + suffix;
        accounts.save(UserAccount.builder().accountId(admin).phoneNumber(phone(9))
                .passwordHash("synthetic-not-login").accountStatus(AccountStatus.Active).build());
        roles.save(new AccountRole(new AccountRoleId(admin, "ROLE_ADMIN"), Instant.now()));
        String token = tokens.generateAccessToken(admin, null, null, "Synthetic admin", Set.of("ROLE_ADMIN"));
        String base = "events/" + event + "/tasks";
        var payload = Map.of("taskName", "Synthetic admin task", "details", "Synthetic",
                "deadline", Instant.now().plusSeconds(3600).toString(), "advanceBudget", 10000,
                "assignedMemberId", people[1]);
        String id = data(send("POST", base, payload, token, clan), 201).path("taskId").asText();
        assertThat(data(send("GET", base, null, token, clan), 200).size()).isOne();
        var detail = data(send("GET", base + "/" + id, null, token, clan), 200);
        assertThat(detail.path("taskId").asText()).isEqualTo(id);
        assertThat(detail.path("canRespond").asBoolean()).isFalse();
        assertThat(send("POST", path(id, "accept"), null, token, clan).statusCode()).isEqualTo(403);
        String second = "F03Z" + suffix;
        clans.save(Clan.builder().clanId(second).clanName("Other synthetic clan").build());
        assertThat(send("GET", base + "/" + id, null, token, second).statusCode()).isEqualTo(404);
    }
}
