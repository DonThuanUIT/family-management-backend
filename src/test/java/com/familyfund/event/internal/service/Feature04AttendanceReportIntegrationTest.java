package com.familyfund.event.internal.service;

import com.familyfund.core.security.JwtPrincipal;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.*;
import com.familyfund.event.internal.dto.request.*;
import com.familyfund.event.internal.dto.response.*;
import com.familyfund.event.internal.entity.*;
import com.familyfund.event.internal.repository.*;
import com.familyfund.genealogy.internal.entity.*;
import com.familyfund.genealogy.internal.repository.*;
import com.familyfund.identity.internal.entity.*;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Real migrated PostgreSQL, real transactions and concurrent service callers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@Tag("integration")
class Feature04AttendanceReportIntegrationTest {
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired com.familyfund.core.security.JwtTokenProvider tokens;
    @Autowired com.familyfund.identity.internal.repository.AccountRoleRepository roles;
    @Autowired EventService eventService;
    @Autowired RegistrationService service;
    @Autowired EventRepository events;
    @Autowired FamilyRegistrationRepository registrations;
    @Autowired ClanRepository clans;
    @Autowired FamilyBranchRepository branches;
    @Autowired MemberRepository members;
    @Autowired UserAccountRepository accounts;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EventLogisticsExportService exporter;
    String clan, event, branch, account;
    String[] people;

    @BeforeEach void seed() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        clan = "F04C" + suffix; event = "F04E" + suffix; branch = "F04B" + suffix;
        account = "F04A" + suffix;
        people = new String[]{"F04M0"+suffix, "F04M1"+suffix, "F04M2"+suffix};
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            clans.save(Clan.builder().clanId(clan).clanName("Feature 04 synthetic clan").build());
            FamilyBranch root = branches.save(FamilyBranch.builder().branchId(branch).clanId(clan)
                    .branchName("Synthetic branch").generationLevel(1).build());
            for (String id : people) members.save(Member.builder().memberId(id).branch(root)
                    .fullName(id).gender("Other").generation(1).status("Living").build());
            accounts.save(UserAccount.builder().accountId(account).memberId(people[0])
                    .phoneNumber(suffix).passwordHash("synthetic-not-a-login-hash")
                    .accountStatus(AccountStatus.Active).build());
            roles.save(new AccountRole(new AccountRoleId(account, "ROLE_CLAN_HEAD"), Instant.now()));
            events.save(Event.builder().eventId(event).clanId(clan).eventName("Feature 04 test")
                    .eventDatetime(Instant.now().plusSeconds(86400)).location("Synthetic venue")
                    .createdBy(account).status(EventStatus.RegistrationOpen).maxCapacity(5)
                    .registrationDeadline(Instant.now().plusSeconds(3600)).build());
        });
        caller(0);
    }
    @AfterEach void clear() { TenantContext.clear(); SecurityContextHolder.clearContext(); }
    void caller(int index) {
        TenantContext.setClanId(clan);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(account, people[index], clan), null,
                List.of(new SimpleGrantedAuthority("ROLE_MEMBER"))));
    }
    RegisterAttendeesRequest request(int count, List<String> attendees) {
        return new RegisterAttendeesRequest(null, count, 1, count-1, "Synthetic meals", "Xe dua don: 2", attendees);
    }
    RegistrationResponse register(int count) { return service.registerAttendees(event, request(count, List.of())); }
    UpdateRegistrationRequest update(int count) {
        return new UpdateRegistrationRequest(count, 1, count-1, "Updated meals", "Xe dua don: 1");
    }
    void configure(Instant deadline, EventStatus status) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Event value=events.findById(event).orElseThrow(); value.setRegistrationDeadline(deadline);
            value.setStatus(status); events.save(value);
        });
    }
    @Autowired EventPersonnelRepository personnel;
    java.net.http.HttpResponse<byte[]> get(String suffix, String role, String tenant) throws Exception {
        String token=tokens.generateAccessToken(account,clan,people[0],"Synthetic member",Set.of(role));
        var req=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+
            "/api/v1/events/"+event+"/registration-summary"+suffix))
            .header("Authorization","Bearer "+token).header("X-Clan-Id",tenant).GET().build();
        return java.net.http.HttpClient.newHttpClient().send(req,java.net.http.HttpResponse.BodyHandlers.ofByteArray());
    }
    void assertTotals(EventLogisticsSummaryResponse summary, long households, long peopleCount) {
        assertThat(summary.totalRegistrations()).isEqualTo(households);
        assertThat(summary.totalAttendees()).isEqualTo(peopleCount);
        assertThat(summary.registrations()).hasSize((int)households);
        assertThat(summary.registrations().stream().mapToLong(EventLogisticsSummaryResponse.HouseholdLogisticsItem::totalAttendees).sum()).isEqualTo(peopleCount);
        assertThat(summary.registrations().stream().mapToLong(EventLogisticsSummaryResponse.HouseholdLogisticsItem::savoryMeals).sum()).isEqualTo(summary.totalSavoryMeals());
        assertThat(summary.registrations().stream().mapToLong(EventLogisticsSummaryResponse.HouseholdLogisticsItem::vegetarianMeals).sum()).isEqualTo(summary.totalVegetarianMeals());
        assertThat(summary.registrations().stream().mapToLong(EventLogisticsSummaryResponse.HouseholdLogisticsItem::shuttleSeats).sum()).isEqualTo(summary.totalShuttleSeats());
        for(var item:summary.registrations()) assertThat(item.attendingMembers().size()+item.unnamedAttendees()).isEqualTo(item.totalAttendees());
    }
    @Test void emptyReportAndExports() throws Exception {
        var summary=service.getEventLogisticsSummary(event,null); assertTotals(summary,0,0);
        try(var wb=new XSSFWorkbook(new ByteArrayInputStream(exporter.exportLogisticsReport(summary,"xlsx")))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(1).getNumericCellValue()).isZero();
        }
        assertThat(new String(exporter.exportLogisticsReport(summary,"csv"),java.nio.charset.StandardCharsets.UTF_8)).contains("TỔNG CỘNG (0 hộ)");
        assertThat(get("","ROLE_CLAN_HEAD",clan).statusCode()).isEqualTo(200);
    }
    @Test void multiBranchPeopleAndHouseholdsStayConsistentThroughLifecycle() throws Exception {
        String otherBranch=branch+"X";
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var b=branches.save(FamilyBranch.builder().branchId(otherBranch).clanId(clan).branchName("Other branch").generationLevel(1).build());
            var member=members.findById(people[2]).orElseThrow(); member.setBranch(b); members.save(member);
        });
        var first=service.registerAttendees(event,request(3,List.of(people[0],people[1],people[1])));
        caller(2); var second=service.registerAttendees(event,request(2,List.of(people[2])));
        var summary=service.getEventLogisticsSummary(event,null); assertTotals(summary,2,5);
        var row=summary.registrations().stream().filter(r->r.registrationId().equals(first.registrationId())).findFirst().orElseThrow();
        assertThat(row.attendingMembers()).extracting(EventLogisticsSummaryResponse.AttendeeLogisticsItem::memberId).containsExactly(people[0],people[1]);
        assertThat(row.unnamedAttendees()).isEqualTo(1);
        var filtered=service.getEventLogisticsSummary(event," "+branch+" "); assertTotals(filtered,1,3);
        try(var wb=new XSSFWorkbook(new ByteArrayInputStream(exporter.exportLogisticsReport(filtered,"xlsx")))) {
            var sheet=wb.getSheetAt(0);
            assertThat(sheet.getRow(7).getCell(11).getStringCellValue()).contains(people[0],people[1]).doesNotContain(people[2]);
            assertThat(sheet.getRow(7).getCell(12).getNumericCellValue()).isEqualTo(1);
            assertThat(sheet.getRow(8).getCell(4).getNumericCellValue()).isEqualTo(3);
        }
        String csv=new String(exporter.exportLogisticsReport(filtered,"csv"),java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains(people[0],people[1],"TỔNG CỘNG (1 hộ)").doesNotContain(people[2]);
        caller(0); service.updateRegistration(first.registrationId(),update(2)); assertTotals(service.getEventLogisticsSummary(event,null),2,4);
        service.cancelRegistration(first.registrationId()); assertTotals(service.getEventLogisticsSummary(event,null),1,2);
        var again=service.registerAttendees(event,request(3,List.of(people[1])));
        assertThat(again.registrationId()).isEqualTo(first.registrationId()); assertTotals(service.getEventLogisticsSummary(event,null),2,5);
        var newRow=service.getEventLogisticsSummary(event,branch).registrations().getFirst();
        assertThat(newRow.attendingMembers()).extracting(EventLogisticsSummaryResponse.AttendeeLogisticsItem::memberId).containsExactly(people[1]);
        assertThat(newRow.unnamedAttendees()).isEqualTo(2);
    }
    @Test void pendingProposalAndClosedReport() {
        var first=register(3);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var reg=registrations.findById(first.registrationId()).orElseThrow(); reg.setStatus(RegistrationStatus.PendingModification);
            reg.setProposedTotalAttendees(5); registrations.save(reg);
        });
        assertTotals(service.getEventLogisticsSummary(event,null),1,3);
        configure(Instant.now().minusSeconds(1),EventStatus.Closed);
        assertTotals(service.getEventLogisticsSummary(event,branch),1,3);
    }
    @Test void httpPermissionsTenantPrivacyAndExport() throws Exception {
        service.registerAttendees(event,request(2,List.of(people[1])));
        roles.deleteById(new AccountRoleId(account,"ROLE_CLAN_HEAD"));
        roles.save(new AccountRole(new AccountRoleId(account,"ROLE_MEMBER"),Instant.now()));
        assertThat(get("","ROLE_MEMBER",clan).statusCode()).isEqualTo(403);
        personnel.save(EventPersonnel.builder().eventId(event).memberId(people[0]).eventRole(EventRole.OrganizerMember).build());
        var response=get("","ROLE_MEMBER",clan); assertThat(response.statusCode()).isEqualTo(200);
        String json=new String(response.body(),java.nio.charset.StandardCharsets.UTF_8);
        assertThat(json).contains(people[1],"attendingMembers","unnamedAttendees").doesNotContain("phoneNumber","email","dateOfBirth","isCheckedIn");
        assertThat(get("/export?format=xlsx","ROLE_MEMBER",clan).statusCode()).isEqualTo(200);
        assertThat(get("/export?format=csv&branchId="+branch,"ROLE_MEMBER",clan).statusCode()).isEqualTo(200);
        assertThat(get("/export?format=docx","ROLE_MEMBER",clan).statusCode()).isEqualTo(400);
        assertThat(get("?branchId=UNKNOWN","ROLE_MEMBER",clan).statusCode()).isEqualTo(404);
        assertThat(get("","ROLE_CLAN_HEAD","OTHER_CLAN").statusCode()).isIn(403,404);
        var another=events.save(Event.builder().eventId(event+"X").clanId(clan).eventName("Other event")
            .eventDatetime(Instant.now()).location("Synthetic venue").createdBy(account).status(EventStatus.RegistrationOpen).build());
        assertTotals(service.getEventLogisticsSummary(another.getEventId(),null),0,0);
    }
    @Test void reportFrameworkPdf() throws Exception {
        caller(0);
        service.registerAttendees(event,request(2,List.of(people[1])));
        var response=get("/export?format=pdf&branchId="+branch,"ROLE_CLAN_HEAD",clan);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).contains("application/pdf");
        try(var reader=new com.lowagie.text.pdf.PdfReader(response.body())) {
            var extractor=new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            StringBuilder content=new StringBuilder();
            for(int page=1;page<=reader.getNumberOfPages();page++)content.append(extractor.getTextFromPage(page));
            String text=content.toString();
            assertThat(text).contains("TỔNG CỘNG","Synthetic branch",people[0],people[1],"tổng người: 2");
            assertThat(text).doesNotContain("phoneNumber","dateOfBirth","email");
        }
        assertThat(get("/export?format=pdf","ROLE_MEMBER", "WRONG_CLAN").statusCode()).isEqualTo(403);
    }

}
