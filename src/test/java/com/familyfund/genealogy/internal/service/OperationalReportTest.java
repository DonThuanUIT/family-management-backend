package com.familyfund.genealogy.internal.service;

import com.familyfund.core.security.*;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.internal.entity.*;
import com.familyfund.genealogy.internal.repository.*;
import com.familyfund.identity.internal.entity.*;
import com.familyfund.identity.internal.repository.*;
import com.familyfund.event.api.dto.*;
import com.familyfund.event.internal.entity.*;
import com.familyfund.event.internal.repository.*;
import com.familyfund.event.internal.service.TaskProgressReportService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.io.*;
import java.time.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="server.address=127.0.0.1")
@Tag("integration")
class OperationalReportTest {
 @LocalServerPort int port;
 @Autowired GenealogyReportService service;
 @Autowired TaskProgressReportService progress;
 @Autowired ClanRepository clans;
 @Autowired FamilyBranchRepository branches;
 @Autowired MemberRepository members;
 @Autowired UserAccountRepository accounts;
 @Autowired AccountRoleRepository roles;
 @Autowired EventRepository events;
 @Autowired EventTaskRepository tasks;
 @Autowired EventPersonnelRepository personnel;
 @Autowired PlatformTransactionManager transactions;
 @Autowired JwtTokenProvider tokens;
 String clan,root,child,other,event,suffix;
 String[] people,ids;
 Instant deadline;
 @BeforeEach void seed(){
  suffix=UUID.randomUUID().toString().replace("-","").substring(0,8);
  clan="R6C"+suffix;root="R6R"+suffix;child="R6S"+suffix;other="R6O"+suffix;event="R6E"+suffix;
  people=new String[5];ids=new String[5];deadline=Instant.now().minusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  new TransactionTemplate(transactions).executeWithoutResult(tx->{
   clans.save(Clan.builder().clanId(clan).clanName("Synthetic reports").build());
   var a=branches.save(FamilyBranch.builder().branchId(root).clanId(clan).branchName("Nhánh gốc").generationLevel(1).build());
   var b=branches.save(FamilyBranch.builder().branchId(child).clanId(clan).branchName("Nhánh con").generationLevel(2).parentBranch(a).build());
   var c=branches.save(FamilyBranch.builder().branchId(other).clanId(clan).branchName("Nhánh ngoài").generationLevel(1).build());
   for(int i=0;i<5;i++){
    people[i]="R6M"+i+suffix;ids[i]="R6A"+i+suffix;
    members.save(Member.builder().memberId(people[i]).fullName("Thành viên "+i+suffix).branch(i==3?c:i==4?b:a).gender("Other").generation(i==4?3:2)
      .dateOfBirth(LocalDate.of(1970,1,1)).status(i==4?"Deceased":"Living").phoneNumber("private-phone").email("private@example.invalid").build());
    accounts.save(UserAccount.builder().accountId(ids[i]).memberId(people[i]).phoneNumber(suffix+i).passwordHash("synthetic").accountStatus(AccountStatus.Active).build());
    roles.save(new AccountRole(new AccountRoleId(ids[i],role(i)),Instant.now()));
   }
   a.setRepresentative(members.findById(people[1]).orElseThrow());branches.save(a);
   events.save(Event.builder().eventId(event).clanId(clan).eventName("Sự kiện thử nghiệm").eventDatetime(Instant.now().plusSeconds(86400)).location("Synthetic").createdBy(ids[0]).status(EventStatus.RegistrationOpen).build());
   personnel.save(EventPersonnel.builder().eventId(event).memberId(people[2]).eventRole(EventRole.OrganizerMember).build());
   addTask("A",TaskStatus.Unassigned,null,null,0,null);
   addTask("B",TaskStatus.InProgress,child,null,40,null);
   addTask("C",TaskStatus.Completed,null,people[4],100,deadline.plusSeconds(3600));
   addTask("D",TaskStatus.Completed,root,null,100,null);
   addTask("E",TaskStatus.InProgress,other,people[3],20,null);
  });caller(0);
 }
 void addTask(String key,TaskStatus status,String branch,String person,int percent,Instant completed){
  tasks.save(EventTask.builder().taskId("R6T"+key+suffix).eventId(event).taskName("Synthetic task "+key).createdBy(ids[0]).deadline(deadline).status(status)
   .assignedBranchId(branch).assignedMemberId(person).progressPercent(percent).progressNote("Synthetic note").completedAt(completed).build());
 }
 String role(int i){return i==0?"ROLE_CLAN_HEAD":i==1?"ROLE_BRANCH_HEAD":"ROLE_MEMBER";}
 void caller(int i){TenantContext.setClanId(clan);SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new JwtPrincipal(ids[i],people[i],clan),null,List.of(new SimpleGrantedAuthority(role(i)))));}
 @AfterEach void clear(){TenantContext.clear();SecurityContextHolder.clearContext();}
 HttpResponse<byte[]> get(String path,int i,String tenant)throws Exception{
  String token=tokens.generateAccessToken(ids[i],clan,people[i],"Synthetic",Set.of(role(i)));
  return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/reports/"+path)).header("Authorization","Bearer "+token).header("X-Clan-Id",tenant).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
 }
 @Test void treeHierarchyAndScope(){
  caller(3);var r=service.tree(null);assertThat(r.total()).isEqualTo(5);assertThat(r.branches()).hasSize(2);
  var sub=service.tree(root);assertThat(sub.total()).isEqualTo(4);assertThat(sub.branches()).hasSize(1);assertThat(sub.branches().getFirst().children().getFirst().branchId()).isEqualTo(child);
  assertThat(sub.branches().getFirst().children().getFirst().members().getFirst().generation()).isEqualTo(3);
 }
 @Test void groupingTotalsAndPrivacy()throws Exception{
  var r=service.memberList(null,"generation");assertThat(r.groups()).hasSize(2);assertThat(r.groups().stream().mapToInt(g->g.total()).sum()).isEqualTo(5);assertThat(r.living()).isEqualTo(4);assertThat(r.deceased()).isEqualTo(1);
  var grouped=service.memberList(null,"branch");assertThat(grouped.groups()).hasSize(3);
  String json=new String(get("members",0,clan).body(),StandardCharsets.UTF_8);assertThat(json).doesNotContain("phoneNumber","dateOfBirth","email","private-phone","private@example.invalid");
 }
 @Test void closingEventRemovesOnlyOrganizerAccessToMemberReports() throws Exception {
  personnel.save(EventPersonnel.builder().eventId(event).memberId(people[1]).eventRole(EventRole.HeadOfOrganizer).build());
  caller(1);
  assertThat(service.memberList(null, "branch").total()).isEqualTo(5);
  assertThat(get("members", 2, clan).statusCode()).isEqualTo(200);
  new TransactionTemplate(transactions).executeWithoutResult(tx -> {
   var closing = events.findById(event).orElseThrow();
   closing.setStatus(EventStatus.Closed);
   events.save(closing);
  });
  assertThat(get("members", 2, clan).statusCode()).isEqualTo(403);
  assertThat(get("members/export?format=csv", 2, clan).statusCode()).isEqualTo(403);
  assertThat(service.memberList(null, "branch").total()).isEqualTo(4);
  assertThat(get("members", 0, clan).statusCode()).isEqualTo(200);
  String open = "R6N" + suffix;
  events.save(Event.builder().eventId(open).clanId(clan).eventName("Active event")
          .eventDatetime(Instant.now().plusSeconds(86400)).location("Synthetic")
          .createdBy(ids[0]).status(EventStatus.RegistrationOpen).build());
  personnel.save(EventPersonnel.builder().eventId(open).memberId(people[2]).eventRole(EventRole.OrganizerMember).build());
  assertThat(get("members", 2, clan).statusCode()).isEqualTo(200);
 }

 @Test void branchAndOrganizerPermissions()throws Exception{
  caller(1);assertThat(service.memberList(null,"branch").total()).isEqualTo(4);
  assertThatThrownBy(()->service.memberList(other,"branch")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  caller(2);assertThat(service.memberList(null,"branch").total()).isEqualTo(5);
  caller(3);assertThatThrownBy(()->service.memberList(null,"branch")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  assertThat(get("members",3,clan).statusCode()).isEqualTo(403);assertThat(get("members/export",3,clan).statusCode()).isEqualTo(403);
 }
 @Test void taskTotalsDelayAndLegacy(){
  caller(2);var r=progress.report(event,null);assertThat(r.total()).isEqualTo(5);assertThat(r.completed()).isEqualTo(2);assertThat(r.overdue()).isEqualTo(3);assertThat(r.averageProgress()).isEqualTo(52.0);
  var done=r.tasks().stream().filter(t->t.taskName().endsWith("C")).findFirst().orElseThrow();assertThat(done.delayMinutes()).isEqualTo(60L);assertThat(done.completedAt()).isEqualTo(deadline.plusSeconds(3600));
  var legacy=r.tasks().stream().filter(t->t.taskName().endsWith("D")).findFirst().orElseThrow();assertThat(legacy.completedAt()).isNull();assertThat(legacy.delayMinutes()).isNull();
  assertThat(progress.report(event,"Completed").total()).isEqualTo(2);
  assertThat(progress.report(event,"Overdue").total()).isEqualTo(3);
 }
 @Test void taskBranchAndTenant()throws Exception{
  caller(1);assertThat(progress.report(event,null).tasks()).extracting(t->t.taskName()).containsExactlyInAnyOrder("Synthetic task B","Synthetic task C","Synthetic task D");
  caller(3);assertThatThrownBy(()->progress.report(event,null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
  assertThat(get("task-progress?eventId="+event,0,"WRONG_CLAN").statusCode()).isEqualTo(403);
  assertThat(get("genealogy",0,"WRONG_CLAN").statusCode()).isEqualTo(403);
  assertThat(get("task-progress/export?eventId="+event,3,clan).statusCode()).isEqualTo(403);
 }
 static java.util.stream.Stream<Arguments> exportCases(){
  String font=java.util.stream.Stream.of("C:/Windows/Fonts/arial.ttf","C:/Windows/Fonts/times.ttf","/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf","/usr/share/fonts/TTF/DejaVuSans.ttf","/Library/Fonts/Arial.ttf")
   .filter(path->new File(path).exists()).findFirst().orElse("Helvetica-CP1252-fallback");
  return java.util.stream.Stream.of("genealogy","members","task-progress").flatMap(kind->java.util.stream.Stream.of("xlsx","csv","pdf").map(format->Arguments.of(kind,format,font)));
 }
 @ParameterizedTest(name="{0}/{1} [font={2}]")
 @MethodSource("exportCases")
 void actualExportFormats(String kind,String format,String font)throws Exception{
   var response=get(kind+"/export?eventId="+event+"&format="+format,0,clan);assertThat(response.statusCode()).isEqualTo(200);byte[] bytes=response.body();
   assertThat(response.headers().firstValue("Content-Type").orElseThrow()).contains(format.equals("xlsx")?"spreadsheet":format.equals("pdf")?"pdf":"csv");
   String text;
   if(format.equals("xlsx")){try(var wb=new XSSFWorkbook(new ByteArrayInputStream(bytes))){var out=new StringBuilder();for(var sheet:wb)for(var row:sheet)for(var cell:row)out.append(cell.toString()).append(' ');text=out.toString();}}
   else if(format.equals("pdf")){try(var reader=new PdfReader(bytes)){var out=new StringBuilder();var extractor=new PdfTextExtractor(reader);for(int p=1;p<=reader.getNumberOfPages();p++)out.append(extractor.getTextFromPage(p));text=out.toString();}}
   else text=new String(bytes,StandardCharsets.UTF_8);
   assertThat(text).doesNotContain("private-phone","private@example.invalid");
   if(kind.equals("task-progress")) {
    assertThat(text).contains("Synthetic task C");
    assertThat(text).contains("Chưa xác định");
    assertThat(text).contains("60");
   } else {
    assertThat(text).contains("Nhánh con");
    assertThat(text).contains(people[4]);
    assertThat(text).contains("Đã mất");
   }
 }
 @Test void onTimeCompletionAndFutureWork(){
  new TransactionTemplate(transactions).executeWithoutResult(tx->{
   var done=tasks.findById("R6TC"+suffix).orElseThrow();done.setCompletedAt(deadline.minusSeconds(60));tasks.save(done);
   var future=tasks.findById("R6TB"+suffix).orElseThrow();future.setDeadline(Instant.now().plusSeconds(3600));tasks.save(future);
  });
  var r=progress.report(event,null);
  assertThat(r.tasks().stream().filter(t->t.taskName().endsWith("C")).findFirst().orElseThrow().delayMinutes()).isZero();
  var future=r.tasks().stream().filter(t->t.taskName().endsWith("B")).findFirst().orElseThrow();assertThat(future.delayMinutes()).isZero();assertThat(future.status()).isEqualTo("InProgress");
 }
 @Test void invalidFiltersAndForeignScope()throws Exception{
  assertThat(get("members?groupBy=bad",0,clan).statusCode()).isEqualTo(400);
  assertThat(get("genealogy?branchId=FOREIGN",0,clan).statusCode()).isEqualTo(404);
  assertThat(get("task-progress?eventId="+event+"&status=bad",0,clan).statusCode()).isEqualTo(400);
  assertThat(get("task-progress?eventId=FOREIGN",0,clan).statusCode()).isEqualTo(404);
  assertThat(get("genealogy/export?format=bad",0,clan).statusCode()).isEqualTo(400);
 }
 @Test void emptyReports(){
  new TransactionTemplate(transactions).executeWithoutResult(tx->{tasks.deleteAll(tasks.findAllByEvent_EventIdAndEvent_ClanIdOrderByDeadlineAsc(event,clan));});
  var empty=progress.report(event,null);assertThat(empty.total()).isZero();assertThat(empty.averageProgress()).isNull();
  String b="R6Z"+suffix;branches.save(FamilyBranch.builder().branchId(b).clanId(clan).branchName("Empty").generationLevel(1).build());
  assertThat(service.tree(b).total()).isZero();assertThat(service.memberList(b,"branch").groups()).isEmpty();
 }
}
