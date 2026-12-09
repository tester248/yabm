package dev.yabm.cloud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Microsoft identity platform device-code OAuth flow (public client).
 * Endpoints use the {@code common} tenant so personal Microsoft accounts work.
 */
public class OAuthDeviceFlow {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final String DEVICE_CODE_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode";
    private static final String TOKEN_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    private static final String SCOPE_APP_FOLDER = "offline_access Files.ReadWrite.AppFolder";
    private static final long POLL_TIMEOUT_MS = 15 * 60_000L;
    private static final long POLL_INTERVAL_MS = 5_000L;

    /** The OAuth scope required for a given storage mode. */
    public static String scopeFor(String storage) {
        return ("drive".equals(storage) || "shared".equals(storage))
                ? "offline_access Files.ReadWrite"
                : SCOPE_APP_FOLDER;
    }

    public record DeviceCodeSession(String deviceCode, String userCode, String verificationUri,
                                    int expiresInSeconds, int intervalSeconds) {
    }

    public DeviceCodeSession startDeviceCode(String clientId, GraphTransport transport) {
        return startDeviceCode(clientId, transport, SCOPE_APP_FOLDER);
    }

    public DeviceCodeSession startDeviceCode(String clientId, GraphTransport transport, String scope) {
        String body = "client_id=" + enc(clientId) + "&scope=" + enc(scope);
        GraphResponse res = transport.post(DEVICE_CODE_URL, body,
                Map.of("Content-Type", "application/x-www-form-urlencoded"));
        if (!res.ok()) {
            throw new IllegalStateException("Device code request failed: HTTP " + res.statusCode());
        }
        JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
        return new DeviceCodeSession(
                o.get("device_code").getAsString(),
                o.get("user_code").getAsString(),
                o.get("verification_uri").getAsString(),
                o.has("expires_in") ? o.get("expires_in").getAsInt() : 900,
                o.has("interval") ? o.get("interval").getAsInt() : 5
        );
    }

    /** Polls the token endpoint until the user completes sign-in or the code expires. */
    public TokenPair pollForToken(String clientId, DeviceCodeSession session, GraphTransport transport) {
        long deadline = System.currentTimeMillis() + Math.min(POLL_TIMEOUT_MS,
                session.expiresInSeconds() * 1000L);
        String body = "grant_type=urn:ietf:params:oauth:grant-type:device_code"
                + "&client_id=" + enc(clientId)
                + "&device_code=" + enc(session.deviceCode());

        while (System.currentTimeMillis() < deadline) {
            GraphResponse res = transport.post(TOKEN_URL, body,
                    Map.of("Content-Type", "application/x-www-form-urlencoded"));
            if (res.ok()) {
                return parseToken(res.body());
            }
            if (res.body().contains("\"authorization_pending\"")) {
                sleep(Math.min(POLL_INTERVAL_MS, (long) session.intervalSeconds() * 1000));
                continue;
            }
            if (res.body().contains("\"slow_down\"")) {
                sleep(POLL_INTERVAL_MS * 2);
                continue;
            }
            throw new IllegalStateException("Device code token polling failed: " + res.body());
        }
        throw new IllegalStateException("Device code expired before sign-in completed");
    }

    public TokenPair refresh(String clientId, TokenPair old, GraphTransport transport) {
        String body = "grant_type=refresh_token"
                + "&client_id=" + enc(clientId)
                + "&refresh_token=" + enc(old.refreshToken());
        GraphResponse res = transport.post(TOKEN_URL, body,
                Map.of("Content-Type", "application/x-www-form-urlencoded"));
        if (!res.ok()) {
            throw new IllegalStateException("Token refresh failed: HTTP " + res.statusCode());
        }
        TokenPair fresh = parseToken(res.body());
        if (fresh.refreshToken().isEmpty()) {
            fresh = new TokenPair(fresh.accessToken(), old.refreshToken(),
                    fresh.expiresAtEpochMillis());
        }
        return fresh;
    }

    private TokenPair parseToken(String body) {
        JsonObject o = JsonParser.parseString(body).getAsJsonObject();
        long expiresIn = o.has("expires_in") ? o.get("expires_in").getAsLong() : 3600;
        String refresh = o.has("refresh_token") ? o.get("refresh_token").getAsString() : "";
        return new TokenPair(
                o.get("access_token").getAsString(),
                refresh,
                System.currentTimeMillis() + expiresIn * 1000L
        );
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while polling for token", e);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
