package dev.yabm.cloud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Optional;
import java.util.Set;

/**
 * Persists a {@link TokenPair} to disk with owner-only permissions.
 */
public class TokenStore {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final Set<PosixFilePermission> OWNER_RW = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    public void save(Path path, TokenPair pair) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, gson.toJson(pair));
            try {
                Files.setPosixFilePermissions(path, OWNER_RW);
            } catch (UnsupportedOperationException e) {
                LOGGER.warn("POSIX permissions unsupported for {}", path);
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to save token file " + path, e);
        }
    }

    public Optional<TokenPair> load(Path path) {
        try {
            if (!Files.isRegularFile(path)) {
                return Optional.empty();
            }
            return Optional.of(gson.fromJson(Files.readString(path), TokenPair.class));
        } catch (Exception e) {
            LOGGER.warn("Token file {} unreadable: {}", path, e.getMessage());
            return Optional.empty();
        }
    }
}
