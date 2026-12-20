package dev.mcstatus.watchtower.core.ops.issues;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The R44 key moves, in one place. A join-clinic row used to be one row per player and mod set; it is now one row
 * per kind and mod set, with the players kept on the row. A mod issue id used to end in a rank
 * ({@code MOD-create-3}); it is now {@code MOD-create}. This class builds the new keys and reads the old ones,
 * for the lifecycle (supersede), the one-time carry and the conf aliases.
 */
public final class IssueKeyMoves {

    public static final String JOIN_PREFIX = "JOIN_SYNC:";
    public static final String MOD_PREFIX = "MOD-";
    /** The most players kept on one join-clinic row. */
    public static final int PLAYER_CAP = 20;

    private static final Pattern LEGACY_MOD = Pattern.compile("^MOD-(.+)-\\d+$", Pattern.CASE_INSENSITIVE);

    private IssueKeyMoves() {
    }

    /** {@code JOIN_SYNC:<kind>|<first 12 hex of sha1 of the sorted, lower-case, distinct mod ids joined by a comma>}. */
    public static String joinKey(String kind, Collection<String> modIds) {
        TreeSet<String> ids = new TreeSet<>();
        if (modIds != null) {
            for (String id : modIds) {
                if (id != null && !id.isBlank()) {
                    ids.add(id.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return JOIN_PREFIX + (kind == null ? "" : kind) + "|" + sha1Hex(String.join(",", ids)).substring(0, 12);
    }

    /** The mod ids inside an old per-player entry key {@code kind|player|a,b}. */
    public static List<String> modIdsOfEntryKey(String entryKey) {
        List<String> out = new ArrayList<>();
        if (entryKey == null) {
            return out;
        }
        String[] parts = entryKey.split("\\|", 3);
        if (parts.length < 3) {
            return out;
        }
        for (String id : parts[2].split(",")) {
            if (!id.isBlank()) {
                out.add(id.strip());
            }
        }
        return out;
    }

    /** The kind inside an old entry key. */
    public static String kindOfEntryKey(String entryKey) {
        if (entryKey == null) {
            return "";
        }
        int bar = entryKey.indexOf('|');
        return bar < 0 ? entryKey : entryKey.substring(0, bar);
    }

    /** True for {@code JOIN_SYNC:<kind>|<player>|<mods>}: two bars after the prefix. The new form has one. */
    public static boolean isLegacyJoinKey(String key) {
        return legacyJoinTarget(key).isPresent();
    }

    /** The new key an old per-player join key belongs to. */
    public static Optional<String> legacyJoinTarget(String key) {
        if (key == null) {
            return Optional.empty();
        }
        String k = key.trim();
        if (!k.regionMatches(true, 0, JOIN_PREFIX, 0, JOIN_PREFIX.length())) {
            return Optional.empty();
        }
        String entry = k.substring(JOIN_PREFIX.length());
        if (entry.split("\\|", -1).length < 3) {
            return Optional.empty();
        }
        return Optional.of(joinKey(kindOfEntryKey(entry), modIdsOfEntryKey(entry)));
    }

    /** The new id for an old ranked mod id ({@code MOD-create-3} to {@code MOD-create}). */
    public static Optional<String> legacyModTarget(String key) {
        if (key == null) {
            return Optional.empty();
        }
        Matcher m = LEGACY_MOD.matcher(key.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(MOD_PREFIX + m.group(1));
    }

    /**
     * The unranked id for a mod issue peek entry. The entry's own {@code mod_id} says where the rank starts, so a
     * mod whose id ends in {@code -<digits>} keeps it. With no mod id the id is left as it is.
     */
    public static String peekModId(String id, String modId) {
        if (id == null || modId == null || modId.isBlank()) {
            return id;
        }
        String base = MOD_PREFIX + modId.strip();
        String k = id.trim();
        if (k.length() > base.length() + 1 && k.regionMatches(true, 0, base, 0, base.length())
                && k.charAt(base.length()) == '-' && k.substring(base.length() + 1).chars().allMatch(Character::isDigit)) {
            return base;
        }
        return id;
    }

    /** The new key for any old key that moved, else empty. */
    public static Optional<String> legacyTarget(String key) {
        Optional<String> join = legacyJoinTarget(key);
        return join.isPresent() ? join : legacyModTarget(key);
    }

    private static String sha1Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
