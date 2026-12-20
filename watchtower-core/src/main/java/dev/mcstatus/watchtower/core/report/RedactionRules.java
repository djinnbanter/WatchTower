package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one rule set for every support pack entry and DR bundle entry: conf, logs, facts, mod lists and the rest.
 * {@link SupportRedactor} delegates here, so nothing it redacted before stops being redacted. On top of those
 * rules this adds more secret key names, {@link #looksLikeSecretKey} for JSON keys, and the per-pack
 * {@link PlayerTokens}.
 *
 * <p>Order per line: secrets, IP addresses, UUIDs, then player names. UUIDs go before names so a hex-only name
 * cannot match inside an address of a UUID, and a UUID is never half-replaced.
 */
public final class RedactionRules {

    /** Key words that make a {@code key=value} or {@code key: value} line a secret. */
    private static final String KEYS = "password|passwd|passphrase|pwd|token|secret|webhook|api[_-]?key"
            + "|rcon[_-]?password|auth[_-]?token|client[_-]?secret|access[_-]?key|secret[_-]?key|private[_-]?key"
            + "|signing[_-]?key|encryption[_-]?key|license[_-]?key|credentials?|authorization|cookie"
            + "|session[_-]?(?:id|key|token)|jwt|password[_-]?hash|webhook[_-]?url"
            + "|recovery[_-]?codes?(?:[_-]?hashes)?|totp[_-]?seed|otpauth(?:[_-]?uri)?"
            + "|s3[_-]?(?:bucket|endpoint|prefix)";

    private static final Pattern IPV4 = Pattern.compile(
            "\\b(?:(?:25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(?:25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\b");
    /**
     * Full 8-group IPv6 (7 colons). A clock time has 2 colons and a jar manifest fingerprint has 5,
     * so neither can reach this arity.
     */
    private static final Pattern IPV6_FULL = Pattern.compile(
            "(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}(?::\\d{1,5})?(?![0-9A-Fa-f]|:[0-9A-Fa-f:])");
    /**
     * Zero-compressed IPv6. Requires "::", is not glued to a word, ":" or "." on the left, and is not followed
     * by a word character, ":" or "(". Matches without a digit (Cafe::add, a::b, a bare "::") are Java or
     * Rust-style paths, not addresses, and are skipped in code.
     */
    private static final Pattern IPV6_COMPRESSED = Pattern.compile(
            "(?<![\\w:.])(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?::"
                    + "(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?(?::\\d{1,5})?(?![\\w(]|:[\\w:])");
    /**
     * An address glued to a short label and ":" ("IP:2001:db8::1"). The two patterns above skip it because of the
     * ":" on the left. Group 1 is the label, which stays; group 2 is the address, redacted only when it has a digit.
     */
    private static final Pattern IPV6_GLUED = Pattern.compile(
            "(?<![\\w:.])([A-Za-z][A-Za-z0-9_-]{0,31}:)"
                    + "((?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}"
                    + "|(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?::(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?)"
                    + "(?::\\d{1,5})?(?![\\w(]|:[\\w:])");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
                    + "|(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])");
    private static final Pattern SECRET_ASSIGN = Pattern.compile(
            "(?i)^(\\s*(?:[A-Za-z0-9_.\\-]*?)?(?:" + KEYS + ")\\s*[=:]\\s*)(.*)$");
    private static final Pattern INLINE_SECRET_ASSIGN = Pattern.compile(
            "(?i)((?:" + KEYS + ")\\s*[=:]\\s*)(?!\\[REDACTED\\])([^\"\\s,\\]}]+)");
    /** {@code Authorization: Bearer abc}, {@code Authorization: Basic abc}: the scheme word is part of the secret. */
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(authorization\\s*[=:]\\s*)(?!\\[REDACTED\\])(?:(?:bearer|basic|token)\\s+)?[^\\s\"',]+");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(bearer\\s+)[A-Za-z0-9._~+/=\\-]{8,}");
    /** A quoted key with a secret word anywhere in it, holding a string: {@code "password": "x"}. */
    private static final Pattern JSON_QUOTED_SECRET = Pattern.compile(
            "(?i)(\"[A-Za-z0-9_.\\-]{0,64}(?:" + KEYS + ")[A-Za-z0-9_.\\-]{0,64}\"\\s*:\\s*\")"
                    + "([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+)(\")");
    /** The same key holding an array on one line: {@code "recovery_code_hashes": ["h1","h2"]}. */
    private static final Pattern JSON_QUOTED_ARRAY = Pattern.compile(
            "(?i)(\"[A-Za-z0-9_.\\-]{0,64}(?:" + KEYS + ")[A-Za-z0-9_.\\-]{0,64}\"\\s*:\\s*)\\[([^\\]]+)\\]");
    /** {@code scheme://user:pass@host}: the user and password go. */
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "(?i)\\b([a-z][a-z0-9+.-]{0,31}://)[^/\\s:@]+:[^/\\s@]+@");
    /** A raw Discord (or compatible) webhook URL. The id and token are the secret. */
    private static final Pattern WEBHOOK_URL = Pattern.compile("(?i)(/api/webhooks/)\\d+/[\\w-]+");
    private static final Pattern PEM_BEGIN = Pattern.compile("-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----");
    private static final Pattern PEM_END = Pattern.compile("-----END [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----");

    /** {@code --accessToken abc}, {@code --accessToken=abc}, {@code --accessToken, abc}: a launcher argument, the value is a token. */
    private static final Pattern ACCESS_TOKEN_ARG = Pattern.compile(
            "(?i)(--accessToken[\"']?(?:\\s{1,8}|\\s{0,8}=\\s{0,8}|\\s{0,8},\\s{0,8})[\"']?)(?!--|\\[REDACTED\\])[^\\s\"',\\]]{1,4096}");

    /** One path word of a user folder: no separators, quotes, brackets (so [USER] never matches) or variables. */
    private static final String UW = "[^\\\\/:*?\"<>|\\s,;'()\\[\\]%$=]{1,64}";
    /** Windows: spaces inside the name are allowed when a separator follows ("John Smith\"); else one word. */
    private static final String WIN_NAME = "(" + UW + "(?: " + UW + "){0,3}(?=[\\\\/])|" + UW + ")";
    private static final String NIX_NAME = "(" + UW + ")";
    /** Drive path or UNC admin share: C:\Users\, C:\\Users\\, d:/users/, \\pc\c$\Users\. Group 1 stays, group 2 is the name. */
    private static final Pattern USER_PATH_WIN = Pattern.compile(
            "(?i)((?<![A-Za-z0-9])(?:[A-Za-z]:|[A-Za-z]\\$)[\\\\/]{1,4}users[\\\\/]{1,4})" + WIN_NAME);
    /** WSL: /mnt/c/Users/x. */
    private static final Pattern USER_PATH_WSL = Pattern.compile("(?i)(/mnt/[a-z]/users/)" + NIX_NAME);
    /** Linux and macOS home folders. A bare /home/ has no name word, so it never matches. */
    private static final Pattern USER_PATH_NIX = Pattern.compile("((?<![\\w.\\-])/(?:home|Users)/)" + NIX_NAME);
    /** A value of up to four words. A word after a space may not start with "-", so a next JVM flag stays. */
    private static final String VAR_NAME = "(" + UW + "(?: (?!-)" + UW + "){0,3})";
    /**
     * {@code USERNAME=x} (Windows environment) and {@code user.name=x} or {@code -Duser.name=x} (JVM property).
     * The value ends at a quote, comma, semicolon, bracket or the end of the line.
     */
    private static final Pattern USER_VAR = Pattern.compile(
            "((?<![\\w.])(?:-D)?(?:USERNAME|user\\.name)[\"']?\\s{0,8}[=:]\\s{0,8}[\"']?)" + VAR_NAME);
    /** Folders that are not people: system, shared and service accounts. Lower case. */
    private static final java.util.Set<String> NOT_A_PERSON = java.util.Set.of(
            "public", "default", "default user", "all users", "shared", "[user]",
            "container", "minecraft", "mc", "steam", "ubuntu", "ec2-user", "opc", "pi");
    private static final Pattern DEFAULT_USER_N = Pattern.compile("defaultuser\\d{0,10}");
    private static final Pattern[] USER_SCANS = {USER_PATH_WIN, USER_PATH_WSL, USER_PATH_NIX, USER_VAR};

    /** The Minecraft launcher line {@code Setting user: Name}. Keeps the prefix, hides the name. */
    private static final Pattern SETTING_USER = Pattern.compile("(Setting user: ++)(?!<player>)\\S+");

    private static final RedactionRules STANDARD = new RedactionRules();

    private RedactionRules() {
    }

    public static RedactionRules standard() {
        return STANDARD;
    }

    /** Pack paths whose lines list mod ids and jar names. Player names are never replaced in them. */
    public static boolean tokenisesEntry(String entry) {
        return entry == null || !(entry.startsWith("mods/") || entry.startsWith("rulebook/"));
    }

    // ---- text ----

    public String redactText(String input, PlayerTokens players, RedactionReport.Counter counter) {
        if (input == null || input.isEmpty()) {
            return input == null ? "" : input;
        }
        RedactionReport.Counter real = counter == null ? RedactionReport.Counter.NONE : counter;
        String[] lines = input.split("\n", -1);
        // An END marker with no BEGIN before it means the text starts inside a key block: redact up to it.
        boolean startInPem = false;
        while (true) {
            BufferedCounter buffered = new BufferedCounter();
            Session session = new Session(players, buffered, startInPem);
            StringBuilder out = new StringBuilder(input.length());
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    out.append('\n');
                }
                out.append(session.line(lines[i]));
            }
            if (session.orphanEnd() && !startInPem) {
                startInPem = true;
                continue;
            }
            buffered.flushTo(real);
            return out.toString();
        }
    }

    /** Holds hits until the pass is known good, so a pass that is thrown away leaves no counts behind. */
    public static final class BufferedCounter implements RedactionReport.Counter {
        private final java.util.Map<String, Integer> hits = new java.util.LinkedHashMap<>();

        @Override
        public void hit(String rule, int n) {
            hits.merge(rule, n, Integer::sum);
        }

        public void flushTo(RedactionReport.Counter target) {
            hits.forEach((rule, n) -> target.hit(rule, n));
            hits.clear();
        }
    }

    /** Redacts one line on its own. Multi-line rules (PEM blocks) need {@link #session}. */
    public String redactLine(String line, PlayerTokens players, RedactionReport.Counter counter) {
        return session(players, counter).line(line);
    }

    /**
     * A redactor for one entry, fed line by line. It remembers whether it is inside a PEM private key block, so a
     * key that spans many lines is hidden whole. One session per entry; not thread safe.
     */
    public Session session(PlayerTokens players, RedactionReport.Counter counter) {
        return new Session(players, counter == null ? RedactionReport.Counter.NONE : counter, false);
    }

    /** As {@link #session}, but starts inside a PEM block (a tail cut inside a key). Counts one secret. */
    public Session sessionInsidePem(PlayerTokens players, RedactionReport.Counter counter) {
        return new Session(players, counter == null ? RedactionReport.Counter.NONE : counter, true);
    }

    /** Line-by-line redaction state for one entry. */
    public final class Session {
        private final PlayerTokens players;
        private final RedactionReport.Counter c;
        private boolean inPem;
        private boolean sawPemMarker;
        private boolean orphanEnd;

        private Session(PlayerTokens players, RedactionReport.Counter c, boolean startInPem) {
            this.players = players;
            this.c = c;
            if (startInPem) {
                inPem = true;
                sawPemMarker = true;
                c.hit(RedactionReport.RULE_SECRET, 1);
            }
        }

        /** True once an END marker came before any BEGIN in this session: the input started inside a key block. */
        public boolean orphanEnd() {
            return orphanEnd;
        }

        /**
         * A line longer than the writer's cap was removed whole. {@code head} is its first chars. If a key block
         * opens there and does not close, the block stays open for the lines after it. (Chars past the head are
         * never seen; a key opened only there is not detected.)
         */
        public void noteOversize(CharSequence head) {
            if (inPem) {
                return;
            }
            Matcher begin = PEM_BEGIN.matcher(head);
            int lastBegin = -1;
            while (begin.find()) {
                lastBegin = begin.end();
            }
            if (lastBegin < 0) {
                return;
            }
            sawPemMarker = true;
            Matcher end = PEM_END.matcher(head);
            if (!end.find(lastBegin)) {
                inPem = true;
                c.hit(RedactionReport.RULE_SECRET, 1);
            }
        }

        /** One line without its newline. A trailing CR is kept. */
        public String line(String line) {
            if (line == null || line.isEmpty()) {
                return line == null ? "" : line;
            }
            if (line.endsWith("\r")) {
                return line(line.substring(0, line.length() - 1)) + "\r";
            }
            if (inPem) {
                if (PEM_END.matcher(line).find()) {
                    inPem = false;
                    return line;
                }
                return "[REDACTED]";
            }
            Matcher begin = PEM_BEGIN.matcher(line);
            if (!begin.find() && PEM_END.matcher(line).find() && !sawPemMarker) {
                orphanEnd = true;
                sawPemMarker = true;
            }
            begin.reset();
            if (begin.find()) {
                sawPemMarker = true;
                // Text before the marker is an ordinary line. Everything after it, up to an END marker on the
                // same line or to the end of the line, is key body.
                String before = line.substring(0, begin.start());
                String rest = line.substring(begin.end());
                Matcher end = PEM_END.matcher(rest);
                c.hit(RedactionReport.RULE_SECRET, 1);
                if (end.find()) {
                    return redactOne(before) + begin.group() + "[REDACTED]"
                            + redactOne(rest.substring(end.start()));
                }
                inPem = true;
                return redactOne(before) + begin.group() + (rest.isEmpty() ? "" : "[REDACTED]");
            }
            return redactOne(line);
        }

        private String redactOne(String line) {
            String s = replaceCounting(URL_CREDENTIALS, line, "$1[REDACTED]@", RedactionReport.RULE_SECRET, c);
            s = replaceCounting(WEBHOOK_URL, s, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
            s = replaceCounting(AUTH_HEADER, s, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
            s = replaceCounting(BEARER, s, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
            if (s.toLowerCase(Locale.ROOT).contains("--accesstoken")) {
                s = replaceCounting(ACCESS_TOKEN_ARG, s, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
            }
            s = replaceCounting(JSON_QUOTED_SECRET, s, "$1[REDACTED]$3", RedactionReport.RULE_SECRET, c);
            s = replaceCounting(JSON_QUOTED_ARRAY, s, "$1[\"[REDACTED]\"]", RedactionReport.RULE_SECRET, c);
            Matcher m = SECRET_ASSIGN.matcher(s);
            if (m.matches()) {
                if (!"[REDACTED]".equals(m.group(2).trim())) {
                    c.hit(RedactionReport.RULE_SECRET, 1);
                }
                s = m.group(1) + "[REDACTED]";
            } else {
                s = replaceCounting(INLINE_SECRET_ASSIGN, s, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
            }
            s = redactUserNames(s, c);
            if (s.contains("Setting user: ")) {
                s = replaceCounting(SETTING_USER, s, "$1<player>", RedactionReport.RULE_SETTING_USER, c);
            }
            s = redactIpv4(s, c);
            s = replaceCounting(IPV6_FULL, s, "[IP_REDACTED]", RedactionReport.RULE_IPV6, c);
            s = redactCompressedIpv6(s, c);
            s = redactGluedIpv6(s, c);
            s = redactUuids(s, players, c);
            if (players != null) {
                s = players.replaceNames(s, c);
            }
            return s;
        }
    }

    private static String replaceCounting(Pattern p, String text, String replacement, String rule,
                                          RedactionReport.Counter c) {
        Matcher m = p.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        int hits = 0;
        while (m.find()) {
            if (sb == null) {
                sb = new StringBuilder(text.length());
            }
            sb.append(text, last, m.start());
            sb.append(expand(m, replacement));
            last = m.end();
            hits++;
        }
        if (sb == null) {
            return text;
        }
        c.hit(rule, hits);
        return sb.append(text, last, text.length()).toString();
    }

    /** Expands {@code $1} references and literal text in {@code replacement} for the current match. */
    private static String expand(Matcher m, String replacement) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < replacement.length(); i++) {
            char ch = replacement.charAt(i);
            if (ch == '$' && i + 1 < replacement.length() && Character.isDigit(replacement.charAt(i + 1))) {
                String g = m.group(replacement.charAt(i + 1) - '0');
                out.append(g == null ? "" : g);
                i++;
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /** User folder names in paths and USERNAME values become [USER]. Group 1 stays, group 2 is the name. */
    private static String redactUserNames(String text, RedactionReport.Counter c) {
        if (text.length() < 6) {
            return text;
        }
        if (!mayHaveUserName(text)) {
            return text;
        }
        String s = text;
        int hits = 0;
        for (Pattern p : USER_SCANS) {
            Matcher m = p.matcher(s);
            StringBuilder sb = null;
            int last = 0;
            while (m.find()) {
                if (isNotAPerson(m.group(2))) {
                    continue;
                }
                if (sb == null) {
                    sb = new StringBuilder(s.length());
                }
                sb.append(s, last, m.end(1)).append("[USER]");
                last = m.end();
                hits++;
            }
            if (sb != null) {
                s = sb.append(s, last, s.length()).toString();
            }
        }
        if (hits > 0) {
            c.hit(RedactionReport.RULE_USER_PATH, hits);
        }
        return s;
    }

    /** Cheap check before the four scans: every form they match holds one of these words. */
    private static boolean mayHaveUserName(String text) {
        String lc = text.toLowerCase(Locale.ROOT);
        return lc.contains("sers") || lc.contains("home") || lc.contains("sername") || lc.contains("user.name");
    }

    private static boolean isNotAPerson(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (NOT_A_PERSON.contains(n) || DEFAULT_USER_N.matcher(n).matches()) {
            return true;
        }
        for (int i = 0; i < n.length(); i++) {
            if (n.charAt(i) != '.') {
                return false;
            }
        }
        return true;
    }

    private static String redactUuids(String text, PlayerTokens players, RedactionReport.Counter c) {
        Matcher m = UUID.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        int plain = 0;
        int player = 0;
        while (m.find()) {
            if (sb == null) {
                sb = new StringBuilder(text.length());
            }
            String token = players == null ? null : players.tokenForUuid(m.group());
            sb.append(text, last, m.start()).append(token != null ? token : "[UUID_REDACTED]");
            if (token != null) {
                player++;
            } else {
                plain++;
            }
            last = m.end();
        }
        if (sb == null) {
            return text;
        }
        c.hit(RedactionReport.RULE_UUID, plain);
        c.hit(RedactionReport.RULE_PLAYER_UUID, player);
        return sb.append(text, last, text.length()).toString();
    }

    /** Text just before a number that names a Java or mod version, not an address. */
    private static final Pattern VERSION_WORD_BEFORE = Pattern.compile(
            "(?i)(?:version|java_version|\\bjdk|\\bjre|openjdk)[\\s:=\"']*$");
    /** Crash report "Mod List" rows end with a Manifest column right after the version column. */
    private static final Pattern MOD_LIST_MANIFEST_AFTER = Pattern.compile("^\\s*\\|\\s*Manifest");
    /** latest.log mod list row: tab-indented "Name 1.2.3.4 (modid)" with the mod id closing the line. */
    private static final Pattern LOG_MOD_ROW_BEFORE = Pattern.compile("^\\t+[A-Za-z0-9][^\\t()]*\\s$");
    private static final Pattern LOG_MOD_ROW_AFTER = Pattern.compile("^ \\([a-z][a-z0-9_.-]*\\)\\s*$");
    /** A mods list row starts with a lowercase mod id and a tab; the version follows. */
    private static final Pattern MOD_ID_ROW_BEFORE = Pattern.compile("^[a-z][a-z0-9_.-]*\\t$");
    /** The display-name column that ends a mods list row: the last column, with a capital letter or a space in it. */
    private static final Pattern MOD_ID_ROW_AFTER = Pattern.compile("^\\t(?=[^\\t]*[A-Z ])[^\\t\\d][^\\t]*$");

    /**
     * Four-number versions (Java 21.0.13.1, mod 21.1.0.14) look like addresses. They stay when the text around
     * them says they are versions: a jar name, a Java or VM version, or the version column of a mods list.
     */
    private static boolean looksLikeVersion(String text, int start, int end) {
        String after = text.substring(end);
        if (after.startsWith(".jar") || after.startsWith("+")) {
            return true;
        }
        String before = text.substring(Math.max(0, start - 40), start);
        if (VERSION_WORD_BEFORE.matcher(before).find()) {
            return true;
        }
        if (MOD_LIST_MANIFEST_AFTER.matcher(after).find()) {
            return true;
        }
        if (LOG_MOD_ROW_AFTER.matcher(after).matches()
                && LOG_MOD_ROW_BEFORE.matcher(text.substring(0, start)).matches()) {
            return true;
        }
        // A player list row ("steve<TAB>address<TAB>online") starts the same way, so the last column must read like a
        // mod display name. A missed mod row only loses its version, which is the safe way to fail.
        return MOD_ID_ROW_AFTER.matcher(after).matches()
                && MOD_ID_ROW_BEFORE.matcher(text.substring(0, start)).matches();
    }

    private static String redactIpv4(String text, RedactionReport.Counter c) {
        Matcher m = IPV4.matcher(text);
        StringBuilder out = null;
        int last = 0;
        int hits = 0;
        while (m.find()) {
            if (looksLikeVersion(text, m.start(), m.end())) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length());
            }
            out.append(text, last, m.start()).append("[IP_REDACTED]");
            last = m.end();
            hits++;
        }
        if (out == null) {
            return text;
        }
        c.hit(RedactionReport.RULE_IPV4, hits);
        return out.append(text, last, text.length()).toString();
    }

    private static String redactCompressedIpv6(String text, RedactionReport.Counter c) {
        Matcher m = IPV6_COMPRESSED.matcher(text);
        StringBuilder out = null;
        int last = 0;
        int hits = 0;
        while (m.find()) {
            if (!hasDigit(m.group())) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length());
            }
            out.append(text, last, m.start()).append("[IP_REDACTED]");
            last = m.end();
            hits++;
        }
        if (out == null) {
            return text;
        }
        c.hit(RedactionReport.RULE_IPV6, hits);
        return out.append(text, last, text.length()).toString();
    }

    private static String redactGluedIpv6(String text, RedactionReport.Counter c) {
        Matcher m = IPV6_GLUED.matcher(text);
        StringBuilder out = null;
        int last = 0;
        int hits = 0;
        while (m.find()) {
            if (!hasDigit(m.group(2))) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length());
            }
            out.append(text, last, m.end(1)).append("[IP_REDACTED]");
            last = m.end();
            hits++;
        }
        if (out == null) {
            return text;
        }
        c.hit(RedactionReport.RULE_IPV6, hits);
        return out.append(text, last, text.length()).toString();
    }

    private static boolean hasDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                return true;
            }
        }
        return false;
    }

    // ---- JSON ----

    /** Text-level JSON redaction: same as {@link #redactText}, plus quoted secret values. Keeps the JSON valid. */
    public String redactJsonText(String json, PlayerTokens players, RedactionReport.Counter counter) {
        RedactionReport.Counter c = counter == null ? RedactionReport.Counter.NONE : counter;
        String scrubbed = redactText(json, players, c);
        scrubbed = replaceCounting(INLINE_SECRET_ASSIGN, scrubbed, "$1[REDACTED]", RedactionReport.RULE_SECRET, c);
        return replaceCounting(JSON_QUOTED_SECRET, scrubbed, "$1[REDACTED]$3", RedactionReport.RULE_SECRET, c);
    }

    /**
     * Structured JSON redaction. A string under a key that {@link #looksLikeSecretKey} accepts becomes
     * {@code [REDACTED]} (numbers and booleans stay: {@code rcon_port}, {@code token_enabled}). Every other string,
     * and every object key, goes through the line rules and the player tokens.
     */
    public JsonElement redactJson(JsonElement el, PlayerTokens players, RedactionReport.Counter counter) {
        RedactionReport.Counter c = counter == null ? RedactionReport.Counter.NONE : counter;
        return walk(el, players, c, false);
    }

    private JsonElement walk(JsonElement el, PlayerTokens players, RedactionReport.Counter c, boolean secret) {
        if (el == null || el.isJsonNull()) {
            return el;
        }
        if (el.isJsonObject()) {
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                String key = uniqueKey(out, redactText(e.getKey(), players, c));
                out.add(key, walk(e.getValue(), players, c, secret || looksLikeSecretKey(e.getKey())));
            }
            return out;
        }
        if (el.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement item : el.getAsJsonArray()) {
                out.add(walk(item, players, c, secret));
            }
            return out;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isString()) {
            return p;
        }
        String s = p.getAsString();
        if (secret) {
            if (s.isEmpty() || "[REDACTED]".equals(s)) {
                return p;
            }
            c.hit(RedactionReport.RULE_SECRET, 1);
            return new JsonPrimitive("[REDACTED]");
        }
        return new JsonPrimitive(redactText(s, players, c));
    }

    private static String uniqueKey(JsonObject out, String key) {
        if (!out.has(key)) {
            return key;
        }
        int n = 2;
        while (out.has(key + "#" + n)) {
            n++;
        }
        return key + "#" + n;
    }

    /**
     * Key names (lower case, no "_" or "-") that mark a value as secret. {@code KEYS} is the same list for the
     * line rules; keep the two in step.
     */
    private static final String[] SECRET_WORDS = {
            "password", "passwd", "passphrase", "pwd", "token", "secret", "webhook", "apikey", "accesskey",
            "privatekey", "signingkey", "encryptionkey", "licensekey", "credential", "authorization", "cookie",
            "jwt", "sessionid", "sessionkey", "recoverycode", "totpseed", "otpauth", "rcon"};
    /** Whole key names that are secret holders but carry no secret word: {@code "totp": {...}}, {@code "recovery": [...]}. */
    private static final java.util.Set<String> SECRET_EXACT = java.util.Set.of("totp", "recovery", "otp");

    /** True when a JSON key or setting name looks like it holds a secret. */
    public static boolean looksLikeSecretKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String k = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(".", "");
        if (SECRET_EXACT.contains(k)) {
            return true;
        }
        for (String w : SECRET_WORDS) {
            if (k.contains(w)) {
                return true;
            }
        }
        return false;
    }
}
