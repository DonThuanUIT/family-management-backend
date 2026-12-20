package com.familyfund.genealogy.internal.service;

import com.familyfund.core.security.JwtPrincipal;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.internal.dto.request.*;
import com.familyfund.genealogy.internal.dto.response.*;
import com.familyfund.genealogy.internal.entity.*;
import com.familyfund.genealogy.internal.repository.*;
import com.familyfund.identity.internal.entity.*;
import com.familyfund.identity.internal.repository.*;
import com.familyfund.event.api.dto.*;
import com.familyfund.event.internal.entity.*;
import com.familyfund.event.internal.repository.*;
import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import java.io.*;
import java.math.BigDecimal;
import java.time.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Actual migrated PostgreSQL and HTTP; all identities/files are synthetic. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="server.address=127.0.0.1")
@Tag("integration")
class Feature05MemberTest {
    @LocalServerPort int port;
    @Autowired MemberService service;
    @Autowired com.familyfund.genealogy.api.GenealogyQueryService genealogy;
    @Autowired MemberImportService importer;
    @Autowired ClanRepository clans;
    @Autowired FamilyBranchRepository branches;
    @Autowired MemberRepository members;
    @Autowired UserAccountRepository accounts;
    @Autowired AccountRoleRepository roles;
    @Autowired EventRepository events;
    @Autowired FamilyRegistrationRepository registrations;
    @Autowired ContributionRepository contributions;
    @Autowired PlatformTransactionManager transactions;
    @Autowired com.familyfund.core.security.JwtTokenProvider tokens;
    @Autowired tools.jackson.databind.ObjectMapper json;
    String clan, branch, other, child, suffix;
    String[] people, ids;
    @BeforeEach void seed() {
        suffix=UUID.randomUUID().toString().replace("-","").substring(0,8);
        clan="F05C"+suffix; branch="F05B"+suffix; other="F05O"+suffix; child="F05S"+suffix;
        people=new String[5]; ids=new String[5];
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            clans.save(Clan.builder().clanId(clan).clanName("Synthetic feature05 clan").build());
            var a=branches.save(FamilyBranch.builder().branchId(branch).clanId(clan).branchName("Synthetic A").generationLevel(1).build());
            var b=branches.save(FamilyBranch.builder().branchId(other).clanId(clan).branchName("Synthetic B").generationLevel(1).build());
            var c=branches.save(FamilyBranch.builder().branchId(child).clanId(clan).branchName("Synthetic child").generationLevel(2).parentBranch(a).build());
            for(int i=0;i<5;i++) {
                people[i]="F05M"+i+suffix; ids[i]="F05A"+i+suffix;
                var m=members.save(Member.builder().memberId(people[i]).fullName("Synthetic member "+i+suffix)
                    .branch(i==3?b:i==4?c:a).gender("Other").generation(3).dateOfBirth(LocalDate.of(1960,1,1)).build());
                accounts.save(UserAccount.builder().accountId(ids[i]).memberId(m.getMemberId()).phoneNumber(suffix+i)
                    .passwordHash("synthetic-not-login").accountStatus(AccountStatus.Active).build());
                roles.save(new AccountRole(new AccountRoleId(ids[i],i==0?"ROLE_CLAN_HEAD":i==1?"ROLE_BRANCH_HEAD":"ROLE_MEMBER"),Instant.now()));
            }
            a.setRepresentative(members.findById(people[1]).orElseThrow()); branches.save(a);
            b.setRepresentative(members.findById(people[3]).orElseThrow()); branches.save(b);
            c.setRepresentative(members.findById(people[3]).orElseThrow()); branches.save(c);
        }); caller(0);
    }
    void caller(int person) {
        TenantContext.setClanId(clan);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new JwtPrincipal(ids[person],people[person],clan),null,List.of(new SimpleGrantedAuthority(role(person)))));
    }
    String role(int person) { return person==0?"ROLE_CLAN_HEAD":person==1?"ROLE_BRANCH_HEAD":"ROLE_MEMBER"; }
    @AfterEach void clear(){ TenantContext.clear(); SecurityContextHolder.clearContext(); }
    HttpResponse<byte[]> send(String method,String path,String body,int person,String tenant) throws Exception {
        String token=tokens.generateAccessToken(ids[person],clan,people[person],"Synthetic actor",Set.of(role(person)));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/"+path))
            .header("Authorization","Bearer "+token).header("X-Clan-Id",tenant).header("Content-Type","application/json")
            .method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofByteArray());
    }
    MockMultipartFile csv(String data) { return new MockMultipartFile("file","synthetic.csv","text/csv",data.getBytes(StandardCharsets.UTF_8)); }
    ConfirmMemberImportRequest confirmRequest(ImportMembersPreviewResponse preview) {
        return new ConfirmMemberImportRequest(preview.rows().stream().filter(ImportMemberPreviewRow::valid).map(r->new ImportMemberRowRequest(
            r.rowNumber(),r.memberId(),r.fullName(),r.dateOfBirth(),r.gender(),r.generation(),r.branchId(),r.status(),r.deathDate(),r.burialPlace())).toList());
    }
    @Test void lifeRoundTripKeepsHistory() {
        String event="F05E"+suffix, reg="F05R"+suffix, contribution="F05D"+suffix;
        events.save(Event.builder().eventId(event).clanId(clan).eventName("Synthetic history").eventDatetime(Instant.now()).location("Test").createdBy(ids[0]).status(EventStatus.RegistrationOpen).build());
        registrations.save(FamilyRegistration.builder().registrationId(reg).eventId(event).representativeMemberId(people[2]).totalAttendees(1).status(RegistrationStatus.Confirmed).build());
        contributions.save(Contribution.builder().contributionId(contribution).eventId(event).payerMemberId(people[2]).receiverAccountId(ids[0])
            .contributionType(com.familyfund.contribution.api.dto.ContributionType.Cash).totalMonetaryValue(new BigDecimal("500000")).build());
        var result=service.updateLifeStatus(people[2],new UpdateLifeStatusRequest("Deceased",LocalDate.of(2024,3,24),"Synthetic burial"));
        assertThat(result.status()).isEqualTo("Deceased"); assertThat(result.deathDateLunar()).isEqualTo("15/02 Giáp Thìn");
        assertThat(service.getMember(people[2]).deathDate()).isEqualTo(LocalDate.of(2024,3,24));
        assertThat(service.getMembersByBranch(branch)).extracting(MemberResponse::memberId).contains(people[2]);
        assertThat(service.getMembersByClan()).extracting(MemberResponse::memberId).contains(people[2]);
        assertThat(accounts.findById(ids[2]).orElseThrow().getAccountStatus()).isEqualTo(AccountStatus.Deactivated);
        assertThat(contributions.findById(contribution).orElseThrow().getTotalMonetaryValue()).isEqualByComparingTo("500000");
        assertThat(registrations.findById(reg).orElseThrow().getRepresentativeMemberId()).isEqualTo(people[2]);
        service.updateLifeStatus(people[2],new UpdateLifeStatusRequest("Deceased",LocalDate.of(2023,3,22),null));
        assertThat(service.getMember(people[2]).deathDateLunar()).isEqualTo("01/02 Nhuận Quý Mão");
        service.updateLifeStatus(people[2],new UpdateLifeStatusRequest("Living",null,null));
        var alive=service.getMember(people[2]); assertThat(alive.deathDate()).isNull(); assertThat(alive.deathDateLunar()).isNull();
        assertThat(accounts.findById(ids[2]).orElseThrow().getAccountStatus()).isEqualTo(AccountStatus.Active);
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            assertThat(members.findById(people[2]).orElseThrow().getBranch().getBranchId()).isEqualTo(branch);
            assertThat(branches.findById(child).orElseThrow().getParentBranch().getBranchId()).isEqualTo(branch);
        });
    }
    @Test void lifeRollbackIsAtomic() {
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            service.updateLifeStatus(people[2],new UpdateLifeStatusRequest("Deceased",LocalDate.of(2024,3,24),null));
            tx.setRollbackOnly();
        });
        assertThat(service.getMember(people[2]).status()).isEqualTo("Living");
        assertThat(accounts.findById(ids[2]).orElseThrow().getAccountStatus()).isEqualTo(AccountStatus.Active);
    }
    @Test void lifeHttpDatesAndScope() throws Exception {
        String path="members/"+people[2]+"/life-status";
        for(String payload:List.of("{\"status\":\"Deceased\"}","{\"status\":\"Unknown\"}",
            "{\"status\":\"Deceased\",\"deathDate\":\"2024-02-30\"}","{\"status\":\"Deceased\",\"deathDate\":\"1959-12-31\"}",
            "{\"status\":\"Deceased\",\"deathDate\":\""+LocalDate.now().plusDays(1)+"\"}")) {
            assertThat(send("PUT",path,payload,0,clan).statusCode()).isEqualTo(400);
        }
        String body="{\"status\":\"Deceased\",\"deathDate\":\"2024-03-24\"}";
        assertThat(send("PUT",path,body,2,clan).statusCode()).isEqualTo(403);
        assertThat(send("PUT",path,body,0,"OTHER_CLAN").statusCode()).isIn(403,404);
        assertThat(send("PUT","members/"+people[3]+"/life-status",body,1,clan).statusCode()).isEqualTo(403);
        assertThat(send("PUT","members/"+people[4]+"/life-status",body,1,clan).statusCode()).isEqualTo(200);
        assertThat(send("PUT",path,body,1,clan).statusCode()).isEqualTo(200);
    }
    @Test void csvPreviewConfirmAndRepeat() {
        long before=members.count(); String a="F05N1"+suffix,b="F05N2"+suffix;
        String file="member_id,full_name,date_of_birth,gender,generation,branch_id,status,death_date\n"+
            a+",Synthetic New One,1980-02-29,Male,3,"+branch+",Living,\n"+
            b+",Synthetic New Two,1950-01-01,Female,3,"+other+",Deceased,2024-03-24\n"+
            people[2]+",Duplicate ID,1980-01-01,Other,3,"+branch+",Living,\n"+
            a+",Duplicate File ID,1980-01-01,Other,3,"+branch+",Living,\n"+
            ",Missing Branch,1980-01-01,Other,3,,Living,\n"+
            ",Invalid Date,2024-02-30,Other,3,"+branch+",Living,\n";
        var preview=importer.previewImport(csv(file)); assertThat(preview.validCount()).isEqualTo(2); assertThat(preview.errorCount()).isEqualTo(4);
        assertThat(preview.rows().get(4).rowNumber()).isEqualTo(6); assertThat(preview.rows().get(4).errors()).isNotEmpty(); assertThat(members.count()).isEqualTo(before);
        var result=importer.confirmImport(confirmRequest(preview)); assertThat(result.insertedCount()).isEqualTo(2); assertThat(members.count()).isEqualTo(before+2);
        assertThat(members.findById(b).orElseThrow().getDeathDateLunar()).isEqualTo("15/02 Giáp Thìn");
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            assertThat(members.findById(a).orElseThrow().getBranch().getBranchId()).isEqualTo(branch);
            assertThat(members.findById(b).orElseThrow().getBranch().getClanId()).isEqualTo(clan);
        });
        assertThat(members.findById(a).orElseThrow().getPhoneNumber()).isNull();
        assertThat(accounts.findById(ids[2]).orElseThrow().getPhoneNumber()).isEqualTo(suffix+2);
        var duplicate=importer.confirmImport(confirmRequest(preview)); assertThat(duplicate.insertedCount()).isZero(); assertThat(duplicate.skippedCount()).isEqualTo(2);
        assertThat(members.count()).isEqualTo(before+2);
    }
    @Test void confirmRechecksSubtreeAfterLeadershipChanges() {
        caller(1);
        var preview = importer.previewImport(csv("full_name,gender,generation,branch_id\nCandidate,Other,3," + child + "\n"));
        assertThat(preview.validCount()).isOne();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var parent = branches.findById(branch).orElseThrow();
            parent.setRepresentative(null);
            branches.save(parent);
        });
        var result = importer.confirmImport(confirmRequest(preview));
        assertThat(result.insertedCount()).isZero();
        assertThat(result.skippedCount()).isOne();
    }

    @Test void branchEditsHonorSubtreeAndLeadershipRestrictions() throws Exception {
        assertThat(genealogy.getBranchIdsManagedByMember(clan, people[3]))
                .containsExactlyInAnyOrder(child, other);
        assertThat(genealogy.isBranchInManagedSubtree("OTHER_CLAN", people[1], child)).isFalse();
        String name = json.writeValueAsString(java.util.Map.of("branchName", "Updated child"));
        String move = json.writeValueAsString(java.util.Map.of("branchName", "Moved", "parentBranchId", other));
        String replace = json.writeValueAsString(java.util.Map.of("branchName", "Changed", "representativeId", people[4]));
        String nested = json.writeValueAsString(java.util.Map.of("branchName", "Grandchild", "parentBranchId", child));
        assertThat(send("PUT", "branches/" + other, name, 1, clan).statusCode()).isEqualTo(403);
        assertThat(send("PUT", "branches/" + child, move, 1, clan).statusCode()).isEqualTo(403);
        assertThat(send("PUT", "branches/" + child, replace, 1, clan).statusCode()).isEqualTo(403);
        assertThat(send("PUT", "branches/" + child, name, 1, clan).statusCode()).isEqualTo(200);
        assertThat(send("POST", "branches", move, 1, clan).statusCode()).isEqualTo(403);
        assertThat(send("POST", "branches", nested, 1, clan).statusCode()).isEqualTo(201);
        assertThat(genealogy.getBranchIdsManagedByMember(clan, people[1])).hasSize(3).doesNotContain(other);
    }

    @Test void xlsxNativeDateAndBranchScope() throws Exception {
        caller(1); byte[] template=importer.generateTemplate();
        try(var wb=new XSSFWorkbook(new ByteArrayInputStream(template));var out=new ByteArrayOutputStream()) {
            List<String> guideCells=new ArrayList<>();
            for(var guideRow:wb.getSheet("HuongDan")) for(var cell:guideRow) guideCells.add(cell.toString());
            assertThat(guideCells).contains(branch, child).doesNotContain(other);
            var sheet=wb.getSheetAt(0); sheet.removeRow(sheet.getRow(2)); var row=sheet.getRow(1);
            row.getCell(1).setCellValue("Synthetic Excel "+suffix); row.getCell(2).setCellValue(LocalDate.of(1980,2,29));
            var style=wb.createCellStyle(); style.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd")); row.getCell(2).setCellStyle(style);
            row.getCell(3).setCellValue("Other"); row.getCell(4).setCellValue("3"); row.getCell(5).setCellValue(child); wb.write(out);
            var preview=importer.previewImport(new MockMultipartFile("file","synthetic.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",out.toByteArray()));
            assertThat(preview.validCount()).isEqualTo(1); assertThat(preview.rows().getFirst().dateOfBirth()).isEqualTo(LocalDate.of(1980,2,29));
            assertThat(importer.confirmImport(confirmRequest(preview)).insertedCount()).isEqualTo(1);
        }
        var denied=importer.previewImport(csv("full_name,gender,generation,branch_id\nSynthetic outside,Other,3,"+other+"\n"));
        assertThat(denied.validCount()).isZero(); assertThat(denied.rows().getFirst().errors()).anyMatch(e->e.contains("quyền"));
        caller(2); assertThatThrownBy(()->importer.generateTemplate()).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(send("GET","members/import-template",null,2,clan).statusCode()).isEqualTo(403);
        assertThat(send("GET","members/import-template",null,0,"OTHER_CLAN").statusCode()).isEqualTo(403);
        assertThat(send("POST","members/import-confirm",json.writeValueAsString(confirmRequest(denied)),0,"OTHER_CLAN").statusCode()).isIn(400,403);
    }
    @Test void malformedFilesDoNotWrite() {
        long before=members.count();
        for(String file:List.of("full_name,gender\nBroken,Other\n","full_name,gender,generation,branch_id\nBroken,Other,3\n",
            "full_name,gender,generation,branch_id,branch_id\nBroken,Other,3,"+branch+","+other+"\n")) {
            assertThatThrownBy(()->importer.previewImport(csv(file))).isInstanceOf(com.familyfund.core.exception.BadRequestException.class);
        }
        assertThat(members.count()).isEqualTo(before);
    }
    @Test void confirmRevalidatesExistingData() {
        String id="F05N"+suffix;
        var preview=importer.previewImport(csv("member_id,full_name,gender,generation,branch_id\n"+id+",Synthetic Candidate,Other,3,"+branch+"\n"));
        assertThat(preview.validCount()).isEqualTo(1);
        new TransactionTemplate(transactions).executeWithoutResult(tx->members.save(Member.builder().memberId(id).branch(branches.findById(branch).orElseThrow())
            .fullName("Synthetic existing protected").gender("Other").generation(3).phoneNumber("synthetic-contact").build()));
        var response=importer.confirmImport(confirmRequest(preview)); assertThat(response.insertedCount()).isZero(); assertThat(response.skippedCount()).isEqualTo(1);
        assertThat(members.findById(id).orElseThrow().getFullName()).isEqualTo("Synthetic existing protected");
        assertThat(members.findById(id).orElseThrow().getPhoneNumber()).isEqualTo("synthetic-contact");
    }
    @Test void httpImportWorkflow() throws Exception {
        String file="full_name,gender,generation,branch_id\nSynthetic HTTP "+suffix+",Other,3,"+branch+"\n";
        String boundary="Feature05Boundary";
        String body="--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"synthetic.csv\"\r\nContent-Type: text/csv\r\n\r\n"+file+"\r\n--"+boundary+"--\r\n";
        String token=tokens.generateAccessToken(ids[0],clan,people[0],"Synthetic actor",Set.of("ROLE_CLAN_HEAD"));
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/members/import-preview"))
            .header("Authorization","Bearer "+token).header("X-Clan-Id",clan).header("Content-Type","multipart/form-data; boundary="+boundary)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        long before=members.count();
        var response=HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200); assertThat(json.readTree(response.body()).path("data").path("validCount").asInt()).isEqualTo(1);
        assertThat(members.count()).isEqualTo(before);
        var result=send("POST","members/import-confirm",json.writeValueAsString(confirmRequest(importer.previewImport(csv(file)))),0,clan);
        assertThat(result.statusCode()).isEqualTo(200); assertThat(json.readTree(result.body()).path("data").path("insertedCount").asInt()).isEqualTo(1);
        assertThat(members.count()).isEqualTo(before+1);
    }


    private String standaloneAdminToken() {
        String accountId = "F05G" + suffix;
        accounts.save(UserAccount.builder().accountId(accountId).phoneNumber(suffix + "9")
                .passwordHash("synthetic-not-login").accountStatus(AccountStatus.Active).build());
        roles.save(new AccountRole(new AccountRoleId(accountId, "ROLE_ADMIN"), Instant.now()));
        return tokens.generateAccessToken(accountId, null, null, "Synthetic admin", Set.of("ROLE_ADMIN"));
    }

    private HttpResponse<byte[]> asAdmin(String token, String target, String method, String path, Object body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/" + path))
                .timeout(Duration.ofSeconds(20)).header("Authorization", "Bearer " + token);
        if (target != null) request.header("X-Clan-Id", target);
        if (body instanceof String multipart) {
            request.header("Content-Type", "multipart/form-data; boundary=AdminBoundary")
                    .POST(HttpRequest.BodyPublishers.ofString(multipart));
        } else {
            request.header("Content-Type", "application/json").method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private tools.jackson.databind.JsonNode data(HttpResponse<byte[]> response) {
        assertThat(response.statusCode()).isBetween(200, 201);
        return json.readTree(response.body()).path("data");
    }

    private String secondClan() {
        String second = "F05Z" + suffix;
        clans.save(Clan.builder().clanId(second).clanName("Second synthetic clan").build());
        branches.save(FamilyBranch.builder().branchId("F05Y" + suffix).clanId(second)
                .branchName("Separate branch").generationLevel(1).build());
        return second;
    }

    @Test void independentAdminReadsAndUpdatesOnlySelectedClan() throws Exception {
        String token = standaloneAdminToken();
        String second = secondClan();
        for (String invalid : new String[]{null, TenantContext.DEFAULT_CLAN_ID, "UNKNOWN"}) {
            assertThat(asAdmin(token, invalid, "GET", "members", null).statusCode()).isEqualTo(403);
        }
        assertThat(asAdmin(token, second, "GET", "members?clanId=" + clan, null).statusCode()).isEqualTo(403);
        assertThat(data(asAdmin(token, second, "GET", "members", null)).size()).isZero();
        assertThat(data(asAdmin(token, null, "GET", "members?clanId=" + clan, null)).size()).isEqualTo(5);

        String path = "members/" + people[2];
        String phone = "09" + String.format("%08d", Long.parseLong(suffix, 16) % 100000000);
        String email = suffix + "@example.test";
        var contact = Map.of("phoneNumber", phone, "email", email);
        assertThat(asAdmin(token, second, "PUT", path + "/contact", contact).statusCode()).isEqualTo(404);
        var saved = data(asAdmin(token, clan, "PUT", path + "/contact", contact));
        assertThat(saved.path("phoneNumber").asText()).isEqualTo(phone);
        assertThat(accounts.findById(ids[2]).orElseThrow().getEmail()).isEqualTo(email);
        assertThat(asAdmin(token, clan, "PUT", "members/" + people[1] + "/contact", contact).statusCode())
                .isEqualTo(409);
        var demographics = Map.of("fullName", "Updated " + suffix, "dateOfBirth", "1988-02-01",
                "gender", "Other", "generation", 3);
        assertThat(asAdmin(token, second, "PUT", path + "/demographics", demographics).statusCode()).isEqualTo(404);
        data(asAdmin(token, clan, "PUT", path + "/demographics", demographics));
        for (String endpoint : List.of("members", "members/search?memberId=" + people[2],
                "branches/" + branch + "/members")) {
            boolean found = false;
            for (var row : data(asAdmin(token, clan, "GET", endpoint, null))) {
                if (!row.path("memberId").asText().equals(people[2])) continue;
                found = true;
                assertThat(row.path("dateOfBirth").asText()).isEqualTo("1988-02-01");
                assertThat(row.path("phoneNumber").asText()).isEqualTo(phone);
                assertThat(row.path("email").asText()).isEqualTo(email);
                for (String field : List.of("dateOfBirth", "email", "phoneNumber")) {
                    assertThat(row.path("fieldVisibility").path(field).asText()).isEqualTo("VISIBLE");
                }
            }
            assertThat(found).isTrue();
        }
        var created = data(asAdmin(token, clan, "POST", "branches/" + child + "/members",
                Map.of("fullName", "Created " + suffix, "dateOfBirth", "1980-05-05", "gender", "Other", "generation", 3)));
        assertThat(created.path("dateOfBirth").asText()).isEqualTo("1980-05-05");
        data(asAdmin(token, clan, "PUT", "members/" + created.path("memberId").asText() + "/life-status",
                Map.of("status", "Deceased", "deathDate", "2024-03-24")));
        assertThat(data(asAdmin(token, clan, "GET", "reports/members", null)).path("total").asInt()).isEqualTo(6);
        assertThat(asAdmin(token, clan, "GET", "reports/members/export?format=xlsx", null).statusCode()).isEqualTo(200);
        assertThat(asAdmin(token, second, "GET", "reports/members?branchId=" + branch, null).statusCode()).isEqualTo(404);
    }

    @Test void independentAdminImportRechecksTenantAtConfirmation() throws Exception {
        String token = standaloneAdminToken();
        String second = secondClan();
        assertThat(asAdmin(token, clan, "GET", "members/import-template", null).statusCode()).isEqualTo(200);
        String file = "full_name,date_of_birth,gender,generation,branch_id\nSynthetic Import,1980-02-29,Other,3,"
                + child + "\nForeign,1970-01-01,Other,3,F05Y" + suffix + "\n";
        String form = "--AdminBoundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"synthetic.csv\""
                + "\r\nContent-Type: text/csv\r\n\r\n" + file + "\r\n--AdminBoundary--\r\n";
        var preview = data(asAdmin(token, clan, "POST", "members/import-preview", form));
        assertThat(preview.path("validCount").asInt()).isOne();
        var request = confirmRequest(json.treeToValue(preview, ImportMembersPreviewResponse.class));
        var rejected = data(asAdmin(token, second, "POST", "members/import-confirm", request));
        assertThat(rejected.path("insertedCount").asInt()).isZero();
        assertThat(rejected.path("skippedCount").asInt()).isOne();
        var accepted = data(asAdmin(token, clan, "POST", "members/import-confirm", request));
        assertThat(accepted.path("insertedCount").asInt()).isOne();
        var member = accepted.path("insertedMembers").get(0);
        assertThat(member.path("dateOfBirth").asText()).isEqualTo("1980-02-29");
        assertThat(member.path("branchId").asText()).isEqualTo(child);
    }
}
