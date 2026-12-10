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
 * <p>Three storage modes are supported, selected by configuration:
 * <ul>
 *   <li>{@code approot} (default) — files live inside the app folder
 *       ({@code /me/drive/special/approot}), with an optional sub-path.
 *       Scope: {@code Files.ReadWrite.AppFolder}.</li>
 *   <li>{@code drive} — files live under any absolute path in the user's
 *       drive ({@code /me/drive/root:/...}). Scope: {@code Files.ReadWrite},
 *       which is drive-wide by definition.</li>
 *   <li>{@code shared} — files live in a folder shared with the user,
 *       resolved via {@code /me/drive/sharedWithMe}. Scope:
 *       {@code Files.ReadWrite}.</li>
 * </ul>
 *
 * <p>Uploads use a resumable upload session with 5 MiB chunks. Conflict
 * behavior is {@code replace}, so retrying the same filename never leaves
 * duplicates. Non-shared target folders are created on demand.
 */
public class OneDriveCloudTarget implements CloudTarget {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    static final int CHUNK_SIZE = 5 * 1024 * 1024;
    private static final String GRAPH = "https://graph.microsoft.com/v1.0";
    private static final String APPROOT = GRAPH + "/me/drive/special/approot";
    private static final String DRIVE_ROOT = GRAPH + "/me/drive/root";

    private final GraphTransport transport;
    private final TokenStore tokenStore;
    private final Path tokenPath;
    private final Supplier<TokenPair> tokenSupplier;
    private final int defaultKeep;
    private final String clientId;
    private final String storageMode;
    private final String folder;

    private volatile SharedLoc sharedLoc;

    public OneDriveCloudTarget(GraphTransport transport, TokenStore tokenStore, Path tokenPath,
                               Supplier<TokenPair> tokenSupplier, int defaultKeep, String clientId,
                               String storageMode, String folder) {
        this.transport = transport;
        this.tokenStore = tokenStore;
        this.tokenPath = tokenPath;
        this.tokenSupplier = tokenSupplier;
        this.defaultKeep = defaultKeep;
        this.clientId = clientId;
        this.storageMode = storageMode == null || storageMode.isBlank() ? "approot" : storageMode;
        this.folder = folder == null ? "" : folder;
        this.sharedLoc = null;
    }

    public String storageMode() {
        return storageMode;
    }

    public String folder() {
        return folder;
    }

    /** Human-readable target label, e.g. "drive/Documents/Minecraft". */
    public String targetLabel() {
        return storageMode + "/" + folder;
    }

    @Override
    public boolean upload(Path localFile, String remoteName) {
        TokenPair token = validToken();
        if (token == null) {
            LOGGER.warn("No valid OneDrive token; run /yabm link");
            return false;
        }
        try {
            ensureFolderTree(token);
            long size = Files.size(localFile);
            String body = "{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}";
            GraphResponse session = transport.post(
                    uploadSessionUrl(remoteName, token), body,
                    Map.of("Authorization", "Bearer " + token.accessToken(),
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
            LOGGER.info("Uploaded {} to OneDrive ({})", remoteName, targetLabel());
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
        String url = deleteUrl(id, token);
        if (url == null) {
            return;
        }
        transport.delete(url,
                Map.of("Authorization", "Bearer " + token.accessToken()));
    }

    @Override
    public List<String> listRemoteNames() {
        TokenPair token = validToken();
        if (token == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        String url = childrenUrl(token);
        if (url == null) {
            return List.of();
        }
        while (url != null) {
            GraphResponse res = transport.get(url,
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (!res.ok()) {
                LOGGER.warn("Listing OneDrive target failed: HTTP {}", res.statusCode());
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

    /** The URL listing children of the configured target folder; null if unresolvable. */
    private String childrenUrl(TokenPair token) {
        if ("shared".equals(storageMode)) {
            ShareAddress address = ensureSharedAddress(token);
            return address == null ? null : GRAPH + address.itemAddress()
                    + ":/children?$select=name,id&$top=200";
        }
        String base = "drive".equals(storageMode) ? DRIVE_ROOT : APPROOT;
        return base + ":/" + (folder.isEmpty() ? "" : encodePath(folder) + ":/")
                + "children?$select=name,id&$top=200";
    }

    private String uploadSessionUrl(String remoteName, TokenPair token) {
        if ("shared".equals(storageMode)) {
            ShareAddress address = ensureSharedAddress(token);
            if (address == null) {
                throw new IllegalStateException("Shared folder not found: " + folder);
            }
            return GRAPH + address.itemAddress()
                    + ":/" + encodePath(remoteName) + ":/createUploadSession";
        }
        String base = "drive".equals(storageMode) ? DRIVE_ROOT : APPROOT;
        return base + ":/" + (folder.isEmpty() ? "" : encodePath(folder) + "/")
                + encodePath(remoteName) + ":/createUploadSession";
    }

    private String deleteUrl(String itemId, TokenPair token) {
        if ("shared".equals(storageMode)) {
            ShareAddress address = ensureSharedAddress(token);
            if (address == null) {
                return null;
            }
            if (address.ownerDriveId() != null && !address.ownerDriveId().isBlank()) {
                return GRAPH + "/drives/" + address.ownerDriveId() + "/items/" + itemId;
            }
            return GRAPH + "/me/drive/items/" + itemId;
        }
        return GRAPH + "/me/drive/items/" + itemId;
    }

    /** Creates missing target folders for non-shared modes. */
    private void ensureFolderTree(TokenPair token) {
        if ("shared".equals(storageMode) || folder.isEmpty()) {
            return;
        }
        String base = "drive".equals(storageMode) ? DRIVE_ROOT : APPROOT;
        String[] segments = folder.split("/");
        String prefix = "";
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            String parentBase = base + (prefix.isEmpty() ? "" : ":/" + encodePath(prefix));
            String probeUrl = parentBase + ":/children?$select=name,id&$top=1";
            GraphResponse probe = transport.get(probeUrl,
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (!probe.ok()) {
                String createUrl = parentBase + ":/children";
                String body = "{\"name\":\"" + segment + "\",\"folder\":{}}";
                GraphResponse create = transport.post(createUrl, body,
                        Map.of("Authorization", "Bearer " + token.accessToken(),
                                "Content-Type", "application/json"));
                if (!create.ok()) {
                    LOGGER.warn("Could not create folder {}: HTTP {}", segment, create.statusCode());
                }
            }
            prefix = prefix.isEmpty() ? segment : prefix + "/" + segment;
        }
    }

    private record SharedLoc(String driveId, String itemId, String topLevelId) {
    }

    /**
     * A reachable address for the shared folder. Two routes are possible and
     * are probed in order:
     * <ul>
     *   <li>the sharer's drive: {@code /drives/{driveId}/items/{itemId}}</li>
     *   <li>the share binding in our own drive: {@code /me/drive/items/{topLevelId}}</li>
     * </ul>
     * Personal-account shares sometimes only resolve through one of them.
     * {@code ownerDriveId} is the sharer's drive id; child item IDs live in
     * that drive regardless of which route is used.
     */
    private record ShareAddress(String itemAddress, String ownerDriveId) {
    }

    private volatile ShareAddress activeShareAddress;

    private SharedLoc resolveSharedLoc() {
        SharedLoc cached = sharedLoc;
        if (cached != null) {
            return cached;
        }
        TokenPair token = validToken();
        if (token == null) {
            return null;
        }
        try {
            GraphResponse res = transport.get(GRAPH + "/me/drive/sharedWithMe?$select=id,remoteItem",
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (!res.ok()) {
                LOGGER.warn("sharedWithMe lookup failed: HTTP {}", res.statusCode());
                return null;
            }
            JsonArray value = JsonParser.parseString(res.body()).getAsJsonObject()
                    .getAsJsonArray("value");
            List<String> available = new ArrayList<>();
            for (var el : value) {
                JsonObject o = el.getAsJsonObject();
                JsonObject remote = o.has("remoteItem") ? o.getAsJsonObject("remoteItem") : null;
                if (remote == null) {
                    continue;
                }
                String name = remote.has("name") ? remote.get("name").getAsString() : "";
                available.add(name);
                if (folder.equalsIgnoreCase(name)) {
                    String driveId = "";
                    String itemId = remote.has("id") ? remote.get("id").getAsString() : "";
                    if (remote.has("parentReference") && remote.getAsJsonObject("parentReference")
                            .has("driveId")) {
                        driveId = remote.getAsJsonObject("parentReference")
                                .get("driveId").getAsString();
                    }
                    String topLevelId = o.has("id") ? o.get("id").getAsString() : "";
                    sharedLoc = new SharedLoc(driveId, itemId, topLevelId);
                    return sharedLoc;
                }
            }
            LOGGER.warn("Shared folder '{}' not found; available: {}", folder, available);
            return null;
        } catch (Exception e) {
            LOGGER.warn("Could not resolve shared folder: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Returns a working address for the shared folder, probing candidate
     * routes against the Graph until one responds successfully. The result
     * is cached until the token changes.
     */
    private ShareAddress ensureSharedAddress(TokenPair token) {
        ShareAddress cached = activeShareAddress;
        if (cached != null) {
            return cached;
        }
        SharedLoc loc = resolveSharedLoc();
        if (loc == null) {
            return null;
        }
        List<String> candidates = new ArrayList<>();
        if (loc.driveId() != null && !loc.driveId().isBlank()
                && loc.itemId() != null && !loc.itemId().isBlank()) {
            candidates.add("/drives/" + loc.driveId() + "/items/" + loc.itemId());
        }
        if (loc.topLevelId() != null && !loc.topLevelId().isBlank()) {
            candidates.add("/me/drive/items/" + loc.topLevelId());
        }
        for (String candidate : candidates) {
            GraphResponse probe = transport.get(GRAPH + candidate + ":/children?$select=name,id&$top=1",
                    Map.of("Authorization", "Bearer " + token.accessToken()));
            if (probe.ok()) {
                activeShareAddress = new ShareAddress(candidate, loc.driveId());
                LOGGER.info("Shared folder '{}' reachable via {}", folder, candidate);
                return activeShareAddress;
            }
            LOGGER.warn("Shared folder probe failed for {}: HTTP {}", candidate, probe.statusCode());
        }
        LOGGER.warn("Shared folder '{}' not reachable via any route: {}", folder, candidates);
        return null;
    }

    private String remoteId(String remoteName, TokenPair token) {
        String url = childrenUrl(token);
        if (url == null) {
            return null;
        }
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
