package dev.yabm.backup;

import java.nio.file.Path;
import java.util.List;

/**
 * Decides whether a path under the server root belongs in an archive.
 */
public final class ExcludeMatcher {

    public static final String TOKEN_FILE = "config/onedrive-token.json";
    public static final String JOURNAL_FILE = "config/yabm-state.json";
    public static final String LAST_RUN_FILE = "config/yabm-last-run";

    private ExcludeMatcher() {
    }

    /**
     * @param absolutePath the candidate (absolute) path
     * @param root         the server root (absolute)
     * @param patterns     relative path or directory-name patterns from config
     * @return true if the path must be excluded
     */
    public static boolean isExcluded(Path absolutePath, Path root, List<String> patterns) {
        Path relative;
        try {
            relative = root.relativize(absolutePath);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String rel = relative.toString().replace('\\', '/');

        if (rel.equals(TOKEN_FILE) || rel.equals(JOURNAL_FILE) || rel.equals(LAST_RUN_FILE)) {
            return true;
        }

        for (String raw : patterns) {
            String pattern = raw.replace('\\', '/');
            String trimmed = pattern.startsWith("/") ? pattern.substring(1) : pattern;
            if (rel.equals(trimmed) || rel.startsWith(trimmed.endsWith("/") ? trimmed : trimmed + "/")) {
                return true;
            }
        }
        return false;
    }
}
