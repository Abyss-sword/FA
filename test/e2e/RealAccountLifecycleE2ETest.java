package e2e;

import application.cloud.oidc.*;
import application.cloud.session.CloudSessionManager;
import cloud.support.InMemoryTokenStore;
import e2e.support.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import util.SimpleJson;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic disposable account. Real browser PKCE, real IdP, real Cloud Server, no paid model. */
@EnabledIfEnvironmentVariable(named="FA_E2E",matches="1")
class RealAccountLifecycleE2ETest {
    @TempDir Path temp;
    static String env(String name,String fallback){return System.getenv().getOrDefault(name,fallback);}
    AuthorizationResult login(String label) {
        CloudSessionManager session=CloudSessionManager.configured(OidcSettings.fromEnvironment(),new InMemoryTokenStore());
        RealBrowserLauncher browser=new RealBrowserLauncher(env("FA_LIFECYCLE_USER",""),env("FA_LIFECYCLE_PASSWORD",""),label);
        var result=session.signIn(browser);
        assertNotNull(browser.run());assertTrue(browser.run().ok());assertTrue(browser.run().externalProcessObserved());
        return result;
    }
    @Test void exportLogoutAllAndDeletionKeepLocalData() throws Exception {
        assertFalse(env("FA_LIFECYCLE_USER","").isBlank(),"A disposable lifecycle test user is required");
        String cloud=env("FA_CLOUD_API_BASE_URI","http://127.0.0.1:8082");
        CloudHttp http=new CloudHttp();
        Path local=temp.resolve("local-training-proof.txt");byte[] original="synthetic local training history".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(local,original);
        var first=login("34d-lifecycle-device1");var second=login("34d-lifecycle-device2");
        String token1=first.tokens().accessToken(),token2=second.tokens().accessToken();
        var claims=SimpleJson.asObject(SimpleJson.parse(new String(Base64.getUrlDecoder().decode(token2.split("\\.")[1]),java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(claims.get("auth_time") instanceof Number,"Browser reauthentication must provide auth_time");
        assertEquals(200,http.get(cloud,"/v1/accounts/me",token1,null).status());
        var profile=http.patch(cloud,"/v1/accounts/me",token2,null,"{\"displayName\":\"3.4-D Profile Consistency\"}");
        assertEquals(200,profile.status());
        var export=http.get(cloud,"/v1/accounts/me/export",token2,null);
        assertEquals(200,export.status());assertEquals("no-store",export.header("Cache-Control"));
        assertTrue(export.header("Content-Disposition").contains("attachment"));
        assertTrue(export.body().contains("3.4-D Profile Consistency"));
        assertFalse(export.body().contains("access_token"));assertFalse(export.body().contains("refresh_token"));
        var all=http.post(cloud,"/v1/accounts/me/sessions/logout-all",token2,null,"{}");
        assertEquals(202,all.status());
        assertEquals(403,http.get(cloud,"/v1/accounts/me",token1,null).status());
        assertEquals(403,http.get(cloud,"/v1/accounts/me",token2,null).status());
        assertArrayEquals(original,Files.readAllBytes(local));
        Thread.sleep(1100); // auth_time has one-second resolution; a fresh login must be after the fence.
        var fresh=login("34d-lifecycle-reauth");String freshToken=fresh.tokens().accessToken();
        assertEquals(200,http.get(cloud,"/v1/accounts/me",freshToken,null).status());
        assertEquals(400,http.post(cloud,"/v1/accounts/me/deletion",freshToken,null,"{\"confirmation\":\"wrong\"}").status());
        var deletion=http.post(cloud,"/v1/accounts/me/deletion",freshToken,null,"{\"confirmation\":\"DELETE\"}");
        assertEquals(202,deletion.status());String receipt=String.valueOf(deletion.jsonObject().get("receipt"));
        var status=http.get(cloud,"/account-deletions/"+receipt,null,null);
        assertEquals(200,status.status());assertEquals("DONE",status.jsonObject().get("state"));
        assertFalse(status.body().contains(env("FA_LIFECYCLE_USER","")));
        assertEquals(403,http.get(cloud,"/v1/accounts/me",freshToken,null).status());
        assertArrayEquals(original,Files.readAllBytes(local));
        E2EContext.evidence("34d-lifecycle","browserPKCE=true profile=200 export=200 logoutAll=202 oldDevices=403 reauth=200 deletion=202 status=DONE localData=unchanged");
    }
}
