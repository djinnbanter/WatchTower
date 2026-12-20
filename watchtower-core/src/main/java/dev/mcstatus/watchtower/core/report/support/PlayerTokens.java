package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactionReport;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The player token table for one support pack. Each player gets one slot ({@code player-1}, {@code player-2}, ...)
 * in the order they are added, and the slot follows the player's name and both UUID forms (dashed and 32 hex).
 *
 * <p>Only players added here are mapped. In practice that is the player directory plus the online list, so a UUID
 * that belongs to nobody known stays {@code [UUID_REDACTED]}.
 *
 * <p>With {@link #keepNames()} (the default for a pack) nothing is mapped: names stay, and UUIDs fall to the
 * generic {@code [UUID_REDACTED]} rule exactly as before.
 *
 * <p>Names are matched on word boundaries, not as raw substrings, and never inside a jar name ({@code create-1.21.jar}),
 * a {@code mods/} path or {@code modid=}. A name that is also a mod id (give those with {@link #protectModIds}) is
 * only replaced in a strong player context: {@code <name>}, {@code name joined the game}, {@code name[/ip]},
 * {@code player name}. That keeps {@code Loading mod create} readable while {@code <create> hi} still hides the player.
 */
public final class PlayerTokens {

    private static final String WORD = "A-Za-z0-9_";
    /** Words the redactor writes itself, and the token word. A player called one of these is never matched. */
    private static final Set<String> NEVER_MATCH = Set.of("redacted", "ip_redacted", "uuid_redacted", "player");
    /**
     * Words that fill every log line ({@code [Server thread/INFO]}, "The server is done"). A player can be called any
     * of them, and replacing the word everywhere would wreck the log. These names are treated like mod ids: they are
     * only replaced in a strong player context ({@code <Server>}, {@code Server joined the game}, {@code Server[/ip]},
     * {@code player Server}). The name floor stays 3 characters (Java names are 3 to 16), so 1 and 2 character names
     * are never replaced.
     */
    private static final Set<String> LOG_WORDS = Set.of("server", "thread", "main", "info", "warn", "warning", "error",
            "debug", "fatal", "trace", "the", "max", "min", "world", "chunk", "level", "client", "game", "mod", "mods",
            "minecraft", "forge", "neoforge", "fabric", "loading", "done", "null", "true", "false", "and", "for", "not",
            "you", "all", "any", "can", "has", "are", "was", "out", "new", "set", "get", "add", "off", "one", "two",
            "log", "net", "bus", "tick", "ops", "end", "nether", "player", "chat", "command", "time", "pack", "data");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private final boolean hide;
    private final Map<String, Integer> byUuid = new HashMap<>();
    private final Map<String, Integer> byName = new HashMap<>();
    private final Set<String> modIds = new HashSet<>();
    private int slots;
    private Pattern[] ordinary;
    private Pattern[] ambiguous;
    /** Ordinary names made only of word characters. They are found by a token scan, not a regex alternation. */
    private Set<String> wordNames;
    private int minWordName;
    private int maxWordName;

    private PlayerTokens(boolean hide) {
        this.hide = hide;
    }

    /** Names stay in the pack. Nothing is mapped. */
    public static PlayerTokens keepNames() {
        return new PlayerTokens(false);
    }

    /** Names and player UUIDs become tokens. Add players with {@link #addPlayer}. */
    public static PlayerTokens hiding() {
        return new PlayerTokens(true);
    }

    /**
     * Reads {@code players[].name}, {@code players[].uuid} (and {@code last_uuid}) from the player directory, then
     * the online names. With {@code hide} false the result is {@link #keepNames()}.
     */
    public static PlayerTokens fromDirectory(JsonObject directory, Collection<String> onlineNames, boolean hide) {
        return fromDirectory(directory, onlineNames, hide, null);
    }

    /** As above, and {@code modIds} (every installed mod id) are protected: see the class comment. */
    public static PlayerTokens fromDirectory(JsonObject directory, Collection<String> onlineNames, boolean hide,
                                             Collection<String> modIds) {
        if (!hide) {
            return keepNames();
        }
        PlayerTokens t = hiding();
        t.protectModIds(modIds);
        if (directory != null && directory.has("players") && directory.get("players").isJsonArray()) {
            JsonArray rows = directory.getAsJsonArray("players");
            for (JsonElement el : rows) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                t.addPlayer(Json.str(row, "name", null), Json.str(row, "uuid", null));
                String last = Json.str(row, "last_uuid", null);
                if (last != null) {
                    t.addPlayer(Json.str(row, "name", null), last);
                }
            }
        }
        if (onlineNames != null) {
            onlineNames.forEach(t::addOnlineName);
        }
        return t;
    }

    public boolean isHiding() {
        return hide;
    }

    /** Adds one player. Either argument may be null. The same name or UUID twice keeps one slot. */
    public synchronized PlayerTokens addPlayer(String name, String uuid) {
        if (!hide) {
            return this;
        }
        String key = normaliseUuid(uuid);
        String lower = name == null || name.isBlank() ? null : name.trim().toLowerCase(Locale.ROOT);
        Integer slot = key != null ? byUuid.get(key) : null;
        if (slot == null && lower != null) {
            slot = byName.get(lower);
        }
        if (slot == null) {
            if (key == null && lower == null) {
                return this;
            }
            slot = ++slots;
        }
        if (key != null) {
            byUuid.putIfAbsent(key, slot);
        }
        if (lower != null && byName.putIfAbsent(lower, slot) == null) {
            ordinary = null;
            ambiguous = null;
        }
        return this;
    }

    public PlayerTokens addOnlineName(String name) {
        return addPlayer(name, null);
    }

    /**
     * Mod ids that must survive even when a player has the same name. Package-private on purpose: callers hand
     * the ids to {@link RedactingWriter}'s constructor, which calls this, so it cannot be forgotten.
     */
    public synchronized PlayerTokens protectModIds(Collection<String> ids) {
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    modIds.add(id.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        ordinary = null;
        ambiguous = null;
        return this;
    }

    /** {@code player-N} for a dashed or undashed UUID of a known player, else null. */
    public synchronized String tokenForUuid(String uuid) {
        if (!hide) {
            return null;
        }
        String key = normaliseUuid(uuid);
        Integer slot = key == null ? null : byUuid.get(key);
        return slot == null ? null : "player-" + slot;
    }

    public synchronized String tokenForName(String name) {
        if (!hide || name == null) {
            return null;
        }
        Integer slot = byName.get(name.trim().toLowerCase(Locale.ROOT));
        return slot == null ? null : "player-" + slot;
    }

    /** Host names that name no machine, or are common words: never replaced. Lower case. */
    private static final Set<String> HOST_NEVER = Set.of("localhost", "server", "minecraft", "container", "unknown",
            "host", "mc", "docker", "ubuntu", "debian", "linux", "windows", "admin", "default", "none", "null",
            "srv", "data", "home", "opt", "var", "mnt", "root", "user", "users");
    private String hostLower;

    /**
     * Sets the machine host name this pack hides. Ignored when it is empty, shorter than 3 characters, one of a few
     * common words ({@code localhost}, {@code server}, ...), an installed mod id (checked when text is written) or an IP address. Only the whole name is replaced: not
     * glued to letters, digits, {@code _} or {@code -}. A domain suffix ({@code host.lan}) does not stop a match.
     */
    public synchronized void hostName(String name) {
        hostLower = null;
        if (name == null) {
            return;
        }
        String n = name.trim();
        if (n.length() < 3 || n.length() > 255 || HOST_NEVER.contains(n.toLowerCase(Locale.ROOT))
                || n.indexOf(':') >= 0 || n.matches("[0-9.]+") || n.indexOf('\n') >= 0) {
            return;
        }
        hostLower = n.toLowerCase(Locale.ROOT);
        if (hostLower.length() != n.length()) {
            hostLower = null;
        }
    }

    private static boolean hostWordChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
    }

    private String replaceHost(String text, RedactionReport.Counter counter) {
        char[] chars = text.toCharArray();
        for (int k = 0; k < chars.length; k++) {
            chars[k] = Character.toLowerCase(chars[k]);
        }
        String lc = new String(chars);
        int len = hostLower.length();
        int hits = 0;
        StringBuilder sb = null;
        int last = 0;
        for (int i = lc.indexOf(hostLower); i >= 0; i = lc.indexOf(hostLower, i + len)) {
            if ((i > 0 && hostWordChar(lc.charAt(i - 1)))
                    || (i + len < lc.length() && hostWordChar(lc.charAt(i + len)))) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(text.length());
            }
            sb.append(text, last, i).append("[HOST]");
            last = i + len;
            hits++;
        }
        if (sb == null) {
            return text;
        }
        counter.hit(RedactionReport.RULE_HOST_NAME, hits);
        return sb.append(text, last, text.length()).toString();
    }

    /** Replaces the host name, then known player names, in {@code text}. Names stay when they are kept. */
    public synchronized String replaceNames(String text, RedactionReport.Counter counter) {
        if (hostLower != null && !modIds.contains(hostLower) && text != null && !text.isEmpty()) {
            text = replaceHost(text, counter);
        }
        if (!hide || byName.isEmpty() || text == null || text.isEmpty()) {
            return text;
        }
        buildPatterns();
        String out = text;
        // Names with odd characters first: they were longest-first in the one alternation, and a word name
        // that is a piece of one must not cut it up.
        for (Pattern p : ordinary) {
            out = replace(p, out, counter);
        }
        out = replaceWordNames(out, counter);
        for (Pattern p : ambiguous) {
            out = replace(p, out, counter);
        }
        return out;
    }

    private String replace(Pattern p, String text, RedactionReport.Counter counter) {
        Matcher m = p.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        int hits = 0;
        while (m.find()) {
            String token = tokenForName(m.group(1));
            if (token == null) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(text.length());
            }
            sb.append(text, last, m.start(1)).append(token);
            last = m.end(1);
            hits++;
        }
        if (sb == null) {
            return text;
        }
        counter.hit(RedactionReport.RULE_PLAYER_NAME, hits);
        return sb.append(text, last, text.length()).toString();
    }

    /**
     * Replaces every whole word that is a known name. A run of letters, digits and underscores is one word, so this
     * finds what the old pattern found: the name between two non-word characters, and not right after
     * {@code mods/} or {@code modid=}. One pass over the text, one set lookup per word.
     */
    private String replaceWordNames(String text, RedactionReport.Counter counter) {
        if (wordNames.isEmpty()) {
            return text;
        }
        StringBuilder sb = null;
        int last = 0;
        int hits = 0;
        int len = text.length();
        int i = 0;
        while (i < len) {
            if (!isWordChar(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < len && isWordChar(text.charAt(i))) {
                i++;
            }
            int n = i - start;
            if (n < minWordName || n > maxWordName) {
                continue;
            }
            String word = text.substring(start, i).toLowerCase(Locale.ROOT);
            if (!wordNames.contains(word) || followsProtectedPrefix(text, start)) {
                continue;
            }
            String token = tokenForName(word);
            if (token == null) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(len);
            }
            sb.append(text, last, start).append(token);
            last = i;
            hits++;
        }
        if (sb == null) {
            return text;
        }
        counter.hit(RedactionReport.RULE_PLAYER_NAME, hits);
        return sb.append(text, last, len).toString();
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean followsProtectedPrefix(String text, int start) {
        return text.regionMatches(true, start - 5, "mods/", 0, 5) && start >= 5
                || text.regionMatches(true, start - 6, "modid=", 0, 6) && start >= 6;
    }

    private static boolean isWordName(String name) {
        for (int k = 0; k < name.length(); k++) {
            if (!isWordChar(name.charAt(k))) {
                return false;
            }
        }
        return true;
    }

    private void buildPatterns() {
        if (ordinary != null) {
            return;
        }
        List<String> plain = new ArrayList<>();
        List<String> mixed = new ArrayList<>();
        Set<String> words = new HashSet<>();
        int minLen = Integer.MAX_VALUE;
        int maxLen = 0;
        for (String lower : byName.keySet()) {
            if (!eligible(lower)) {
                continue;
            }
            if (modIds.contains(lower) || LOG_WORDS.contains(lower)) {
                mixed.add(lower);
            } else if (isWordName(lower)) {
                words.add(lower);
                minLen = Math.min(minLen, lower.length());
                maxLen = Math.max(maxLen, lower.length());
            } else {
                plain.add(lower);
            }
        }
        wordNames = words;
        minWordName = minLen;
        maxWordName = maxLen;
        Comparator<String> longestFirst = Comparator.comparingInt(String::length).reversed().thenComparing(s -> s);
        plain.sort(longestFirst);
        mixed.sort(longestFirst);
        int flags = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        List<Pattern> ord = new ArrayList<>();
        if (!plain.isEmpty()) {
            ord.add(Pattern.compile("(?<![" + WORD + "])(?<!mods/)(?<!modid=)(" + alternation(plain) + ")"
                    + "(?![" + WORD + "])", flags));
        }
        List<Pattern> amb = new ArrayList<>();
        if (!mixed.isEmpty()) {
            String n = alternation(mixed);
            amb.add(Pattern.compile("(?<=<)(" + n + ")(?=>)", flags));
            amb.add(Pattern.compile("(?<![" + WORD + "])(" + n + ")(?=\\[/)", flags));
            amb.add(Pattern.compile("(?<![" + WORD + "])(" + n + ")(?= (?:joined the game|left the game|lost connection"
                    + "|issued server command|has made the advancement|was |fell |died ))", flags));
            amb.add(Pattern.compile("(?<=player )(" + n + ")(?![" + WORD + "])", flags));
            amb.add(Pattern.compile("(?<=Disconnecting )(" + n + ")(?![" + WORD + "])", flags));
        }
        ambiguous = amb.toArray(new Pattern[0]);
        ordinary = ord.toArray(new Pattern[0]);
    }

    private static String alternation(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(Pattern.quote(n));
        }
        return sb.toString();
    }

    private static boolean eligible(String lowerName) {
        return lowerName.length() >= 3
                && !DIGITS.matcher(lowerName).matches()
                && !NEVER_MATCH.contains(lowerName)
                && !lowerName.matches("player-\\d+");
    }

    /** 32 lower-case hex digits for a dashed or undashed UUID, else null. */
    static String normaliseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        String hex = raw.trim().replace("-", "").toLowerCase(Locale.ROOT);
        return hex.length() == 32 && hex.matches("[0-9a-f]{32}") ? hex : null;
    }

}
