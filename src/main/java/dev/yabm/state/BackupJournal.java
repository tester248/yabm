package dev.yabm.state;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Crash-safe persistence for {@link PendingBackup} entries.
 * Writes are atomic (temp file + rename); corrupt/missing files yield an empty list.
 */
public class BackupJournal {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    public List<PendingBackup> load(Path journalPath) {
        try {
            if (!Files.isRegularFile(journalPath)) {
                return List.of();
            }
            JsonArray arr = JsonParser.parseString(Files.readString(journalPath)).getAsJsonArray();
            List<PendingBackup> out = new ArrayList<>();
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                out.add(new PendingBackup(
                        Path.of(o.get("localPath").getAsString()),
                        o.get("remoteName").getAsString(),
                        o.has("consecutiveFailures") ? o.get("consecutiveFailures").getAsInt() : 0
                ));
            }
            return List.copyOf(out);
        } catch (Exception e) {
            LOGGER.warn("Journal {} unreadable; starting empty: {}", journalPath, e.getMessage());
            return List.of();
        }
    }

    public void save(Path journalPath, List<PendingBackup> pending) {
        try {
            JsonArray arr = new JsonArray();
            for (PendingBackup p : pending) {
                JsonObject o = new JsonObject();
                o.addProperty("localPath", p.localPath().toString());
                o.addProperty("remoteName", p.remoteName());
                o.addProperty("consecutiveFailures", p.consecutiveFailures());
                arr.add(o);
            }
            Files.createDirectories(journalPath.getParent());
            Path tmp = journalPath.resolveSibling(journalPath.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(arr));
            Files.move(tmp, journalPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new RuntimeException("Failed to write journal " + journalPath, e);
        }
    }
}
