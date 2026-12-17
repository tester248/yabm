package dev.yabm.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import dev.yabm.backup.BackupNamer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads and saves {@link YabmConfig} as JSON.
 * Missing or malformed files fall back to {@link YabmConfig#DEFAULTS} with a warning.
 */
public class ConfigManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final String DEFAULT_TEMPLATE = "/yabm-config-default.json";
    private static final Pattern KEY_LINE = Pattern.compile(
            "^\"([^\"]+)\"\\s*:\\s*(.*?)(,\\s*)?$");

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    public YabmConfig load(Path configPath) {
        try {
            if (!Files.isRegularFile(configPath)) {
                LOGGER.warn("Config {} missing; using defaults", configPath);
                return YabmConfig.DEFAULTS;
            }
            String text = Files.readString(configPath, StandardCharsets.UTF_8);
            JsonObject root = parseLenient(text);
            try {
                migrateIfNeeded(configPath, text, root);
            } catch (java.io.IOException migrationError) {
                LOGGER.warn("Could not migrate config {}: {}", configPath, migrationError.getMessage());
            }
            return parse(root);
        } catch (Exception e) {
            LOGGER.warn("Config {} unreadable; using defaults: {}", configPath, e.getMessage());
            return YabmConfig.DEFAULTS;
        }
    }

    private JsonObject parseLenient(String text) throws java.io.IOException {
        try (JsonReader reader = new JsonReader(new java.io.StringReader(text))) {
            reader.setLenient(true); // allow // and /* */ comments in the template
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    /**
     * If the existing config predates parameters added by newer versions, this
     * merges them into the file (with their documented defaults) while keeping
     * the user's values and the template comments. Unknown keys in the file
     * are preserved.
     */
    void migrateIfNeeded(Path configPath, String originalText, JsonObject user)
            throws java.io.IOException {
        String templateText = readTemplate();
        if (templateText == null) {
            return;
        }
        JsonObject template = parseLenient(templateText);

        Set<String> missing = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> e : template.entrySet()) {
            if (!user.has(e.getKey())) {
                missing.add(e.getKey());
            }
        }
        if (missing.isEmpty()) {
            return; // up to date; leave the file untouched
        }

        // Merged view: template defaults overridden by the user's values.
        JsonObject merged = template.deepCopy();
        List<Map.Entry<String, JsonElement>> extra = new ArrayList<>();
        for (String key : user.keySet()) {
            if (template.has(key)) {
                merged.add(key, user.get(key));
            } else {
                extra.add(new java.util.AbstractMap.SimpleEntry<>(key, user.get(key)));
            }
        }

        String updated = mergeIntoTemplate(templateText, merged);
        if (!extra.isEmpty()) {
            updated = appendExtraKeys(updated, extra);
        }
        Files.writeString(configPath, updated, StandardCharsets.UTF_8);
        LOGGER.info("Config {} migrated: added new parameters {}", configPath, missing);
    }

    private String readTemplate() {
        try (InputStream in = getClass().getResourceAsStream(DEFAULT_TEMPLATE)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("Could not read bundled config template: {}", e.getMessage());
            return null;
        }
    }

    /** Replaces each key's value in the commented template text. */
    private String mergeIntoTemplate(String templateText, JsonObject merged) {
        StringBuilder sb = new StringBuilder();
        for (String line : templateText.split("\n", -1)) {
            String trimmed = line.trim();
            Matcher m = KEY_LINE.matcher(trimmed);
            if (m.matches()) {
                String key = m.group(1);
                if (merged.has(key)) {
                    String indent = line.substring(0, line.length() - trimmed.length());
                    boolean hadComma = m.group(3) != null && !m.group(3).isEmpty();
                    sb.append(indent).append('"').append(key).append("\": ")
                            .append(render(merged.get(key)))
                            .append(hadComma ? "," : "")
                            .append('\n');
                    continue;
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** Renders a value, keeping arrays of primitives on one readable line. */
    private String render(JsonElement value) {
        if (value.isJsonArray()) {
            var array = value.getAsJsonArray();
            boolean primitives = !array.isEmpty();
            StringBuilder inline = new StringBuilder("[");
            for (JsonElement el : array) {
                if (!el.isJsonPrimitive()) {
                    primitives = false;
                    break;
                }
                if (inline.length() > 1) {
                    inline.append(", ");
                }
                inline.append(gson.toJson(el));
            }
            if (primitives) {
                return inline.append(']').toString();
            }
        }
        return gson.toJson(value);
    }

    /** Appends JSON keys not present in the template before the closing brace. */
    private String appendExtraKeys(String updated, List<Map.Entry<String, JsonElement>> extra) {
        int idx = updated.lastIndexOf('}');
        if (idx < 0) {
            return updated;
        }
        StringBuilder sb = new StringBuilder(updated.substring(0, idx));
        for (Map.Entry<String, JsonElement> e : extra) {
            sb.append(",\n  \"").append(e.getKey()).append("\": ")
                    .append(gson.toJson(e.getValue()));
        }
        return sb.append("\n}\n").toString();
    }

    /**
     * Writes the commented default config template (bundled resource) to
     * {@code configPath}, replacing an existing file if present. This is
     * used on first run so users get inline guidance for every field.
     */
    public void writeDefaultConfig(Path configPath) {
        try (InputStream in = getClass().getResourceAsStream(DEFAULT_TEMPLATE)) {
            if (in == null) {
                LOGGER.error("Bundled default config template {} missing", DEFAULT_TEMPLATE);
                return;
            }
            Files.createDirectories(configPath.getParent());
            Files.copy(in, configPath, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.info("Wrote default config {}", configPath);
        } catch (Exception e) {
            LOGGER.error("Failed to write default config {}: {}", configPath, e.getMessage());
        }
    }

    public void save(Path configPath, YabmConfig cfg) {
        try {
            Files.createDirectories(configPath.getParent());
            Files.writeString(configPath, gson.toJson(toJson(cfg)));
        } catch (Exception e) {
            LOGGER.error("Failed to write config {}: {}", configPath, e.getMessage());
        }
    }

    private YabmConfig parse(JsonObject root) {
        int interval = intOf(root, "intervalMinutes", YabmConfig.DEFAULTS.intervalMinutes());
        boolean onlyOnline = boolOf(root, "onlyWhenPlayersOnline", YabmConfig.DEFAULTS.onlyWhenPlayersOnline());
        Path backupDir = Path.of(stringOf(root, "backupDirectory", YabmConfig.DEFAULTS.backupDirectory().toString()));
        List<String> excludes = new ArrayList<>(YabmConfig.DEFAULTS.excludePaths());
        if (root.has("excludePaths") && root.get("excludePaths").isJsonArray()) {
            excludes.clear();
            for (JsonElement el : root.getAsJsonArray("excludePaths")) {
                excludes.add(el.getAsString());
            }
        }
        boolean upload = boolOf(root, "uploadToOnedrive", YabmConfig.DEFAULTS.uploadToOnedrive());
        boolean deleteLocal = boolOf(root, "deleteLocalAfterUpload", YabmConfig.DEFAULTS.deleteLocalAfterUpload());
        int keep = intOf(root, "keepRemoteBackups", YabmConfig.DEFAULTS.keepRemoteBackups());
        int level = intOf(root, "compressLevel", YabmConfig.DEFAULTS.compressLevel());
        String clientId = stringOf(root, "onedriveClientId", YabmConfig.DEFAULTS.onedriveClientId());
        String storage = stringOf(root, "onedriveStorage", YabmConfig.DEFAULTS.onedriveStorage());
        if (!storage.equals("approot") && !storage.equals("drive") && !storage.equals("shared")) {
            LOGGER.warn("Invalid onedriveStorage '{}'; using approot", storage);
            storage = "approot";
        }
        String folder = stringOf(root, "onedriveFolder", YabmConfig.DEFAULTS.onedriveFolder())
                .replace('\\', '/');
        while (folder.startsWith("/")) {
            folder = folder.substring(1);
        }
        while (folder.endsWith("/")) {
            folder = folder.substring(0, folder.length() - 1);
        }

        String shareUrl = stringOf(root, "onedriveShareUrl", YabmConfig.DEFAULTS.onedriveShareUrl())
                .trim();

        boolean debug = boolOf(root, "debugMode", YabmConfig.DEFAULTS.debugMode());

        String prefix = stringOf(root, "backupPrefix", YabmConfig.DEFAULTS.backupPrefix());
        if (prefix.isBlank()) {
            prefix = "yabm-";
        }
        String ts = stringOf(root, "backupTimestampFormat", YabmConfig.DEFAULTS.backupTimestampFormat());
        if (!ts.isBlank() && !BackupNamer.EPOCH.equals(ts)) {
            try {
                new BackupNamer(prefix, ts, "");
            } catch (RuntimeException e) {
                LOGGER.warn("Invalid backupTimestampFormat '{}'; using epoch", ts);
                ts = BackupNamer.EPOCH;
            }
        }
        String tz = stringOf(root, "backupTimezoneId", YabmConfig.DEFAULTS.backupTimezoneId());
        if (!tz.isBlank()) {
            try {
                java.time.ZoneId.of(tz);
            } catch (RuntimeException e) {
                LOGGER.warn("Invalid backupTimezoneId '{}'; using server zone", tz);
                tz = "";
            }
        }

        return new YabmConfig(
                Math.max(1, interval),
                onlyOnline,
                backupDir,
                List.copyOf(excludes),
                upload,
                deleteLocal,
                Math.max(1, keep),
                Math.min(9, Math.max(0, level)),
                clientId,
                storage,
                folder,
                shareUrl,
                debug,
                prefix,
                ts,
                tz
        );
    }

    private JsonObject toJson(YabmConfig cfg) {
        JsonObject o = new JsonObject();
        o.addProperty("intervalMinutes", cfg.intervalMinutes());
        o.addProperty("onlyWhenPlayersOnline", cfg.onlyWhenPlayersOnline());
        o.addProperty("backupDirectory", cfg.backupDirectory().toString());
        o.add("excludePaths", gson.toJsonTree(cfg.excludePaths()));
        o.addProperty("uploadToOnedrive", cfg.uploadToOnedrive());
        o.addProperty("deleteLocalAfterUpload", cfg.deleteLocalAfterUpload());
        o.addProperty("keepRemoteBackups", cfg.keepRemoteBackups());
        o.addProperty("compressLevel", cfg.compressLevel());
        o.addProperty("onedriveClientId", cfg.onedriveClientId());
        o.addProperty("onedriveStorage", cfg.onedriveStorage());
        o.addProperty("onedriveFolder", cfg.onedriveFolder());
        o.addProperty("onedriveShareUrl", cfg.onedriveShareUrl());
        o.addProperty("debugMode", cfg.debugMode());
        o.addProperty("backupPrefix", cfg.backupPrefix());
        o.addProperty("backupTimestampFormat", cfg.backupTimestampFormat());
        o.addProperty("backupTimezoneId", cfg.backupTimezoneId());
        return o;
    }

    private static int intOf(JsonObject root, String key, int fallback) {
        if (root.has(key) && root.get(key).isJsonPrimitive() && root.get(key).getAsJsonPrimitive().isNumber()) {
            return root.get(key).getAsInt();
        }
        return fallback;
    }

    private static boolean boolOf(JsonObject root, String key, boolean fallback) {
        if (root.has(key) && root.get(key).isJsonPrimitive() && root.get(key).getAsJsonPrimitive().isBoolean()) {
            return root.get(key).getAsBoolean();
        }
        return fallback;
    }

    private static String stringOf(JsonObject root, String key, String fallback) {
        if (root.has(key) && root.get(key).isJsonPrimitive() && root.get(key).getAsJsonPrimitive().isString()) {
            return root.get(key).getAsString();
        }
        return fallback;
    }
}
