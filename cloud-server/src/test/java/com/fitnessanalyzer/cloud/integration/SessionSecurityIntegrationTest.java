package com.fitnessanalyzer.cloud.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.service.KeycloakAdminClient;
import com.fitnessanalyzer.cloud.service.KeycloakAdminException;
import com.fitnessanalyzer.cloud.service.DeviceRevocationService;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Real signed Keycloak JWTs, real PostgreSQL, real HTTP Cloud Server, real IdP revocation. */
@EnabledIfEnvironmentVariable(named="FA_CLOUD_IT", matches="1")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class SessionSecurityIntegrationTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired DeviceRevocationService revocations;
    @MockitoSpyBean KeycloakAdminClient admin;

    record Login(String access, String refresh, String sid) {}
    Login login(String suffix) throws Exception {
        String user=System.getenv().getOrDefault("FA_TEST_USER_"+suffix,
                "fa.test."+suffix.toLowerCase()+"@fitnessanalyzer.example");
        String password=System.getenv().getOrDefault("FA_TEST_PASSWORD_"+suffix,"FaTest"+suffix+"!2345");
        var response=token(Map.of("grant_type","password","username",user,"password",password,
            "client_id","fitnessanalyzer-desktop","scope","openid profile email"));
        String access=response.path("access_token").asText();
        assertThat(access).isNotEmpty();
        var claims=JSON.readTree(Base64.getUrlDecoder().decode(access.split("\\.")[1]));
        return new Login(access,response.path("refresh_token").asText(),claims.path("sid").asText());
    }
    JsonNode token(Map<String,String> values) throws Exception {
        StringJoiner form=new StringJoiner("&");
        values.forEach((k,v)->form.add(URLEncoder.encode(k,StandardCharsets.UTF_8)+"="+
            URLEncoder.encode(v,StandardCharsets.UTF_8)));
        String issuer=System.getenv().getOrDefault("FA_OIDC_ISSUER_URI",
            "http://127.0.0.1:8180/realms/fitnessanalyzer");
        var r=HTTP.send(HttpRequest.newBuilder(URI.create(issuer+"/protocol/openid-connect/token"))
            .header("Content-Type","application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form.toString())).build(),HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(r.body());
    }
    HttpResponse<String> call(String method,String path,Login login,String key,Object body) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+login.access());
        if(key!=null)b.header("X-Device-Key",key);
        if(body!=null)b.header("Content-Type","application/json");
        return HTTP.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    String workspace(Login login) throws Exception {
        var r=call("POST","/v1/workspaces",login,null,Map.of("clientWorkspaceId","security-d-"+UUID.randomUUID(),
            "displayName","3.4-D isolated security test","schemaVersion",20));
        assertThat(r.statusCode()).isEqualTo(201);
        return JSON.readTree(r.body()).path("id").asText();
    }
    String register(Login login,String workspace,String key) throws Exception {
        var r=call("POST","/v1/workspaces/"+workspace+"/devices",login,null,
            Map.of("deviceKey",key,"name","isolated test","platform","WINDOWS"));
        assertThat(r.statusCode()).isIn(200,201);
        return JSON.readTree(r.body()).path("deviceId").asText();
    }
    @Test void tuplesCannotCrossDevicesOrReplayAfterRevocation() throws Exception {
        Login a1=login("A"),a2=login("A"),b=login("B");
        String ws=workspace(a1),key1=UUID.randomUUID().toString(),key2=UUID.randomUUID().toString();
        String device=register(a1,ws,key1);
        String secondWorkspace=workspace(a1);
        register(a1,secondWorkspace,key1); // One physical device may use several local spaces.
        String base="/v1/workspaces/"+ws;
        assertThat(call("GET",base,a2,key1,null).statusCode()).isEqualTo(403);
        register(a2,ws,key2);
        assertThat(call("GET",base,a1,key2,null).statusCode()).isEqualTo(403);
        assertThat(call("GET",base,b,key1,null).statusCode()).isEqualTo(403);
        assertThat(call("GET",base,a1,null,null).statusCode()).isEqualTo(403);
        assertThat(call("POST",base+"/devices",a1,null,Map.of("deviceKey",key2,
            "name","cross key","platform","WINDOWS")).statusCode()).isEqualTo(403);
        assertThat(call("DELETE",base+"/devices/"+device,a2,null,null).statusCode()).isEqualTo(204);
        for(String target:List.of(base,"/v1/accounts/me","/v1/workspaces"))
            assertThat(call("GET",target,a1,key1,null).statusCode()).isEqualTo(403);
        assertThat(call("POST",base+"/devices",a1,null,Map.of("deviceKey",UUID.randomUUID().toString(),
            "name","replayed sid","platform","WINDOWS")).statusCode()).isEqualTo(403);
        assertThat(call("DELETE",base+"/devices/"+device,a2,null,null).statusCode()).isEqualTo(204);
        assertThat(call("GET",base,a2,key2,null).statusCode()).isEqualTo(200);
        assertThat(call("GET","/v1/workspaces/"+secondWorkspace,a1,key1,null).statusCode()).isEqualTo(403);
        assertThat(token(Map.of("grant_type","refresh_token","client_id","fitnessanalyzer-desktop",
            "refresh_token",a1.refresh())).path("error").asText()).isEqualTo("invalid_grant");
        assertThat(token(Map.of("grant_type","refresh_token","client_id","fitnessanalyzer-desktop",
            "refresh_token",a2.refresh())).has("access_token")).isTrue();
    }
    @Test void partialIdpFailureCommitsDenialAndRetriesToConvergence() throws Exception {
        Login a1=login("A"),a1b=login("A"),a2=login("A");
        String ws=workspace(a1),key=UUID.randomUUID().toString(),otherKey=UUID.randomUUID().toString();
        String device=register(a1,ws,key); register(a1b,ws,key); register(a2,ws,otherKey);
        AtomicBoolean fail=new AtomicBoolean(true);
        doAnswer(invocation->{
            if(a1b.sid().equals(invocation.getArgument(0)) && fail.get())
                throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK,0);
            return invocation.callRealMethod();
        }).when(admin).terminateSession(org.mockito.ArgumentMatchers.anyString());
        String base="/v1/workspaces/"+ws;
        assertThat(call("DELETE",base+"/devices/"+device,a2,null,null).statusCode()).isEqualTo(503);
        assertThat(jdbc.queryForObject("SELECT state FROM fa_device WHERE id=?::uuid",String.class,device))
            .isEqualTo("REVOKING");
        assertThat(call("GET",base,a1,key,null).statusCode()).isEqualTo(403);
        assertThat(call("GET",base,a1b,key,null).statusCode()).isEqualTo(403);
        assertThat(call("GET",base,a2,otherKey,null).statusCode()).isEqualTo(200);
        fail.set(false);
        // Runs the same durable outbox path used after a restart by the scheduled worker.
        revocations.process(UUID.fromString(device));
        assertThat(jdbc.queryForObject("SELECT state FROM fa_device WHERE id=?::uuid",String.class,device))
            .isEqualTo("REVOKED");
        assertThat(call("DELETE",base+"/devices/"+device,a2,null,null).statusCode()).isEqualTo(204);
        assertThat(call("GET",base,a2,otherKey,null).statusCode()).isEqualTo(200);
        reset(admin);
    }
}
