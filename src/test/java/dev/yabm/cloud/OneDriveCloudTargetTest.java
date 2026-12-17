package dev.yabm.cloud;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OneDriveCloudTargetTest {

    private static final String GRAPH = "https://graph.microsoft.com/v1.0";

    @TempDir
    Path tmp;

    Path zip;
    RecordingTransport transport;
    TokenPair token;
    TokenStore store;
    Path tokenPath;

    @BeforeEach
    void setUp() throws Exception {
        zip = tmp.resolve("yabm-1797084194191.zip");
        Files.write(zip, new byte[11 * 1024 * 1024]); // 11 MiB -> 3 chunks of 5 MiB
        transport = new RecordingTransport();
        tokenPath = tmp.resolve("token.json");
        store = new TokenStore();
        token = new TokenPair("at", "rt", Long.MAX_VALUE);
        store.save(tokenPath, token);
    }

    private OneDriveCloudTarget target(List<String> remote) {
        return target(remote, "approot", "", "");
    }

    private OneDriveCloudTarget target(List<String> remote, String storage, String folder) {
        return target(remote, storage, folder, "");
    }

    private OneDriveCloudTarget target(List<String> remote, String storage, String folder, String shareUrl) {
        transport.remoteNames = new ArrayList<>(remote);
        return new OneDriveCloudTarget(transport, store, tokenPath, () -> token, 3,
                "client-id", storage, folder, shareUrl);
    }

    @Test
    void uploadSplitsIntoChunksAndCompletes() {
        OneDriveCloudTarget t = target(List.of());
        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));

        assertEquals(List.of("0-5242879", "5242880-10485759", "10485760-11534335"),
                transport.putRanges);
        assertTrue(transport.putRanges.size() < 2 || transport.lastPutHadSession, "chunks go to session URL");
        assertEquals(11L * 1024 * 1024, transport.putBodies.stream().mapToLong(b -> b.length).sum(),
                "upload must send the full file body");
        assertTrue(transport.remoteNames.contains("yabm-1797084194191.zip"));
    }

    @Test
    void conflictReplaceDoesNotDuplicate() {
        OneDriveCloudTarget t = target(List.of("yabm-1797084194191.zip"));
        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertEquals(1, transport.remoteNames.stream().filter(n -> n.equals("yabm-1797084194191.zip")).count());
        assertTrue(transport.createSessionBody.contains("replace"));
    }

    @Test
    void listParsesPagedChildren() {
        transport.listBodies.add("""
                {"value":[{"name":"yabm-1.zip","id":"i1"},{"name":"yabm-2.zip","id":"i2"}],
                 "@odata.nextLink":"https://graph.microsoft.com/next"}
                """);
        transport.listBodies.add("""
                {"value":[{"name":"yabm-3.zip","id":"i3"}]}
                """);
        OneDriveCloudTarget t = target(List.of());
        List<String> names = t.listRemoteNames();
        assertEquals(List.of("yabm-1.zip", "yabm-2.zip", "yabm-3.zip"), names);
        assertEquals(2, transport.getCalls);
    }

    @Test
    void pruneKeepsNewestN() {
        OneDriveCloudTarget t = target(List.of(
                "yabm-1797084194191.zip", "yabm-1797084195191.zip", "yabm-1797084196191.zip", "yabm-1797084197191.zip", "yabm-1797084198191.zip"));
        t.prune(3);
        assertEquals(List.of("yabm-1797084195191.zip", "yabm-1797084194191.zip"), transport.deleted);
        assertEquals(List.of("yabm-1797084196191.zip", "yabm-1797084197191.zip", "yabm-1797084198191.zip"), transport.remoteNames);
    }

    @Test
    void pruneIgnoresForeignFiles() {
        OneDriveCloudTarget t = target(List.of(
                "yabm-1797084194191.zip", "yabm-1797084195191.zip", "yabm-1797084196191.zip", "notes.txt"));
        t.prune(2);
        assertEquals(List.of("yabm-1797084194191.zip"), transport.deleted);
        assertTrue(transport.remoteNames.contains("notes.txt"), "foreign files must never be pruned");
    }

    @Test
    void deleteRemoteById() {
        transport.ids.put("yabm-1797084194191.zip", "item-1");
        OneDriveCloudTarget t = target(List.of("yabm-1797084194191.zip"));
        t.deleteRemote("yabm-1797084194191.zip");
        assertTrue(transport.deletedUrls.stream().anyMatch(u -> u.contains("item-1")));
        assertFalse(transport.remoteNames.contains("yabm-1797084194191.zip"));
    }

    @Test
    void missingTokenReturnsFalse() {
        transport.remoteNames = new ArrayList<>();
        OneDriveCloudTarget t = new OneDriveCloudTarget(transport, store, tokenPath, () -> null, 3,
                "client-id", "approot", "", "");
        assertFalse(t.upload(zip, "yabm-1797084194191.zip"));
    }

    @Test
    void approotSubfolderTargetsAppFolderPath() {
        OneDriveCloudTarget t = target(List.of(), "approot", "season2/backups");
        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/me/drive/special/approot:/season2/backups/yabm-1797084194191.zip:/createUploadSession")),
                "upload session must target approot subfolder: " + transport.urls);
    }

    @Test
    void driveModeTargetsDriveRootAndCreatesFolders() {
        OneDriveCloudTarget t = target(List.of(), "drive", "Documents/Minecraft");
        transport.children404.add(GRAPH + "/me/drive/root:/Documents:/children?$select=name,id&$top=1");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));

        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/me/drive/root:/Documents/Minecraft/yabm-1797084194191.zip:/createUploadSession")),
                "upload session must target drive path: " + transport.urls);
        assertTrue(transport.createdFolders.stream().anyMatch(f -> f.contains("\"name\":\"Minecraft\"")),
                "missing drive folder should be created: " + transport.createdFolders);
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains("/me/drive/root:/children")),
                "folder creation parent should be probed: " + transport.urls);
    }

    @Test
    void sharedModeResolvesSharedWithMe() {
        transport.sharedWithMeBody = """
                {"value":[{"id":"top1","remoteItem":{"id":"sh1","name":"My SMP Backups",
                 "parentReference":{"driveId":"d1"}}}]}
                """;
        OneDriveCloudTarget t = target(List.of(), "shared", "My SMP Backups");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains("/me/drive/sharedWithMe")),
                "shared folder must be resolved via sharedWithMe: " + transport.urls);
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/sh1:/yabm-1797084194191.zip:/createUploadSession")),
                "upload session must target the shared folder: " + transport.urls);

        List<String> names = t.listRemoteNames();
        assertEquals(List.of("yabm-1797084194191.zip"), names);
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/sh1/children")),
                "children must be listed from the shared folder: " + transport.urls);

        t.deleteRemote("yabm-1797084194191.zip");
        assertTrue(transport.deletedUrls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/id-yabm-1797084194191.zip")),
                "delete must target the shared drive item: " + transport.deletedUrls);
    }

    @Test
    void sharedModeFallsBackToLocalShareIdWhenDriveRouteProbeFails() {
        transport.sharedWithMeBody = """
                {"value":[{"id":"top1","remoteItem":{"id":"sh1","name":"My Backups Folder",
                 "parentReference":{"driveId":"d1"}}}]}
                """;
        transport.probe404.add(GRAPH + "/drives/d1/items/sh1/children?$select=name,id&$top=1");
        OneDriveCloudTarget t = target(List.of(), "shared", "My Backups Folder");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/me/drive/items/top1:/yabm-1797084194191.zip:/createUploadSession")),
                "upload must fall back to the share binding route: " + transport.urls);

        assertEquals(List.of("yabm-1797084194191.zip"), t.listRemoteNames());
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/me/drive/items/top1/children")),
                "children must be listed via the share binding route: " + transport.urls);

        // Child items live in the sharer's drive; delete still targets it.
        t.deleteRemote("yabm-1797084194191.zip");
        assertTrue(transport.deletedUrls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/id-yabm-1797084194191.zip")),
                "delete must target the sharer's drive item: " + transport.deletedUrls);
    }

    @Test
    void sharedModeFallsBackToOwnerDrivePathWhenShareBindingIdsRejected() {
        transport.sharedWithMeBody = """
                {"value":[{"id":"0000000000000000!s4288fcda6c03491494bf926cbcbc47fd",
                 "remoteItem":{"id":"0000000000000000!s4288fcda6c03491494bf926cbcbc47fd",
                 "name":"My Backups Folder",
                 "parentReference":{"driveId":"0000000000000000",
                                    "path":"/drive/root:/Documents/Data/Backups"}}}]}
                """;
        transport.probe404.add(GRAPH + "/drives/0000000000000000/items/"
                + "0000000000000000!s4288fcda6c03491494bf926cbcbc47fd"
                + "/children?$select=name,id&$top=1");
        transport.probe404.add(GRAPH + "/me/drive/items/"
                + "0000000000000000!s4288fcda6c03491494bf926cbcbc47fd"
                + ":/children?$select=name,id&$top=1");
        OneDriveCloudTarget t = target(List.of(), "shared", "My Backups Folder");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/0000000000000000/root:/Documents/Data/Backups"
                                + "/My%20Backups%20Folder"
                                + "/yabm-1797084194191.zip:/createUploadSession")),
                "upload must fall back to the owner-drive path route: " + transport.urls);

        assertEquals(List.of("yabm-1797084194191.zip"), t.listRemoteNames());
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/0000000000000000/root:/Documents/Data/Backups"
                                + "/My%20Backups%20Folder:/children")),
                "children must be listed via the owner-drive path route: " + transport.urls);

        t.deleteRemote("yabm-1797084194191.zip");
        assertTrue(transport.deletedUrls.stream().anyMatch(u -> u.contains(
                        "/drives/0000000000000000/items/id-yabm-1797084194191.zip")),
                "delete must target the sharer's drive item: " + transport.deletedUrls);
    }

    @Test
    void sharedModeResolvesViaShareLink() {
        transport.sharesBody = """
                {"id":"it1","name":"My Backups Folder",
                 "parentReference":{"driveId":"d1","path":"/drive/root:/Documents/Data/Backups"}}
                """;
        OneDriveCloudTarget t = target(List.of(), "shared", "",
                "https://onedrive.live.com/shared?id=abc123");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains("/shares/u!") && u.endsWith("/driveItem")),
                "share link must be resolved via /shares/u!.../driveItem: " + transport.urls);
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/it1:/yabm-1797084194191.zip:/createUploadSession")),
                "upload must target the folder resolved from the share link: " + transport.urls);

        assertEquals(List.of("yabm-1797084194191.zip"), t.listRemoteNames());

        t.deleteRemote("yabm-1797084194191.zip");
        assertTrue(transport.deletedUrls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/items/id-yabm-1797084194191.zip")),
                "delete must target the sharer's drive item: " + transport.deletedUrls);
    }

    @Test
    void invalidShareLinkFailsGracefully() {
        transport.sharesBody = null;
        transport.sharesStatus = 404;
        OneDriveCloudTarget t = target(List.of(), "shared", "",
                "https://onedrive.live.com/shared?id=bad");
        assertFalse(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(t.listRemoteNames().isEmpty());
    }

    @Test
    void shareLinkWithPercentEscapesIsDecodedBeforeEncoding() {
        transport.sharesBody = """
                {"id":"it1","name":"My Backups Folder",
                 "parentReference":{"driveId":"d1","path":"/drive/root:/Documents/Data/Backups"}}
                """;
        OneDriveCloudTarget t = target(List.of(), "shared", "",
                "https://onedrive.live.com/shared?id=%2Fpersonal%2F0000000000000000%2FDocuments"
                        + "%2FData%2FBackups&listurl=%2Fpersonal%2F0000000000000000");
        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        String sharesCall = transport.urls.stream()
                .filter(u -> u.contains("/shares/"))
                .findFirst().orElse("");
        assertTrue(sharesCall.contains("/shares/"), "must call /shares: " + transport.urls);
        // Compare against base64url of the *decoded* canonical URL.
        String canonical = "https://onedrive.live.com/shared?id=/personal/0000000000000000/Documents"
                + "/Data/Backups&listurl=/personal/0000000000000000";
        String expectedB64 = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(sharesCall.contains("/shares/u!" + expectedB64 + "/driveItem"),
                "expected u! + base64url of decoded URL: " + sharesCall);
    }

    @Test
    void shareLinkFailureFallsBackToNameRoute() {
        transport.sharesBody = null;
        transport.sharesStatus = 400;
        transport.sharedWithMeBody = """
                {"value":[{"id":"top1","remoteItem":{"id":"sh1","name":"My Backups Folder",
                 "parentReference":{"driveId":"d1","path":"/drive/root:/Documents/Data/Backups"}}}]}
                """;
        transport.probe404.add(GRAPH + "/drives/d1/items/sh1/children?$select=name,id&$top=1");
        transport.probe404.add(GRAPH + "/me/drive/items/top1/children?$select=name,id&$top=1");
        // In production both the share link and the folder name are usually set.
        OneDriveCloudTarget t = target(List.of(), "shared", "My Backups Folder",
                "https://onedrive.live.com/shared?id=bad");

        assertTrue(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(transport.urls.stream().anyMatch(u -> u.contains(
                        "/drives/d1/root:/Documents/Data/Backups"
                                + "/My%20Backups%20Folder"
                                + "/yabm-1797084194191.zip:/createUploadSession")),
                "must fall back to owner-drive path route: " + transport.urls);
    }

    @Test
    void sharedFolderMissingFailsGracefully() {
        transport.sharedWithMeBody = """
                {"value":[{"remoteItem":{"id":"sh9","name":"Other Folder",
                 "parentReference":{"driveId":"d9"}}}]}
                """;
        OneDriveCloudTarget t = target(List.of(), "shared", "No Such Folder");
        assertFalse(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(t.listRemoteNames().isEmpty());
    }

    @Test
    void sharedFolderUnreachableOnBothRoutesFailsGracefully() {
        transport.sharedWithMeBody = """
                {"value":[{"id":"top1","remoteItem":{"id":"sh1","name":"My SMP Backups",
                 "parentReference":{"driveId":"d1"}}}]}
                """;
        transport.probe404.add(GRAPH + "/drives/d1/items/sh1/children?$select=name,id&$top=1");
        transport.probe404.add(GRAPH + "/me/drive/items/top1/children?$select=name,id&$top=1");
        OneDriveCloudTarget t = target(List.of(), "shared", "My SMP Backups");
        assertFalse(t.upload(zip, "yabm-1797084194191.zip"));
        assertTrue(t.listRemoteNames().isEmpty());
    }

    @Test
    void targetLabelReflectsModeAndFolder() {
        assertEquals("approot/", target(List.of()).targetLabel());
        assertEquals("drive/Documents/Minecraft",
                target(List.of(), "drive", "Documents/Minecraft").targetLabel());
        assertEquals("shared/My SMP Backups",
                target(List.of(), "shared", "My SMP Backups").targetLabel());
    }

    static class RecordingTransport implements GraphTransport {
        List<String> remoteNames = new ArrayList<>();
        Map<String, String> ids = new HashMap<>();
        List<String> putRanges = new ArrayList<>();
        List<byte[]> putBodies = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        List<String> deletedUrls = new ArrayList<>();
        List<String> listBodies = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        List<String> createdFolders = new ArrayList<>();
        java.util.Set<String> children404 = new java.util.HashSet<>();
        java.util.Set<String> probe404 = new java.util.HashSet<>();
        String sharedWithMeBody = null;
        String sharesBody = null;
        int sharesStatus = 200;
        int getCalls = 0;
        boolean lastPutHadSession = false;
        String createSessionBody = "";

        public GraphResponse post(String url, String body, Map<String, String> headers) {
            urls.add(url);
            if (url.contains("/shares/")) {
                return new GraphResponse(sharesStatus, sharesBody != null ? sharesBody : "{}");
            }
            if (url.contains("createUploadSession")) {
                createSessionBody = body;
                return new GraphResponse(200, "{\"uploadUrl\":\"https://upload.example/session-1\"}");
            }
            if (url.contains("children")) {
                createdFolders.add(body);
                return new GraphResponse(201, "{\"id\":\"folder-1\"}");
            }
            return new GraphResponse(200, "{}");
        }

        public GraphResponse put(String url, byte[] body, Map<String, String> headers) {
            urls.add(url);
            lastPutHadSession = url.startsWith("https://upload.example/");
            putBodies.add(body);
            String range = headers.getOrDefault("Content-Range", "");
            putRanges.add(range.replaceAll("bytes (\\d+-\\d+)/.*", "$1"));
            if (putRanges.size() == 3) {
                String name = "yabm-1797084194191.zip";
                remoteNames.remove(name);
                remoteNames.add(name);
                ids.put(name, "id-" + name);
                return new GraphResponse(201, "{\"id\":\"id-" + name + "\"}");
            }
            return new GraphResponse(202, "{}");
        }

        public GraphResponse get(String url, Map<String, String> headers) {
            urls.add(url);
            if (url.contains("/shares/")) {
                return new GraphResponse(sharesStatus, sharesBody != null ? sharesBody : "{}");
            }
            if (url.contains("sharedWithMe")) {
                return new GraphResponse(200, sharedWithMeBody != null ? sharedWithMeBody : "{\"value\":[]}");
            }
            if (children404.contains(url) || probe404.contains(url)) {
                return new GraphResponse(404, "{}");
            }
            if (getCalls < listBodies.size()) {
                return new GraphResponse(200, listBodies.get(getCalls++));
            }
            // Synthesize a single page from remoteNames so list/prune/delete flows work.
            StringBuilder sb = new StringBuilder("{\"value\":[");
            boolean first = true;
            for (String name : remoteNames) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append("{\"name\":\"").append(name)
                        .append("\",\"id\":\"").append(ids.getOrDefault(name, "id-" + name)).append("\"}");
            }
            sb.append("]}");
            getCalls++;
            return new GraphResponse(200, sb.toString());
        }

        public GraphResponse delete(String url, Map<String, String> headers) {
            urls.add(url);
            deletedUrls.add(url);
            for (String name : new ArrayList<>(remoteNames)) {
                String id = ids.getOrDefault(name, "id-" + name);
                if (url.contains(id)) {
                    remoteNames.remove(name);
                    deleted.add(name);
                }
            }
            return new GraphResponse(204, "");
        }
    }
}
