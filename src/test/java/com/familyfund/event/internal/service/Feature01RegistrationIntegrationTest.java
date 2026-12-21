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
class Feature01RegistrationIntegrationTest {
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired com.familyfund.core.security.JwtTokenProvider tokens;
    @Autowired com.familyfund.identity.internal.repository.AccountRoleRepository roles;
    @Autowired EventService eventService;
    @Autowired RegistrationService service;
    @Autowired EventPersonnelRepository personnel;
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
        clan = "F01C" + suffix; event = "F01E" + suffix; branch = "F01B" + suffix;
        account = "F01A" + suffix;
        people = new String[]{"F01M0"+suffix, "F01M1"+suffix, "F01M2"+suffix};
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            clans.save(Clan.builder().clanId(clan).clanName("Feature 01 synthetic clan").build());
            FamilyBranch root = branches.save(FamilyBranch.builder().branchId(branch).clanId(clan)
                    .branchName("Synthetic branch").generationLevel(1).build());
            for (String id : people) members.save(Member.builder().memberId(id).branch(root)
                    .fullName(id).gender("Other").generation(1).status("Living").build());
            accounts.save(UserAccount.builder().accountId(account).memberId(people[0])
                    .phoneNumber(suffix).passwordHash("synthetic-not-a-login-hash")
                    .accountStatus(AccountStatus.Active).build());
            roles.save(new AccountRole(new AccountRoleId(account, "ROLE_CLAN_HEAD"), Instant.now()));
            events.save(Event.builder().eventId(event).clanId(clan).eventName("Feature 01 test")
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
    @Test void registerEditCancelReactivateAndExportMatchPersistedData() throws Exception {
        RegistrationResponse first = service.registerAttendees(event, request(3, List.of(people[0], people[1])));
        assertThat(service.getEventLogisticsSummary(event, null).totalAttendees()).isEqualTo(3);
        service.updateRegistration(first.registrationId(), update(2));
        assertThat(service.getEventLogisticsSummary(event, null).totalAttendees()).isEqualTo(2);
        service.cancelRegistration(first.registrationId());
        assertThat(service.getEventLogisticsSummary(event, null).totalRegistrations()).isZero();
        RegistrationResponse again=service.registerAttendees(event, request(4, List.of(people[2])));
        assertThat(again.registrationId()).isEqualTo(first.registrationId());
        assertThat(service.getMyRegistration(event).attendingMembers()).extracting(RegistrationMemberDetailResponse::memberId).containsExactly(people[2]);
        assertThat(registrations.countByEvent_EventIdAndEvent_ClanId(event, clan)).isEqualTo(1);
        EventLogisticsSummaryResponse summary=service.getEventLogisticsSummary(event, branch);
        assertThat(summary.totalAttendees()).isEqualTo(4);
        assertThat(summary.totalVegetarianMeals()).isEqualTo(1);
        assertThat(summary.totalSavoryMeals()).isEqualTo(3);
        String csv=new String(exporter.exportLogisticsReport(summary,"csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains(first.registrationId(),people[0]);
        try (var workbook=new XSSFWorkbook(new ByteArrayInputStream(exporter.exportLogisticsReport(summary,"xlsx")))) {
            assertThat(workbook.getSheetAt(0).getRow(4).getCell(1).getNumericCellValue()).isEqualTo(4);
        }
    }
    @Test void fullCapacityStillAllowsReductionAndCancellationThenReopensPlaces() {
        RegistrationResponse first=register(5);
        caller(1); assertThatThrownBy(() -> register(1)).hasMessageContaining("sức chứa");
        caller(0); service.updateRegistration(first.registrationId(), update(3));
        caller(1); RegistrationResponse second=register(2);
        service.cancelRegistration(second.registrationId());
        caller(2); register(2);
        assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isEqualTo(5);
    }
    @Test void deadlineAndManualCloseRejectEveryDirectMutation() {
        RegistrationResponse first=register(2);
        configure(Instant.now().minusSeconds(1),EventStatus.RegistrationOpen);
        assertThatThrownBy(() -> register(1)).hasMessageContaining("hết hạn");
        assertThatThrownBy(() -> service.updateRegistration(first.registrationId(),update(3))).hasMessageContaining("hết hạn");
        assertThatThrownBy(() -> service.cancelRegistration(first.registrationId())).hasMessageContaining("hết hạn");
        configure(Instant.now().plusSeconds(3600),EventStatus.RegistrationClosed);
        assertThatThrownBy(() -> service.updateRegistration(first.registrationId(),update(3))).hasMessageContaining("chốt");
    }
    private void createMemberAccounts() {
        for (int i = 1; i <= 2; i++) {
            accounts.save(UserAccount.builder().accountId(account + i).memberId(people[i])
                    .phoneNumber(account.substring(4) + i).passwordHash("synthetic-not-a-login-hash")
                    .accountStatus(AccountStatus.Active).build());
            roles.save(new AccountRole(new AccountRoleId(account + i, "ROLE_MEMBER"), Instant.now()));
        }
    }

    private java.net.http.HttpResponse<String> postRequest(String id, String action, String body, int index)
            throws Exception {
        String role = index == 0 ? "ROLE_CLAN_HEAD" : "ROLE_MEMBER";
        String token = tokens.generateAccessToken(index == 0 ? account : account + index,
                clan, people[index], "Synthetic actor", Set.of(role));
        var url = java.net.URI.create("http://127.0.0.1:" + port + "/api/v1/events/" + event
                + "/registrations/" + id + "/" + action);
        var httpRequest = java.net.http.HttpRequest.newBuilder(url).timeout(java.time.Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token).header("X-Clan-Id", clan)
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
        return java.net.http.HttpClient.newHttpClient().send(httpRequest, java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test void lateRequestsKeepOwnershipCapacityAndReviewGuards() throws Exception {
        createMemberAccounts();
        caller(1);
        String id = register(2).registrationId();
        configure(Instant.now().minusSeconds(5), EventStatus.RegistrationOpen);
        String modify = """
                {"proposedTotalAttendees":3,"proposedVegetarianMeals":1,"modificationReason":"Change"}
                """;
        String cancel = """
                {"cancellationReason":"Cancel"}
                """;
        String approve = """
                {"approved":true}
                """;
        String reject = """
                {"approved":false,"rejectionReason":"Full"}
                """;
        assertThat(postRequest(id, "request-modification", modify, 2).statusCode()).isEqualTo(403);
        var submitted = postRequest(id, "request-modification", modify, 1);
        assertThat(submitted.statusCode()).isEqualTo(200);
        assertThat(submitted.body()).contains("PendingModification");
        assertThat(postRequest(id, "request-cancellation", cancel, 1).statusCode()).isEqualTo(400);
        personnel.save(EventPersonnel.builder().eventId(event).memberId(people[2])
                .eventRole(EventRole.OrganizerMember).isReadOnly(false).build());
        assertThat(postRequest(id, "review", approve, 2).statusCode()).isEqualTo(403);
        assertThat(postRequest(id, "review", approve, 0).statusCode()).isEqualTo(200);
        assertThat(postRequest(id, "review", approve, 0).statusCode()).isEqualTo(400);
        configure(Instant.now().plusSeconds(60), EventStatus.RegistrationClosed);
        assertThat(postRequest(id, "request-modification", modify.replace("3", "6"), 1).statusCode()).isEqualTo(200);
        assertThat(postRequest(id, "review", approve, 0).statusCode()).isEqualTo(400);
        assertThat(postRequest(id, "review", reject, 0).statusCode()).isEqualTo(200);
        assertThat(service.getMyRegistration(event).totalAttendees()).isEqualTo(3);
        assertThat(postRequest(id, "request-cancellation", cancel, 1).statusCode()).isEqualTo(200);
        for (EventStatus status : List.of(EventStatus.Ongoing, EventStatus.Ended, EventStatus.Closed)) {
            configure(null, status);
            assertThat(postRequest(id, "review", approve, 0).statusCode()).isEqualTo(400);
        }
        configure(null, EventStatus.RegistrationClosed);
        var result = postRequest(id, "review", approve, 0);
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.body()).contains("Cancelled");
    }

    private java.net.http.HttpResponse<String> readDetail(String registrationId, int index, String role)
            throws Exception {
        String accountId = index == 0 ? account : account + index;
        String token = tokens.generateAccessToken(accountId, clan, people[index], "Synthetic member", Set.of(role));
        var url = java.net.URI.create("http://127.0.0.1:" + port + "/api/v1/events/" + event
                + "/registrations/" + registrationId);
        var request = java.net.http.HttpRequest.newBuilder(url).timeout(java.time.Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token).header("X-Clan-Id", clan).GET().build();
        return java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test void registrationDetailRequiresHouseholdMembershipOrEventAccess() throws Exception {
        createMemberAccounts();
        caller(1);
        String id = service.registerAttendees(event, request(2, List.of(people[2]))).registrationId();
        assertThat(readDetail(id, 1, "ROLE_MEMBER").statusCode()).isEqualTo(200);
        assertThat(readDetail(id, 2, "ROLE_MEMBER").statusCode()).isEqualTo(200);
        assertThat(readDetail(id, 0, "ROLE_CLAN_HEAD").statusCode()).isEqualTo(200);
        caller(2);
        assertThatThrownBy(() -> service.cancelRegistration(id))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        String other = register(1).registrationId();
        var denied = readDetail(other, 1, "ROLE_MEMBER");
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(denied.body()).doesNotContain(other, people[2], "Synthetic meals", "attendingMembers");
        personnel.save(EventPersonnel.builder().eventId(event).memberId(people[1])
                .eventRole(EventRole.OrganizerMember).isReadOnly(true).build());
        assertThat(readDetail(other, 1, "ROLE_MEMBER").statusCode()).isEqualTo(200);
        assertThat(readDetail("UNKNOWN", 1, "ROLE_MEMBER").statusCode()).isEqualTo(404);
    }

    @Test void anotherHouseholdAndAnotherClanCannotMutateRegistration() {
        RegistrationResponse first=register(2); caller(1);
        assertThatThrownBy(() -> service.cancelRegistration(first.registrationId()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        TenantContext.setClanId("F01_OTHER_CLAN");
        assertThatThrownBy(() -> service.getRegistrationById(event, first.registrationId()))
                .isInstanceOf(com.familyfund.core.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.updateRegistration(first.registrationId(),update(3)))
                .isInstanceOf(com.familyfund.core.exception.ResourceNotFoundException.class);
    }
    @Test void duplicateAndOversizedUpdateLeaveTotalsUnchanged() {
        RegistrationResponse first=register(3);
        assertThatThrownBy(() -> register(1)).isInstanceOf(com.familyfund.core.exception.DuplicateResourceException.class);
        caller(1); register(2); caller(0);
        assertThatThrownBy(() -> service.updateRegistration(first.registrationId(),update(4))).hasMessageContaining("sức chứa");
        assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isEqualTo(5);
    }
    @Test void simultaneousCreatesCannotOversellLastPlaces() throws Exception {
        assertThat(race(() -> { caller(0); register(4); }, () -> { caller(1); register(4); })).isEqualTo(1);
        assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isEqualTo(4);
    }
    @Test void simultaneousUpdatesCannotOversellLastPlace() throws Exception {
        String a=register(2).registrationId(); caller(1); String b=register(2).registrationId();
        assertThat(race(() -> { caller(0); service.updateRegistration(a,update(3)); },
                () -> { caller(1); service.updateRegistration(b,update(3)); })).isEqualTo(1);
        assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isEqualTo(5);
    }
    @Test void capacityConfigurationCannotShrinkBelowPersistedAttendance() {
        register(3);
        Event current=events.findById(event).orElseThrow();
        UpdateEventRequest request=new UpdateEventRequest(current.getEventName(),current.getEventDatetime(),
                null,current.getLocation(),current.getEstimatedBudget(),null,current.getRegistrationDeadline(),2);
        assertThatThrownBy(() -> eventService.updateEvent(event,request)).hasMessageContaining("Sức chứa");
        assertThat(events.findById(event).orElseThrow().getMaxCapacity()).isEqualTo(5);
    }

    @Test void realHttpAndLocalFlutterRepositoryWorkflow() throws Exception {
        String token=tokens.generateAccessToken(account,clan,people[0],"Synthetic member",Set.of("ROLE_CLAN_HEAD"));
        String base="http://127.0.0.1:"+port+"/api/v1/";
        var client=java.net.http.HttpClient.newHttpClient();
        var create=java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+"events/"+event+"/registrations"))
                .header("Authorization","Bearer "+token).header("X-Clan-Id",clan)
                .header("Content-Type","application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"totalAttendees\":2,\"vegetarianMeals\":1,\"savoryMeals\":1}"))
                .build();
        var response=client.send(create,java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        var mapper=new tools.jackson.databind.ObjectMapper();
        String id=mapper.readTree(response.body()).get("data").get("registrationId").asString();
        var cancel=java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+"registrations/"+id))
                .header("Authorization","Bearer "+token).header("X-Clan-Id",clan).DELETE().build();
        assertThat(client.send(cancel,java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isZero();
        var frontend=java.nio.file.Path.of("..","family-management-frontend").toAbsolutePath().normalize();
        var flutter=java.nio.file.Path.of(System.getProperty("user.home"),"src","flutter","flutter","bin","flutter.bat");
        if (!java.nio.file.Files.isRegularFile(flutter) && System.getenv("SYSTEMROOT") != null) {
            flutter = java.nio.file.Path.of(System.getenv("SYSTEMROOT")).getRoot()
                    .resolve("src/flutter/bin/flutter.bat");
        }
        if (java.nio.file.Files.isRegularFile(flutter) && java.nio.file.Files.isRegularFile(
                frontend.resolve("test/features/event/feature01_registration_wire_test.dart"))) {
            // Optional local cross-repository execution; backend CI still runs the real HTTP assertions above.
            var process=new ProcessBuilder("cmd.exe","/d","/c",flutter.toString(),"test","--no-pub",
                    "test/features/event/feature01_registration_wire_test.dart","--reporter","expanded")
                    .directory(frontend.toFile()).redirectErrorStream(true);
            // Flutter's Windows launcher needs OS paths omitted by the isolated JVM environment.
            // Supply only these non-secret paths; never forward the database test credentials.
            process.environment().keySet().removeIf(key -> key.startsWith("FM_TEST_"));
            var systemRoot=java.nio.file.Path.of(System.getenv("SYSTEMROOT"));
            var systemDrive=systemRoot.getRoot();
            process.environment().put("ProgramFiles(x86)",systemDrive.resolve("Program Files (x86)").toString());
            process.environment().put("ProgramFiles",systemDrive.resolve("Program Files").toString());
            process.environment().put("LOCALAPPDATA",java.nio.file.Path.of(System.getProperty("user.home"),"AppData","Local").toString());
            process.environment().put("APPDATA",java.nio.file.Path.of(System.getProperty("user.home"),"AppData","Roaming").toString());
            process.environment().put("ComSpec",systemRoot.resolve("System32/cmd.exe").toString());
            process.environment().put("PATHEXT",".COM;.EXE;.BAT;.CMD");
            process.environment().put("FEATURE01_API_URL",base);
            process.environment().put("FEATURE01_TOKEN",token);
            process.environment().put("FEATURE01_CLAN",clan);
            process.environment().put("FEATURE01_EVENT",event);
            var log=java.nio.file.Files.createTempFile("feature01-flutter-", ".log");
            process.redirectOutput(log.toFile());
            Process child=process.start();
            try {
                assertThat(child.waitFor(120,TimeUnit.SECONDS)).isTrue();
                String output=java.nio.file.Files.readString(log);
                assertThat(child.exitValue()).withFailMessage("Flutter wire test failed: %s",output).isZero();
                assertThat(output).contains("All tests passed");
                System.out.println("FEATURE01_FLUTTER_HTTP_POSTGRES_WORKFLOW_PASS");
            } finally {
                if(child.isAlive()) {
                    child.descendants().forEach(handle -> handle.destroyForcibly());
                    child.destroyForcibly();
                }
                java.nio.file.Files.deleteIfExists(log);
            }
            assertThat(service.getEventLogisticsSummary(event,null).totalAttendees()).isZero();
        } else {
            System.out.println("FEATURE01_FLUTTER_WIRE_NOT_RUN: local sibling checkout/runtime unavailable");
        }
    }

    int race(Runnable a,Runnable b) throws Exception {
        CountDownLatch ready=new CountDownLatch(2), start=new CountDownLatch(1);
        try (ExecutorService pool=Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> futures=new ArrayList<>();
            for (Runnable action:List.of(a,b)) futures.add(pool.submit(() -> {
                ready.countDown(); assertThat(start.await(10,TimeUnit.SECONDS)).isTrue();
                try { action.run(); return true; }
                catch (com.familyfund.core.exception.BusinessRuleException expected) { return false; }
                finally { clear(); }
            }));
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue(); start.countDown();
            int successes=0; for (Future<Boolean> f:futures) if(f.get(20,TimeUnit.SECONDS))successes++;
            return successes;
        }
    }
}
