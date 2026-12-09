package dev.yabm.cloud;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OAuthDeviceFlowTest {

    @TempDir
    Path tmp;

    static class StubTransport implements GraphTransport {
        Deque<GraphResponse> queued = new ArrayDeque<>();
        String lastUrl;
        String lastBody;

        public GraphResponse post(String url, String body, Map<String, String> headers) {
            lastUrl = url;
            lastBody = body;
            return queued.isEmpty() ? new GraphResponse(400, "{}") : queued.poll();
        }

        public GraphResponse put(String url, byte[] body, Map<String, String> headers) {
            return new GraphResponse(400, "{}");
        }

        public GraphResponse get(String url, Map<String, String> headers) {
            return new GraphResponse(400, "{}");
        }

        public GraphResponse delete(String url, Map<String, String> headers) {
            return new GraphResponse(400, "{}");
        }
    }

    @Test
    void deviceCodeUrlAndCodeReported() {
        StubTransport t = new StubTransport();
        t.queued.add(new GraphResponse(200, """
                {"device_code":"dc123","user_code":"ABCD-EFGH",
                 "verification_uri":"https://microsoft.com/devicelogin",
                 "expires_in":900,"interval":5}
                """));
        OAuthDeviceFlow.DeviceCodeSession s = new OAuthDeviceFlow().startDeviceCode("client-1", t);
        assertEquals("dc123", s.deviceCode());
        assertEquals("ABCD-EFGH", s.userCode());
        assertEquals("https://microsoft.com/devicelogin", s.verificationUri());
        assertTrue(t.lastUrl.contains("devicecode"));
    }

    @Test
    void pollsUntilTokenArrives() {
        StubTransport t = new StubTransport();
        t.queued.add(new GraphResponse(400, """
                {"error":"authorization_pending"}
                """));
        t.queued.add(new GraphResponse(200, """
                {"access_token":"at1","refresh_token":"rt1","expires_in":3600,"token_type":"Bearer"}
                """));
        OAuthDeviceFlow flow = new OAuthDeviceFlow();
        OAuthDeviceFlow.DeviceCodeSession s = new OAuthDeviceFlow.DeviceCodeSession(
                "dc", "code", "uri", 900, 5);
        TokenPair pair = flow.pollForToken("client-1", s, t);
        assertEquals("at1", pair.accessToken());
        assertEquals("rt1", pair.refreshToken());
        assertTrue(pair.expiresAtEpochMillis() > System.currentTimeMillis());
    }

    @Test
    void refreshExchangesRefreshToken() {
        StubTransport t = new StubTransport();
        t.queued.add(new GraphResponse(200, """
                {"access_token":"at2","refresh_token":"rt2","expires_in":3600}
                """));
        TokenPair old = new TokenPair("expired", "rt1", 0);
        TokenPair fresh = new OAuthDeviceFlow().refresh("client-1", old, t);
        assertEquals("at2", fresh.accessToken());
        assertEquals("rt2", fresh.refreshToken());
        assertTrue(t.lastBody.contains("grant_type=refresh_token"));
        assertTrue(t.lastBody.contains("refresh_token=rt1"));
    }

    @Test
    void refreshKeepsOldRefreshTokenWhenResponseOmitsIt() {
        StubTransport t = new StubTransport();
        t.queued.add(new GraphResponse(200, """
                {"access_token":"at2","expires_in":3600}
                """));
        TokenPair old = new TokenPair("expired", "rt1", 0);
        TokenPair fresh = new OAuthDeviceFlow().refresh("client-1", old, t);
        assertEquals("at2", fresh.accessToken());
        assertEquals("rt1", fresh.refreshToken(), "omitted refresh_token must not erase the old one");
    }

    @Test
    void tokenFileWrittenWith0600Perms() throws Exception {
        Path p = tmp.resolve("onedrive-token.json");
        TokenPair pair = new TokenPair("at", "rt", 123L);
        new TokenStore().save(p, pair);
        assertEquals(Optional.of(pair), new TokenStore().load(p));
        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(p);
        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms);
    }
}
