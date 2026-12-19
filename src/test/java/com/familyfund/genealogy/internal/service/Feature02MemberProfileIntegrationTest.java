package com.familyfund.genealogy.internal.service;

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
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="server.address=127.0.0.1")
@Tag("integration")
class Feature02MemberProfileIntegrationTest {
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
    static final String PASSWORD="Feature02-test-password";

    @BeforeEach void seed() {
        suffix=UUID.randomUUID().toString().replace("-", "").substring(0,8);
        clan="F02C"+suffix; branch="F02B"+suffix; otherBranch="F02X"+suffix; event="F02E"+suffix;
        people=new String[5]; ids=new String[5];
        oldPhone=phone(1);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            clans.save(Clan.builder().clanId(clan).clanName("Synthetic profile clan").build());
            var root=branches.save(FamilyBranch.builder().branchId(branch).clanId(clan).branchName("Profile branch").generationLevel(1).build());
            var other=branches.save(FamilyBranch.builder().branchId(otherBranch).clanId(clan).branchName("Other branch").generationLevel(1).build());
            for(int i=0;i<5;i++) {
                people[i]="F02M"+i+suffix; ids[i]="F02A"+i+suffix;
                members.save(Member.builder().memberId(people[i]).branch(i==4?other:root)
                    .fullName("Synthetic "+i).gender("Other").generation(2).status("Living")
                    .dateOfBirth(LocalDate.of(1990,1,1)).phoneNumber("0999999999").email("stale@example.test").build());
                accounts.save(UserAccount.builder().accountId(ids[i]).memberId(people[i]).phoneNumber(phone(i))
                    .email(i+suffix+"@example.test").passwordHash(encoder.encode(PASSWORD)).accountStatus(AccountStatus.Active).build());
                roles.save(new AccountRole(new AccountRoleId(ids[i], i==0?"ROLE_CLAN_HEAD":"ROLE_MEMBER"),Instant.now()));
            }
            root.setRepresentative(members.findById(people[0]).orElseThrow()); branches.save(root);
        });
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
    @Test void placeholderCreateEditAndRereadKeepUniqueIdAndBranch() throws Exception {
        var created=data(send("POST","branches/"+branch+"/members",Map.of("fullName","New profile","gender","Other","generation",3,"dateOfBirth","2000-05-20","phoneNumber","0981111111","email","placeholder@example.test"),0,"CLAN_HEAD"),201);
        String id=created.path("memberId").asText();assertThat(id).isNotBlank();
        assertThat(created.path("phoneNumber").asText()).isEqualTo("0981111111");
        data(send("PUT","members/"+id+"/contact",contact("0982222222","updated@example.test"),0,"CLAN_HEAD"),200);
        data(send("PUT","members/"+id+"/demographics",Map.of("fullName","Edited profile","gender","Female","generation",4,"dateOfBirth","2001-05-20"),0,"CLAN_HEAD"),200);
        var read=member(id,0,"CLAN_HEAD"); assertThat(read.path("phoneNumber").asText()).isEqualTo("0982222222");
        assertThat(read.path("email").asText()).isEqualTo("updated@example.test");
        assertThat(read.path("fullName").asText()).isEqualTo("Edited profile");
        assertThat(read.path("branchId").asText()).isEqualTo(branch);
        assertThat(send("PUT","members/"+people[3]+"/demographics",Map.of("fullName","Edited profile","gender","Female","generation",4,"dateOfBirth","2001-05-20"),0,"CLAN_HEAD").statusCode()).isEqualTo(409);
        assertThat(member(people[3],0,"CLAN_HEAD").path("fullName").asText()).isEqualTo("Synthetic 3");
        var clearDob=new HashMap<String,Object>();clearDob.put("fullName","Edited profile");clearDob.put("gender","Female");clearDob.put("generation",4);clearDob.put("dateOfBirth",null);
        data(send("PUT","members/"+id+"/demographics",clearDob,0,"CLAN_HEAD"),200);
        assertThat(member(id,0,"CLAN_HEAD").path("dateOfBirth").isNull()).isTrue();
        data(send("PUT","members/"+id+"/contact",contact(null,null),0,"CLAN_HEAD"),200);
        assertThat(member(id,0,"CLAN_HEAD").path("phoneNumber").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM members WHERE member_id=? AND branch_id=?",Integer.class,id,branch)).isEqualTo(1);
    }
    @Test void linkedAccountIsAuthoritativeAndManagedChangeUpdatesLogin() throws Exception {
        assertThat(member(people[1],0,"CLAN_HEAD").path("phoneNumber").asText()).isEqualTo(oldPhone);
        String newPhone=phone(8),newEmail="changed"+suffix+"@example.test";
        data(send("PUT","members/"+people[1]+"/contact",contact(newPhone,newEmail),0,"CLAN_HEAD"),200);
        assertThat(member(people[1],0,"CLAN_HEAD").path("email").asText()).isEqualTo(newEmail);
        data(send("POST","auth/login",Map.of("loginIdentifier",newPhone,"password",PASSWORD),null,clan),200);
        data(send("POST","auth/login",Map.of("loginIdentifier",newEmail,"password",PASSWORD),null,clan),200);
        var rejected=send("POST","auth/login",Map.of("loginIdentifier",oldPhone,"password",PASSWORD),null,clan);
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(json.readTree(rejected.body()).path("message").asText()).isEqualTo("Số điện thoại/Email hoặc mật khẩu không chính xác");
        assertThat(json.readTree(rejected.body()).path("data").path("accessToken").isMissingNode()).isTrue();
        data(send("PUT","members/"+people[1]+"/contact",contact(newPhone,null),0,"CLAN_HEAD"),200);
        assertThat(member(people[1],0,"CLAN_HEAD").path("email").isNull()).isTrue();
        assertThat(send("PUT","members/"+people[1]+"/contact",contact(phone(2),null),0,"CLAN_HEAD").statusCode()).isEqualTo(409);
        assertThat(send("PUT","members/"+people[1]+"/contact",contact(null,null),0,"CLAN_HEAD").statusCode()).isEqualTo(400);
        assertThat(accounts.findById(ids[1]).orElseThrow().getPhoneNumber()).isEqualTo(newPhone);
    }
    @Test void selfProfileSavesReadBackAndChangesPassword() throws Exception {
        var profile=data(send("GET","profile/me",null,1,"MEMBER"),200);
        assertThat(profile.path("memberId").asText()).isEqualTo(people[1]);
        data(send("PUT","profile/me",Map.of("phoneNumber",phone(7),"email","self"+suffix+"@example.test","address","Synthetic address"),1,"MEMBER"),200);
        profile=data(send("GET","profile/me",null,1,"MEMBER"),200);
        assertThat(profile.path("address").asText()).isEqualTo("Synthetic address");
        assertThat(member(people[1],0,"CLAN_HEAD").path("phoneNumber").asText()).isEqualTo(phone(7));
        var bad=Map.of("currentPassword","wrong-password","newPassword","Changed-test-password","confirmPassword","Changed-test-password");
        assertThat(send("POST","profile/change-password",bad,1,"MEMBER").statusCode()).isEqualTo(400);
        data(send("POST","profile/change-password",Map.of("currentPassword",PASSWORD,"newPassword","Changed-test-password","confirmPassword","Changed-test-password"),1,"MEMBER"),200);
        assertThat(encoder.matches("Changed-test-password",accounts.findById(ids[1]).orElseThrow().getPasswordHash())).isTrue();
    }
    @Test void consentOffByDefaultAndPerFieldSharingCanBeRevoked() throws Exception {
        assertThat(member(people[1],0,"MEMBER").path("phoneNumber").isNull()).isTrue();
        assertThat(member(people[1],0,"BRANCH_HEAD").path("phoneNumber").asText()).isEqualTo(oldPhone);
        var read=member(people[1],2,"MEMBER"); assertThat(read.path("phoneNumber").isNull()).isTrue();assertThat(read.path("dateOfBirth").isNull()).isTrue();
        consent(true,false);read=member(people[1],2,"MEMBER");assertThat(read.path("phoneNumber").asText()).isEqualTo(oldPhone);assertThat(read.path("email").isNull()).isTrue();
        consent(false,true);read=member(people[1],2,"MEMBER");assertThat(read.path("phoneNumber").isNull()).isTrue();assertThat(read.path("email").asText()).endsWith("@example.test");
        consent(false,false);assertThat(member(people[1],2,"MEMBER").path("email").isNull()).isTrue();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"OrganizerMember","HeadOfOrganizer"})
    void organizerContactScope(String eventRole) throws Exception {
        jdbc.update("INSERT INTO events(event_id,clan_id,event_name,event_datetime,location,status,created_by) VALUES (?,?,?,CURRENT_TIMESTAMP,?,'RegistrationOpen',?)",event,clan,"Synthetic profile event","Synthetic venue",ids[0]);
        jdbc.update("INSERT INTO event_personnel(event_id,member_id,event_role) VALUES (?,?,?)",event,people[2],eventRole);
        String registration="F02R"+suffix;
        jdbc.update("INSERT INTO family_registrations(registration_id,event_id,representative_member_id,total_attendees,vegetarian_meals,savory_meals,status) VALUES (?,?,?,1,0,1,'Confirmed')",registration,event,people[1]);
        var read=member(people[1],2,"MEMBER");assertThat(read.path("phoneNumber").asText()).isEqualTo(oldPhone);assertThat(read.path("dateOfBirth").isNull()).isTrue();
        assertThat(member(people[3],2,"MEMBER").path("phoneNumber").isNull()).isTrue();
        jdbc.update("INSERT INTO registration_member_details(registration_id,member_id) VALUES (?,?)",registration,people[3]);
        assertThat(member(people[3],2,"MEMBER").path("phoneNumber").asText()).isEqualTo(phone(3));
        jdbc.update("UPDATE family_registrations SET status='Cancelled' WHERE registration_id=?",registration);
        assertThat(member(people[1],2,"MEMBER").path("phoneNumber").isNull()).isTrue();
        jdbc.update("UPDATE family_registrations SET status='Confirmed' WHERE registration_id=?",registration);
        jdbc.update("UPDATE events SET status='Closed' WHERE event_id=?",event);
        assertThat(member(people[1],2,"MEMBER").path("phoneNumber").isNull()).isTrue();
        jdbc.update("UPDATE events SET status='RegistrationOpen' WHERE event_id=?",event);
        jdbc.update("DELETE FROM event_personnel WHERE event_id=?",event);
        jdbc.update("INSERT INTO event_personnel(event_id,member_id,event_role) VALUES (?,?,'EventTreasurer')",event,people[2]);
        assertThat(member(people[1],2,"MEMBER").path("phoneNumber").isNull()).isTrue();
    }
    @Test void consentDoesNotGrantAccessToAnotherClanToken() throws Exception {
        consent(true,true);
        String outsider=tokens.generateAccessToken(ids[2],"OTHER_CLAN",people[2],"Synthetic",Set.of("ROLE_MEMBER"));
        assertThat(send("GET","members",null,outsider,clan).statusCode()).isEqualTo(403);
    }
    @Test void contactWriteRequiresManagerInCorrectBranchAndSignedClan() throws Exception {
        String path="members/"+people[1]+"/contact";
        var body=contact(phone(8),null);
        assertThat(send("PUT",path,body,1,"MEMBER").statusCode()).isEqualTo(403);
        assertThat(send("PUT",path,body,token(1,"ADMIN"),"OTHER_CLAN").statusCode()).isEqualTo(403);
        data(send("PUT",path,body,1,"ADMIN"),200);
        assertThat(send("PUT",path,body,1,"BRANCH_HEAD").statusCode()).isEqualTo(403);
        data(send("PUT",path,body,0,"BRANCH_HEAD"),200);
        assertThat(send("PUT","members/"+people[4]+"/contact",body,0,"BRANCH_HEAD").statusCode()).isEqualTo(403);
        assertThat(send("PUT",path,body,token(0,"CLAN_HEAD"),"OTHER_CLAN").statusCode()).isEqualTo(403);
        assertThat(send("PUT",path,contact("invalid","invalid"),0,"CLAN_HEAD").statusCode()).isEqualTo(400);
    }
}
