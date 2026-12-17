package dev.yabm.backup;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds and parses backup file names: {@code <prefix><timestamp>.zip}.
 *
 * <p>The timestamp is either the epoch milliseconds ({@code "epoch"}, the
 * default) or any Java {@link DateTimeFormatter} pattern, e.g.
 * {@code yyyy-MM-dd-HHmmss}. A timezone id may be supplied; the server's
 * zone is used when empty.
 *
 * <p>Parsing ({@link #epochOf(String)}) is the single source of truth for
 * retention and foreign-file guards: names that were not produced by this
 * namer yield {@link Long#MIN_VALUE}.
 */
public class BackupNamer {

    public static final String EPOCH = "epoch";

    private static final Pattern UNIQUE_SUFFIX = Pattern.compile("^(.*?)(?:-\\d+)?$");

    private final String prefix;
    private final String format;
    private final ZoneId zone;
    private final DateTimeFormatter formatter;

    public BackupNamer(String prefix, String format, String zoneId) {
        this.prefix = (prefix == null || prefix.isBlank()) ? "yabm-" : prefix;
        this.format = (format == null || format.isBlank() || EPOCH.equals(format)) ? EPOCH : format;
        this.zone = (zoneId == null || zoneId.isBlank()) ? ZoneId.systemDefault() : ZoneId.of(zoneId);
        this.formatter = EPOCH.equals(this.format) ? null : DateTimeFormatter.ofPattern(this.format);
    }

    /** The configured prefix (used by config validation and docs). */
    public String prefix() {
        return prefix;
    }

    /** True when the default epoch-based naming is in use. */
    public boolean isEpoch() {
        return formatter == null;
    }

    /** Names older than this (1 year) are not considered YABM files. */
    static final long MAX_AGE_MILLIS = 365L * 24 * 60 * 60 * 1000;

    /**
     * True if the parsed epoch is a plausible backup timestamp (not in the
     * future beyond skew, and not ancient), so an unrelated file that merely
     * matches the prefix+pattern lexically is not treated as ours.
     */
    public static boolean isPlausibleEpoch(long epochMillis) {
        if (epochMillis == Long.MIN_VALUE) {
            return false;
        }
        long now = System.currentTimeMillis();
        return epochMillis <= now + 60_000L && now - epochMillis <= MAX_AGE_MILLIS;
    }

    /** True if a name parses as a plausible backup under this namer. */
    public boolean isBackupName(String fileName) {
        return isPlausibleEpoch(epochOf(fileName));
    }

    /** Renders the file name for a given epoch millis. */
    public String name(long epochMillis) {
        return name(epochMillis, 0);
    }

    /** Renders the file name with an optional uniqueness counter appended. */
    public String name(long epochMillis, int counter) {
        return prefix + stamp(epochMillis) + (counter > 0 ? "-" + counter : "") + ".zip";
    }

    /**
     * Parses an epoch millis back out of a file name, tolerating a trailing
     * uniqueness counter ({@code -2}). Returns {@link Long#MIN_VALUE} for
     * names this namer did not produce.
     */
    public long epochOf(String fileName) {
        if (!fileName.startsWith(prefix) || !fileName.endsWith(".zip")) {
            return Long.MIN_VALUE;
        }
        String mid = fileName.substring(prefix.length(), fileName.length() - 4);
        long parsed = parseStamp(mid);
        if (parsed != Long.MIN_VALUE) {
            return parsed;
        }
        Matcher m = UNIQUE_SUFFIX.matcher(mid);
        if (m.matches()) {
            return parseStamp(m.group(1));
        }
        return Long.MIN_VALUE;
    }

    private long parseStamp(String mid) {
        try {
            if (formatter == null) {
                return Long.parseLong(mid);
            }
            DateTimeFormatter withZone = formatter.withZone(zone);
            try {
                return ZonedDateTime.parse(mid, withZone).toInstant().toEpochMilli();
            } catch (RuntimeException zoneAwareFailed) {
                // Pattern has no zone section: interpret in the configured zone.
                return java.time.LocalDateTime.parse(mid, formatter)
                        .atZone(zone).toInstant().toEpochMilli();
            }
        } catch (RuntimeException e) {
            return Long.MIN_VALUE;
        }
    }

    private String stamp(long epochMillis) {
        if (formatter == null) {
            return Long.toString(epochMillis);
        }
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone)
                .format(formatter);
    }
}
