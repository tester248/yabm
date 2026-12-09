package dev.yabm.cloud;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.yabm.backup.CloudTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * OneDrive implementation of {@link CloudTarget} via Microsoft Graph.
 *
 * <p>Uploads use a resumable upload session with 5 MiB chunks. Remote
 * conflict behavior is {@code replace}, so retrying the same filename never
 * leaves duplicates. Files live in the app folder ({@code /me/drive/special/approot}),
 * matching the {@code Files.ReadWrite.AppFolder} scope.
 */
public class OneDriveCloudTarget implements CloudTarget {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    static final int CHUNK_SIZE = 5 * 1024 * 1024;
    private static final String GRAPH = "https://graph.microsoft.com/v1.0/me/drive/special/approot";

    private final GraphTransport transport;
    private final TokenStore tokenStore;
    private final Path tokenPath;
    private final Supplier<TokenPair> tokenSupplier;
    private final int defaultKeep;
    private final String clientId;

    public OneDriveCloudTarget(GraphTransport transport, TokenStore tokenStore, Path tokenPath,
                               Supplier<TokenPair> tokenSupplier, int defaultKeep) {
        this(transport, tokenStore, tokenPath, tokenSupplier, defaultKeep, "");
    }

    public OneDriveCloudTarget(GraphTransport transport, TokenStore tokenStore, Path tokenPath,
                               Supplier<TokenPair> tokenSupplier, int defaultKeep, String clientId) {
        this.transport = transport;
        this.tokenStore = tokenStore;
        this.tokenPath = tokenPath;
        this.tokenSupplier = tokenSupplier;
        this.defaultKeep = defaultKeep;
        this.clientId = clientId;
    }

    @Override
    public boolean upload(Path localFile, String remoteName) {
        TokenPair token = validToken();
        if (token == null) {
            LOGGER.warn("No valid OneDrive token; run /yabm link");
            return false;
        }
        try {
            long size = Files.size(localFile);
            String body = "{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}";
            GraphResponse session = transport.post(
                    GRAPH + ":/" + encodePath(remoteName) + ":/createUploadSession",
                    body, Map.of("Authorization", "Bearer " + token.accessToken(),
                            "Content-Type", "application/json"));
            if (!session.ok()) {
                LOGGER.warn("Upload session failed for {}: HTTP {}", remoteName, session.statusCode());
                return false;
            }
            String uploadUrl = JsonParser.parseString(session.body()).getAsJsonObject()
                    .get("uploadUrl").getAsString();

            try (var in = Files.newInputStream(localFile)) {
                long offset = 0;
                byte[] buffer = new byte[CHUNK_SIZE];
                while (offset < size) {
                    int read = readFully(in, buffer, (int) Math.min(CHUNK_SIZE, size - offset));
                    if (read <= 0) {
                        throw new IllegalStateException("Unexpected EOF while uploading " + localFile);
                    }
                    GraphResponse chunk = transport.put(uploadUrl, java.util.Arrays.copyOf(buffer, read),
                            Map.of("Content-Range", "bytes " + offset + "-" + (offset + read - 1) + "/" + size));
                    if (chunk.statusCode() == 401) {
                        TokenPair refreshed = refreshToken();
                        if (refreshed == null) {
                            return false;
                        }
                        chunk = transport.put(uploadUrl, java.util.Arrays.copyOf(buffer, read),
                                Map.of("Content-Range", "bytes " + offset + "-" + (offset + read - 1) + "/" + size));
                    }
                    if (chunk.statusCode() < 200 || chunk.statusCode() >= 300) {
                        LOGGER.warn("Chunk upload failed at offset {}: HTTP {}", offset, chunk.statusCode());
                        return false;
                    }
                    offset += read;
                }
            }
            LOGGER.info("Uploaded {} to OneDrive app folder", remoteName);
            return true;
        } catch (Exception e) {
            LOGGER.warn("Upload of {} failed: {}", remoteName, e.getMessage());
            return false;
        }
    }

    @Override
    public void deleteRemote(String remoteName) {
        TokenPair token = validToken();
        if (token == null) {
            return;
        }
        String id = remoteId(remoteName, token);
        if (id == null) {
            return;
        }
        transport.delete(GRAPH + "/items/" + id,
                Map.of("Authorization", "Bearer " + token.accessToken()));
    }

    @Override
    public List<String> listRemoteNames() {
        TokenPair token = validToken();
        if (token == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        String url = GRAPH + "/children?$select=name,id&$top=200";
        while (url != null) {
            GraphResponse res = transport.get(url,
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (!res.ok()) {
                LOGGER.warn("Listing app folder failed: HTTP {}", res.statusCode());
                break;
            }
            JsonObject page = JsonParser.parseString(res.body()).getAsJsonObject();
            for (var el : page.getAsJsonArray("value")) {
                names.add(el.getAsJsonObject().get("name").getAsString());
            }
            url = page.has("@odata.nextLink") ? page.get("@odata.nextLink").getAsString() : null;
        }
        return names;
    }

    /** Deletes the oldest remote archives beyond {@code keep}. */
    public void prune(int keep) {
        List<String> names = new ArrayList<>();
        for (String name : listRemoteNames()) {
            if (epochOf(name) != Long.MIN_VALUE) {
                names.add(name);
            }
        }
        names.sort(Comparator.comparingLong(OneDriveCloudTarget::epochOf).reversed());
        for (String old : names.subList(Math.min(keep, names.size()), names.size())) {
            deleteRemote(old);
            LOGGER.info("Pruned remote backup {}", old);
        }
    }

    static long epochOf(String name) {
        String prefix = "yabm-";
        if (name.startsWith(prefix) && name.endsWith(".zip")) {
            try {
                return Long.parseLong(name.substring(prefix.length(), name.length() - 4));
            } catch (NumberFormatException ignored) {
            }
        }
        return Long.MIN_VALUE;
    }

    private String remoteId(String remoteName, TokenPair token) {
        String url = GRAPH + "/children?$select=name,id&$top=200";
        Map<String, String> ids = new LinkedHashMap<>();
        while (url != null) {
            GraphResponse res = transport.get(url,
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (!res.ok()) {
                return null;
            }
            JsonObject page = JsonParser.parseString(res.body()).getAsJsonObject();
            JsonArray value = page.getAsJsonArray("value");
            for (var el : value) {
                JsonObject o = el.getAsJsonObject();
                ids.put(o.get("name").getAsString(), o.get("id").getAsString());
            }
            url = page.has("@odata.nextLink") ? page.get("@odata.nextLink").getAsString() : null;
        }
        return ids.get(remoteName);
    }

    private TokenPair validToken() {
        TokenPair t = tokenSupplier.get();
        if (t == null) {
            return null;
        }
        if (t.expiresAtEpochMillis() > System.currentTimeMillis() + 60_000) {
            return t;
        }
        return refreshToken();
    }

    private TokenPair refreshToken() {
        TokenPair old = tokenSupplier.get();
        if (old == null || old.refreshToken().isEmpty()) {
            return null;
        }
        try {
            TokenPair fresh = new OAuthDeviceFlow().refresh(clientId, old, transport);
            tokenStore.save(tokenPath, fresh);
            LOGGER.info("Refreshed OneDrive token");
            return fresh;
        } catch (Exception e) {
            LOGGER.warn("Token refresh failed: {}", e.getMessage());
            return null;
        }
    }

    private static String encodePath(String name) {
        return name.replace(" ", "%20");
    }

    private static int readFully(java.io.InputStream in, byte[] buf, int len) throws java.io.IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(buf, total, len - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }
}
