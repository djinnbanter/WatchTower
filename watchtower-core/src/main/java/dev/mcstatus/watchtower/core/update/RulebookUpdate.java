package dev.mcstatus.watchtower.core.update;

import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSignature;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.util.Json;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches, checks and installs the signed official rulebook. It moves files between the folders under
 * {@code watchtower/rulebook/}, then hands the gzip stream to the loader. It reads {@code watchtower.conf}
 * and never writes it, and it opens no socket: bytes come from a {@link RulebookBodySource}.
 *
 * <p>A failed check never touches {@code current/} or {@code previous/}.
 */
public final class RulebookUpdate {

    private static final Logger LOG = Logger.getLogger(RulebookUpdate.class.getName());

    public static final int MAX_BYTES = 2_097_152;
    public static final String UPDATES_KEY = ConfKeys.RULEBOOK_UPDATES.name();
    /** The info notice shown when checks have failed for a week. It has no rule id. */
    public static final String NOTICE_ID = "issue.rulebook.update-failed";
    /** The words of the failing-updates notice; they come from the rulebook text. */
    public static String noticeMessage() {
        return RulebookText.say("text.outbound.rulebook_update_failing", RulebookText.values());
    }

    public static final String PIN_KEY = ConfKeys.RULEBOOK_PIN.name();
    public static final String SOURCE_KEY = ConfKeys.RULEBOOK_SOURCE.name();
    public static final String DEV_URL_KEY = ConfKeys.RULEBOOK_DEV_URL.name();
    public static final String LEGACY_URL_KEY = ConfKeys.INTEL_PACK_URL.name();

    private static final String GZ = "rulebook.json.gz";
    private static final String SIG = "rulebook.json.gz.sig";
    private static final Duration CHECK_EVERY = Duration.ofHours(24);
    private static final Pattern JAR_OK = Pattern.compile("[A-Za-z0-9._+-]{1,64}");
    /** The path after the host: slash-separated names of letters, digits, dot, tilde, underscore and hyphen. */
    private static final Pattern PREFIX_OK = Pattern.compile("(?:/[A-Za-z0-9._~-]+)+");
    /** A host name or bracketed IPv6 literal, then an optional port. No underscores, no empty names. */
    private static final Pattern HOST_OK = Pattern.compile(
            "(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:[.][a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*|[\\[][0-9a-f:.]+[\\]])(?::[0-9]{1,5})?");


    /** The reason for an address that is not https://. Also used by {@link RulebookBodies}. */
    static String schemeReason() {
        return RulebookText.say("text.outbound.rulebook_scheme", RulebookText.values());
    }

    /** Status keys in the order they are written. */
    private static final List<String> STATUS_KEYS = List.of("last_check_at", "last_result", "last_reason",
            "loaded_version", "loaded_at", "loaded_source", "current_version", "previous_version",
            "consecutive_failures", "first_failure_at", "import_result", "import_reason", "import_sha256",
            "rolled_back_at");

    /**
     * One lock for everything that touches the rulebook folders or status.json. The scheduler and the Settings
     * route both call in, so a second caller waits for the first to finish.
     */
    private static final Object LOCK = new Object();

    /** Test seam: called before each folder move so a test can make that move fail. Null in production. */
    @FunctionalInterface
    interface Fault {
        void at(String step) throws IOException;
    }

    static volatile Fault fault;

    @FunctionalInterface
    private interface Undo {
        void run() throws IOException;
    }

    private RulebookUpdate() {}

    /** Everything a run needs, passed in. No static holder. */
    public record Handles(Path serverDir, RulebookService service, StateStore state, OpsStore ops,
                          Supplier<InputStream> builtinBundle, List<byte[]> publicKeys, String jarVersion) {}

    /** version: the book now in current/ after this call, or null. */
    public record Attempt(boolean fetched, boolean applied, String result, String reason, String version) {}

    // ------------------------------------------------------------------ conf

    /** The last value of each key in watchtower.conf, read by the shared parser the Settings page also uses. */
    private static Map<String, String> readConf(Path serverDir) {
        try {
            return WatchtowerConf.read(WatchtowerFiles.conf(serverDir)).present();
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }

    private static String value(Map<String, String> conf, String key) {
        String v = conf.get(key);
        return v == null ? "" : v.strip();
    }

    /** The value of a key, or the key's default when the file does not hold it. A blank value stays blank. */
    private static String setting(Map<String, String> conf, ConfKey key) {
        String v = conf.get(key.name());
        return v == null ? key.defaultValue() : v.strip();
    }

    /** True when {@code RULEBOOK_UPDATES} is {@code on}, which it is when the key is absent. Anything else is off. */
    public static boolean updatesOn(Path serverDir) {
        return serverDir != null && "on".equalsIgnoreCase(setting(readConf(serverDir), ConfKeys.RULEBOOK_UPDATES));
    }

    /**
     * True when {@code RULEBOOK_SOURCE} is {@code official}, which it is when the key is absent. With no
     * downloaded copy the built-in book runs either way. Anything else means built-in.
     */
    public static boolean officialEnabled(Path serverDir) {
        return serverDir != null && "official".equalsIgnoreCase(setting(readConf(serverDir), ConfKeys.RULEBOOK_SOURCE));
    }

    // ------------------------------------------------------------------ entry points

    /**
     * One check. The lock is held to read the settings and run the gates, then let go for the two downloads (a
     * slow host must not block a rollback or a Settings action), then taken again to save, check and install
     * against the status as it is by then.
     */
    public static Attempt attempt(Handles h, Instant now, RulebookBodySource source) {
        String base;
        String rolledBackAt;
        synchronized (LOCK) {
            Map<String, String> conf = readConf(h.serverDir());
            JsonObject st = readStatus(h.serverDir());
            Attempt stop = gate(h, st, now, conf);
            if (stop != null) {
                return stop;
            }
            base = downloadBase(conf, h.jarVersion());
            rolledBackAt = Json.str(st, "rolled_back_at", null);
        }
        byte[] sig;
        byte[] gz;
        try {
            sig = body(source, base + ".sig");
            gz = body(source, base);
        } catch (IOException e) {
            synchronized (LOCK) {
                JsonObject st = readStatus(h.serverDir());
                return finish(h, st, now, "failed", downloadReason(e), false, false, currentVersion(st), true);
            }
        }
        synchronized (LOCK) {
            return installDownloaded(h, now, gz, sig, rolledBackAt);
        }
    }

    /**
     * Records that a scheduled check did not run because setup is not finished. The check is not counted: no
     * "last check" time is stamped, so the first wake after setup finds a check due, and the failure count and
     * the failing-updates notice are left as they were. Opens no socket.
     */
    public static void noteWaitingForSetup(Handles h) {
        synchronized (LOCK) {
            JsonObject st = readStatus(h.serverDir());
            st.addProperty("last_result", "skipped");
            st.addProperty("last_reason", RulebookText.say("text.outbound.rulebook_waiting_setup", RulebookText.values()));
            writeStatus(h.serverDir(), st);
        }
    }

    /** The skip or failure that ends a check before any download, or null when the download should go ahead. */
    private static Attempt gate(Handles h, JsonObject st, Instant now, Map<String, String> conf) {
        if (!"on".equalsIgnoreCase(setting(conf, ConfKeys.RULEBOOK_UPDATES))) {
            return finish(h, st, now, "skipped", RulebookText.say("text.outbound.rulebook_off", RulebookText.values()), false, false, currentVersion(st), true);
        }
        String origin = address(conf);
        String jar = h.jarVersion() == null ? "" : h.jarVersion();
        if (!JAR_OK.matcher(jar).matches() || jar.contains("..") || versionFolder(jar).isEmpty()) {
            return finish(h, st, now, "failed", RulebookText.say("text.outbound.rulebook_version", RulebookText.values()), false, false, currentVersion(st), true);
        }
        if (httpsOrigin(origin) == null) {
            return finish(h, st, now, "failed", RulebookText.say("text.outbound.rulebook_scheme", RulebookText.values()), false, false, currentVersion(st), true);
        }
        return null;
    }

    private static String address(Map<String, String> conf) {
        String origin = value(conf, DEV_URL_KEY);
        if (origin.isEmpty()) {
            origin = value(conf, LEGACY_URL_KEY);
        }
        return origin.isEmpty() ? OfficialRulebook.ADDRESS : origin;
    }

    /** The jar version with any {@code +build} part cut off: a dev build reads the folder of its release. */
    static String versionFolder(String jar) {
        int plus = jar.indexOf('+');
        return plus < 0 ? jar : jar.substring(0, plus);
    }

    private static String downloadBase(Map<String, String> conf, String jar) {
        return "https://" + httpsOrigin(address(conf)) + "/rulebook/" + versionFolder(jar) + "/" + GZ;
    }

    /**
     * Runs under the lock with the status and settings read fresh. A rollback made while the download ran
     * changes the "rolled back at" marker, and then this check installs nothing: the route pins the restored
     * book only after the rollback returns, so the pin alone cannot hold back a download already in flight.
     * The bytes are checked in memory and written to incoming/ only once they pass.
     */
    private static Attempt installDownloaded(Handles h, Instant now, byte[] gz, byte[] sig, String rolledBackAt) {
        Map<String, String> conf = readConf(h.serverDir());
        JsonObject st = readStatus(h.serverDir());
        if (!"on".equalsIgnoreCase(setting(conf, ConfKeys.RULEBOOK_UPDATES))) {
            return finish(h, st, now, "skipped", RulebookText.say("text.outbound.rulebook_off", RulebookText.values()), true, false, currentVersion(st), true);
        }
        if (!java.util.Objects.equals(rolledBackAt, Json.str(st, "rolled_back_at", null))) {
            return finish(h, st, now, "skipped", RulebookText.say("text.outbound.rulebook_rolled_back", RulebookText.values()), true, false, currentVersion(st), true);
        }
        Outcome o = check(h, gz, sig, conf, st);
        if (!o.accept()) {
            return finish(h, st, now, o.result(), o.reason(), true, false, currentVersion(st), true);
        }
        try {
            writeIncoming(h.serverDir(), gz, sig);
        } catch (IOException e) {
            clearIncoming(h.serverDir());
            return finish(h, st, now, "failed", RulebookText.say("text.outbound.rulebook_not_saved", RulebookText.values("cause", cause(e))),
                    true, false, currentVersion(st), true);
        }
        return install(h, st, now, conf, o.version(), true, "ok", null);
    }

    /**
     * Installs a pair the admin dropped into {@code import/}. Runs whether updates are on or off and reads no
     * network. A rejected pair stays where it is and is not checked again until it changes.
     */
    public static Attempt importLocal(Handles h, Instant now) {
        synchronized (LOCK) {
            return importLocalLocked(h, now);
        }
    }

    private static Attempt importLocalLocked(Handles h, Instant now) {
        // Every scheduler wake starts here, the first one a minute after boot: put back what a crash left.
        if (recoverLocked(h.serverDir()) && officialEnabled(h.serverDir())) {
            reloadLocked(h);
            JsonObject loaded = readStatus(h.serverDir());
            stampLoaded(loaded, h.serverDir(), now);
            writeStatus(h.serverDir(), loaded);
        }
        Path dir = WatchtowerFiles.rulebookImport(h.serverDir());
        Path gzFile = dir.resolve(GZ);
        Path sigFile = dir.resolve(SIG);
        if (!Files.isRegularFile(gzFile) || !Files.isRegularFile(sigFile)) {
            return new Attempt(false, false, "skipped", RulebookText.say("text.outbound.rulebook_no_import", RulebookText.values()), currentVersion(readStatus(h.serverDir())));
        }
        JsonObject st = readStatus(h.serverDir());
        byte[] gz;
        byte[] sig;
        String sha;
        try {
            if (Files.size(gzFile) > MAX_BYTES || Files.size(sigFile) > MAX_BYTES) {
                gz = null;
                sig = null;
                sha = sha256Of(gzFile);
            } else {
                gz = Files.readAllBytes(gzFile);
                sig = Files.readAllBytes(sigFile);
                sha = sha256(gz);
            }
        } catch (IOException e) {
            return new Attempt(false, false, "skipped", RulebookText.say("text.outbound.rulebook_no_import", RulebookText.values()), currentVersion(st));
        }
        if (st.has("import_sha256") && sha.equals(Json.str(st, "import_sha256", null)) && st.has("import_result")) {
            return new Attempt(false, false, "skipped", Json.str(st, "import_reason", null), currentVersion(st));
        }
        Map<String, String> conf = readConf(h.serverDir());
        Outcome o = gz == null ? new Outcome(false, "failed", RulebookText.say("text.outbound.rulebook_download_too_large", RulebookText.values()), null) : check(h, gz, sig, conf, st);
        if (!o.accept()) {
            setImport(st, o.result(), o.reason(), sha);
            writeStatus(h.serverDir(), st);
            return new Attempt(false, false, o.result(), o.reason(), currentVersion(st));
        }
        try {
            writeIncoming(h.serverDir(), gz, sig);
        } catch (IOException e) {
            String reason = RulebookText.say("text.outbound.rulebook_not_installed", RulebookText.values("cause", cause(e)));
            setImport(st, "failed", reason, sha);
            st.remove("import_sha256");
            return finish(h, st, now, "failed", reason, false, false, currentVersion(st), false);
        }
        return install(h, st, now, conf, o.version(), false, "ok", sha);
    }

    /**
     * Swaps {@code previous/} and {@code current/} after checking {@code previous/} again. Reads no network.
     * The caller writes the pin that keeps the next daily check from undoing this. A check already downloading
     * is held back by the "rolled back at" marker this writes, since the pin lands only after this returns.
     */
    public static Attempt rollback(Handles h, Instant now) {
        synchronized (LOCK) {
            return rollbackLocked(h, now);
        }
    }

    private static Attempt rollbackLocked(Handles h, Instant now) {
        Path prev = WatchtowerFiles.rulebookPrevious(h.serverDir());
        Path cur = WatchtowerFiles.rulebookCurrent(h.serverDir());
        recover(WatchtowerFiles.rulebookDir(h.serverDir()), cur, prev);
        JsonObject st = readStatus(h.serverDir());
        if (!Files.isRegularFile(prev.resolve(GZ)) || !Files.isRegularFile(prev.resolve(SIG))) {
            return noteRollback(h, st, "failed", RulebookText.say("text.outbound.rulebook_no_previous", RulebookText.values()));
        }
        byte[] gz;
        byte[] sig;
        try {
            gz = Files.readAllBytes(prev.resolve(GZ));
            sig = Files.readAllBytes(prev.resolve(SIG));
        } catch (IOException e) {
            return noteRollback(h, st, "failed", RulebookText.say("text.outbound.rulebook_previous_unreadable", RulebookText.values("cause", cause(e))));
        }
        if (!verified(h, gz, sig)) {
            return noteRollback(h, st, "failed", RulebookText.say("text.outbound.rulebook_signature", RulebookText.values()));
        }
        LoadResult loaded = load(gz);
        String error = firstError(loaded);
        if (error != null) {
            return noteRollback(h, st, "failed", error);
        }
        String restored = loaded.book().version();
        String was = currentVersion(st);
        Path root = WatchtowerFiles.rulebookDir(h.serverDir());
        Path swap = root.resolve("swap");
        Path junk = root.resolve("current.old");
        Deque<Undo> undo = new ArrayDeque<>();
        try {
            Files.createDirectories(root);
            boolean hadCurrent = isPair(cur);
            if (hadCurrent) {
                moveDir("rollback-current-aside", cur, swap, undo);
            } else if (Files.exists(cur)) {
                moveDir("rollback-current-aside", cur, junk, undo);
            }
            moveDir("rollback-previous-to-current", prev, cur, undo);
            if (hadCurrent) {
                moveDir("rollback-aside-to-previous", swap, prev, undo);
            }
        } catch (IOException e) {
            unwind(undo);
            return noteRollback(h, st, "failed", RulebookText.say("text.outbound.rulebook_not_moved", RulebookText.values("cause", cause(e))));
        }
        deleteTree(junk);
        st.addProperty("current_version", restored);
        if (was == null) {
            st.remove("previous_version");
        } else {
            st.addProperty("previous_version", was);
        }
        boolean official = officialEnabled(h.serverDir());
        reloadLocked(h);
        if (official) {
            markLoaded(st, restored, now);
        } else {
            markBuiltin(st);
        }
        st.addProperty("last_result", "ok");
        st.addProperty("last_reason", RulebookText.say("text.outbound.rulebook_restored", RulebookText.values("version", restored)));
        st.addProperty("rolled_back_at", rollbackMark(Json.str(st, "rolled_back_at", null), now));
        writeStatus(h.serverDir(), st);
        return new Attempt(false, official, "ok", RulebookText.say("text.outbound.rulebook_restored", RulebookText.values("version", restored)), restored);
    }

    /**
     * Rebuilds the live book from the built-in bundle, the official copy (when the source is official), the
     * admin's folder and the saved switches, and swaps it in. Every swap goes through here so a switch is
     * never dropped.
     */
    public static Rulebook reload(Handles h) {
        return reload(h, Instant.now());
    }

    /** As {@link #reload(Handles)}, with the time to stamp on the "Loaded" line. */
    public static Rulebook reload(Handles h, Instant now) {
        synchronized (LOCK) {
            recoverLocked(h.serverDir());
            Rulebook book = reloadLocked(h);
            JsonObject st = readStatus(h.serverDir());
            stampLoaded(st, h.serverDir(), now);
            writeStatus(h.serverDir(), st);
            return book;
        }
    }

    /** The new marker: the rollback time, made to differ from the old one so a check in flight always sees it. */
    private static String rollbackMark(String old, Instant now) {
        String mark = now.toString();
        return mark.equals(old) ? mark + "#2" : mark;
    }

    private static Rulebook reloadLocked(Handles h) {
        Rulebook book = RulebookSources.rebuild(h.serverDir(), h.builtinBundle().get(), h.state(),
                new RebuildInputs(officialEnabled(h.serverDir()), Map.of(), h.jarVersion(), h.publicKeys()));
        h.service().swap(book);
        return book;
    }

    /**
     * Puts back what a crash during an install or rollback left beside {@code current/} and {@code previous/}.
     * Meant for boot, before the official copy is read. True when a folder was moved back.
     */
    public static boolean recoverAtStartup(Path serverDir) {
        synchronized (LOCK) {
            if (serverDir == null) {
                return false;
            }
            // A stop can land after the folders moved but before status.json was written, so check it always.
            boolean moved = recoverLocked(serverDir);
            return repairStatus(serverDir) || moved;
        }
    }

    private static boolean recoverLocked(Path serverDir) {
        if (serverDir == null) {
            return false;
        }
        boolean moved = recover(WatchtowerFiles.rulebookDir(serverDir), WatchtowerFiles.rulebookCurrent(serverDir),
                WatchtowerFiles.rulebookPrevious(serverDir));
        if (moved) {
            repairStatus(serverDir);
        }
        return moved;
    }

    /**
     * Makes status.json name the pair the folders hold. Only the two version fields change. True when it wrote.
     */
    private static boolean repairStatus(Path serverDir) {
        String inCurrent = versionIn(WatchtowerFiles.rulebookCurrent(serverDir));
        if (inCurrent == null) {
            return false;
        }
        JsonObject st = readStatusOrNull(serverDir);
        if (st == null) {
            // A status file that is there but cannot be read holds more than the two versions; do not replace it.
            LOG.warning("The rulebook status file could not be read, so it was not repaired.");
            return false;
        }
        if (inCurrent.equals(currentVersion(st))) {
            return false;
        }
        String inPrevious = versionIn(WatchtowerFiles.rulebookPrevious(serverDir));
        st.addProperty("current_version", inCurrent);
        if (inPrevious == null) {
            st.remove("previous_version");
        } else {
            st.addProperty("previous_version", inPrevious);
        }
        writeStatus(serverDir, st);
        return true;
    }

    /** True when no check is on record, or the last one was at least 24 hours ago. */
    public static boolean due(Path serverDir, Instant now) {
        String at = Json.str(readStatus(serverDir), "last_check_at", null);
        if (at == null) {
            return true;
        }
        try {
            return !Instant.parse(at).plus(CHECK_EVERY).isAfter(now);
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    // ------------------------------------------------------------------ shared checks

    /** accept: all checks passed and the pair should move. Otherwise result and reason say why not. */
    private record Outcome(boolean accept, String result, String reason, String version) {}

    private static Outcome check(Handles h, byte[] gz, byte[] sig, Map<String, String> conf, JsonObject st) {
        if (!verified(h, gz, sig)) {
            return new Outcome(false, "failed", RulebookText.say("text.outbound.rulebook_signature", RulebookText.values()), null);
        }
        LoadResult loaded = load(gz);
        String error = firstError(loaded);
        if (error != null) {
            return new Outcome(false, "failed", error, null);
        }
        Rulebook book = loaded.book();
        String jar = h.jarVersion();
        // One range rule for download and load (R15 D9): RulebookSources.rangeRefusal. It skips an unknown jar
        // version, but a download with no jar version and a bounded book stays refused, as before.
        boolean bounded = !book.minWatchtower().isBlank() || !book.maxWatchtower().isBlank();
        if ((jar == null || jar.isBlank()) ? bounded : RulebookSources.rangeRefusal(book, jar) != null) {
            return new Outcome(false, "failed", RulebookText.say("text.outbound.rulebook_jar", RulebookText.values()), null);
        }
        String have = currentVersion(st);
        if (have == null) {
            have = versionIn(WatchtowerFiles.rulebookCurrent(h.serverDir()));
        }
        if (have != null) {
            VersionCompare.Result r = VersionCompare.compare(book.version(), have);
            if (r == VersionCompare.Result.EQUAL) {
                return new Outcome(false, "ok", RulebookText.say("text.outbound.rulebook_same", RulebookText.values()), book.version());
            }
            if (r != VersionCompare.Result.GREATER) {
                return new Outcome(false, "failed", RulebookText.say("text.outbound.rulebook_older", RulebookText.values()), null);
            }
        }
        String pin = value(conf, PIN_KEY);
        if (!pin.isEmpty() && VersionCompare.compare(book.version(), pin) != VersionCompare.Result.EQUAL) {
            return new Outcome(false, "skipped", RulebookText.say("text.outbound.rulebook_pinned", RulebookText.values("pin", pin)), null);
        }
        return new Outcome(true, "ok", "", book.version());
    }

    /** The version of the book in a folder, for when status.json is gone or has no version. Null when there is none. */
    private static String versionIn(Path folder) {
        Path gz = folder.resolve(GZ);
        if (!isPair(folder)) {
            return null;
        }
        try {
            LoadResult r = load(Files.readAllBytes(gz));
            if (firstError(r) != null) {
                return null;
            }
            String v = r.book().version();
            return v == null || v.isBlank() ? null : v;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean verified(Handles h, byte[] gz, byte[] sigFile) {
        byte[] raw;
        try {
            raw = RulebookSignature.decodeHex(new String(sigFile, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return RulebookSignature.verify(gz, raw, h.publicKeys());
    }

    private static LoadResult load(byte[] gz) {
        return RulebookLoader.loadBundle(new ByteArrayInputStream(gz), Source.OFFICIAL);
    }

    private static String firstError(LoadResult r) {
        for (Diagnostic d : r.diagnostics()) {
            if (d.level() == Diagnostic.Level.ERROR) {
                return d.message();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ install and status

    /**
     * Moves incoming/ onto current/ and the old current/ onto previous/ by renaming whole folders. The old
     * previous/ is set aside first and removed only once the new current/ is in place. If any step fails,
     * every step already taken is undone, so current/ and previous/ are as they were. For an import the pair
     * goes from import/ to incoming/ first and is put back in import/ on failure.
     */
    private static Attempt install(Handles h, JsonObject st, Instant now, Map<String, String> conf, String version,
                                   boolean network, String result, String importSha) {
        Path root = WatchtowerFiles.rulebookDir(h.serverDir());
        Path cur = WatchtowerFiles.rulebookCurrent(h.serverDir());
        Path prev = WatchtowerFiles.rulebookPrevious(h.serverDir());
        Path inc = WatchtowerFiles.rulebookIncoming(h.serverDir());
        Path imp = WatchtowerFiles.rulebookImport(h.serverDir());
        Path aside = root.resolve("previous.old");
        Path junk = root.resolve("current.old");
        String old = currentVersion(st);
        Deque<Undo> undo = new ArrayDeque<>();
        boolean hadCurrent;
        try {
            Files.createDirectories(root);
            recover(root, cur, prev);
            hadCurrent = isPair(cur);
            if (hadCurrent) {
                if (Files.exists(prev)) {
                    moveDir("previous-aside", prev, aside, undo);
                }
                moveDir("current-to-previous", cur, prev, undo);
            } else if (Files.exists(cur)) {
                moveDir("current-aside", cur, junk, undo);
            }
            moveDir("incoming-to-current", inc, cur, undo);
        } catch (IOException e) {
            unwind(undo);
            String reason = RulebookText.say("text.outbound.rulebook_not_installed", RulebookText.values("cause", cause(e)));
            clearIncoming(h.serverDir());
            if (importSha != null) {
                // Not the pair's fault: leave no hash so the same files are tried again. They never left import/.
                setImport(st, "failed", reason, importSha);
                st.remove("import_sha256");
            }
            return finish(h, st, now, "failed", reason, network, false, old, network);
        }
        deleteTree(aside);
        deleteTree(junk);
        if (importSha != null) {
            // The checked bytes are in current/ now, so the admin's copies can go.
            for (String name : List.of(GZ, SIG)) {
                try {
                    Files.deleteIfExists(imp.resolve(name));
                } catch (IOException e) {
                    LOG.warning("The imported rulebook file could not be removed: " + cause(e));
                }
            }
        }
        if (hadCurrent) {
            if (old == null) {
                st.remove("previous_version");
            } else {
                st.addProperty("previous_version", old);
            }
        }
        if (importSha != null) {
            setImport(st, "ok", RulebookText.say("text.outbound.rulebook_imported", RulebookText.values("version", version)), importSha);
        }
        st.addProperty("current_version", version);
        boolean official = officialEnabled(h.serverDir());
        String reason;
        if (official) {
            reloadLocked(h);
            markLoaded(st, version, now);
            reason = RulebookText.say("text.outbound.rulebook_loaded", RulebookText.values("version", version));
        } else {
            markBuiltin(st);
            reason = RulebookText.say("text.outbound.rulebook_builtin", RulebookText.values());
        }
        return finish(h, st, now, result, reason, network, official, version, network);
    }

    private static boolean isPair(Path dir) {
        return Files.isRegularFile(dir.resolve(GZ)) && Files.isRegularFile(dir.resolve(SIG));
    }

    private static void hit(String step) throws IOException {
        Fault f = fault;
        if (f != null) {
            f.at(step);
        }
    }

    /** Renames a folder (the target must not exist) and records how to put it back. */
    private static void moveDir(String step, Path from, Path to, Deque<Undo> undo) throws IOException {
        hit(step);
        SafeFiles.move(from, to);
        undo.push(() -> SafeFiles.move(to, from));
    }

    private static void unwind(Deque<Undo> undo) {
        while (!undo.isEmpty()) {
            try {
                undo.pop().run();
            } catch (IOException | RuntimeException e) {
                LOG.warning("A rulebook file move could not be undone: " + cause(e));
            }
        }
    }

    /**
     * Puts back what an interrupted install or rollback left beside current/ and previous/, so the folders
     * match what status.json still says, then clears the leftovers. Called under the lock before any move,
     * on every scheduler wake and reload, and at boot through {@link #recoverAtStartup}. True when a folder
     * was moved back.
     */
    private static boolean recover(Path root, Path cur, Path prev) {
        Path aside = root.resolve("previous.old");
        Path swap = root.resolve("swap");
        Path inc = root.resolve("incoming");
        boolean moved = false;
        try {
            if (!Files.exists(swap) && !Files.exists(cur) && isPair(prev) && isPair(inc)) {
                // An install stopped after current/ went to previous/: undo that, then bring the old previous back.
                SafeFiles.move(prev, cur);
                moved = true;
                if (Files.exists(aside)) {
                    SafeFiles.move(aside, prev);
                }
            } else if (Files.exists(aside) && !Files.exists(prev)) {
                SafeFiles.move(aside, prev);
                moved = true;
            }
            if (Files.exists(swap)) {
                if (!Files.exists(cur)) {
                    SafeFiles.move(swap, cur);
                    moved = true;
                } else if (!Files.exists(prev)) {
                    // A rollback stopped after previous/ became current/: undo both of its moves.
                    SafeFiles.move(cur, prev);
                    SafeFiles.move(swap, cur);
                    moved = true;
                }
            }
        } catch (IOException e) {
            LOG.warning("Leftover rulebook folders could not be put back: " + cause(e));
        }
        deleteTree(aside);
        deleteTree(swap);
        deleteTree(root.resolve("current.old"));
        return moved;
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // Left for the next run.
                }
            });
        } catch (IOException | RuntimeException e) {
            // Left for the next run.
        }
    }

    /** Sets the "Loaded" fields to match the book that is live: the official copy, or the built-in one. */
    private static void stampLoaded(JsonObject st, Path serverDir, Instant now) {
        String version = currentVersion(st);
        if (officialEnabled(serverDir) && version != null && isPair(WatchtowerFiles.rulebookCurrent(serverDir))) {
            markLoaded(st, version, now);
        } else {
            markBuiltin(st);
        }
    }

    private static void markBuiltin(JsonObject st) {
        st.addProperty("loaded_source", "builtin");
        st.remove("loaded_version");
        st.remove("loaded_at");
    }

    private static void markLoaded(JsonObject st, String version, Instant now) {
        st.addProperty("loaded_version", version);
        st.addProperty("loaded_at", now.toString());
        st.addProperty("loaded_source", "official");
    }

    private static Attempt noteRollback(Handles h, JsonObject st, String result, String reason) {
        st.addProperty("last_result", result);
        st.addProperty("last_reason", reason);
        writeStatus(h.serverDir(), st);
        return new Attempt(false, false, result, reason, currentVersion(st));
    }

    /** Records the outcome of a check in status.json and builds the {@link Attempt}. */
    private static Attempt finish(Handles h, JsonObject st, Instant now, String result, String reason,
                                  boolean fetched, boolean applied, String version, boolean stamp) {
        if (stamp) {
            st.addProperty("last_check_at", now.toString());
        }
        st.addProperty("last_result", result);
        st.addProperty("last_reason", reason);
        if ("failed".equals(result)) {
            if (!stamp) {
                // A failed import is not an update failure and does not feed the notice.
                writeStatus(h.serverDir(), st);
                return new Attempt(fetched, applied, result, reason, version);
            }
            st.addProperty("consecutive_failures", count(st) + 1);
            if (!st.has("first_failure_at")) {
                st.addProperty("first_failure_at", now.toString());
            }
        } else {
            st.addProperty("consecutive_failures", 0);
            st.remove("first_failure_at");
        }
        writeStatus(h.serverDir(), st);
        // A failed import returned above, so here an unstamped call is an accepted import: it resolves the notice too.
        syncNotice(h, st, now, result);
        return new Attempt(fetched, applied, result, reason, version);
    }

    /**
     * Opens the "failing for 7 days" notice once the first failure is a week old, and resolves it on any good
     * or skipped check. The row has no rule id, so the rule pass and its 20-row cap never touch it. It is
     * written in its own ops save, like the store form of the rule sink, and never refreshes the ledger.
     */
    private static void syncNotice(Handles h, JsonObject st, Instant now, String result) {
        OpsStore ops = h.ops();
        if (ops == null) {
            return;
        }
        boolean open = "failed".equals(result) && failingForSevenDays(st, now);
        boolean resolve = "ok".equals(result) || "skipped".equals(result);
        if (!open && !resolve) {
            return;
        }
        String nowIso = now.toString();
        try {
            if (resolve && !noticeIsOpen(ops.readDocument())) {
                return;
            }
            StatusStamp.save(ops, save -> {
                JsonObject doc = save.document();
                List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(doc);
                if (open) {
                    rows = IssuesLiveStore.upsert(rows, IssuesLiveRecord.builder()
                            .id(NOTICE_ID)
                            .key(NOTICE_ID)
                            .severity("info")
                            .status(IssuesLiveSchema.STATUS_OPEN)
                            .source(IssuesLiveSchema.SOURCE_OPS)
                            .message(noticeMessage())
                            .build(), nowIso);
                } else {
                    rows = IssuesLiveStore.resolve(rows, NOTICE_ID, nowIso);
                }
                IssuesLiveStore.writeAll(doc, rows, nowIso);
                doc.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
                doc.addProperty(OpsCacheSchema.UPDATED_AT, nowIso);
                if (save.sequenced()) {
                    doc.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
                }
            });
        } catch (IOException | RuntimeException e) {
            // The notice is advisory. A ledger that cannot be written must not fail the update check.
            LOG.warning("The rulebook update notice could not be saved: " + cause(e));
        }
    }

    private static boolean noticeIsOpen(JsonObject doc) {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(doc)) {
            if (NOTICE_ID.equalsIgnoreCase(r.id()) && dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle.isOpen(r)) {
                return true;
            }
        }
        return false;
    }

    private static boolean failingForSevenDays(JsonObject st, Instant now) {
        String first = Json.str(st, "first_failure_at", null);
        if (first == null) {
            return false;
        }
        try {
            return !Instant.parse(first).plus(Duration.ofDays(7)).isAfter(now);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void setImport(JsonObject st, String result, String reason, String sha) {
        st.addProperty("import_result", result);
        st.addProperty("import_reason", reason);
        st.addProperty("import_sha256", sha);
    }

    private static int count(JsonObject st) {
        try {
            return st.has("consecutive_failures") ? st.get("consecutive_failures").getAsInt() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String currentVersion(JsonObject st) {
        String v = Json.str(st, "current_version", null);
        return v == null || v.isBlank() ? null : v;
    }

    /** An empty object when there is no status file; null when the file is there but cannot be read as an object. */
    private static JsonObject readStatusOrNull(Path serverDir) {
        Path file = WatchtowerFiles.rulebookStatus(serverDir);
        if (!Files.isRegularFile(file)) {
            return new JsonObject();
        }
        try {
            JsonElement e = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static JsonObject readStatus(Path serverDir) {
        Path file = WatchtowerFiles.rulebookStatus(serverDir);
        if (!Files.isRegularFile(file)) {
            return new JsonObject();
        }
        try {
            JsonElement e = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
        } catch (IOException | RuntimeException e) {
            return new JsonObject();
        }
    }

    /** Writes the whole file each time, keys in a fixed order, through a temp file so a crash leaves the old one. */
    private static void writeStatus(Path serverDir, JsonObject st) {
        JsonObject ordered = new JsonObject();
        for (String k : STATUS_KEYS) {
            if (st.has(k)) {
                ordered.add(k, st.get(k));
            }
        }
        Path file = WatchtowerFiles.rulebookStatus(serverDir);
        try {
            Files.createDirectories(file.getParent());
            SafeFiles.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(ordered));
        } catch (IOException | RuntimeException e) {
            LOG.warning("The rulebook status could not be saved: " + cause(e));
        }
    }

    // ------------------------------------------------------------------ files

    /** Writes checked bytes: each file goes to a temp name first, then moves into place. */
    private static void writeIncoming(Path serverDir, byte[] gz, byte[] sig) throws IOException {
        Path inc = WatchtowerFiles.rulebookIncoming(serverDir);
        Files.createDirectories(inc);
        writeThroughTemp(inc.resolve(GZ), gz);
        writeThroughTemp(inc.resolve(SIG), sig);
    }

    private static void writeThroughTemp(Path file, byte[] data) throws IOException {
        SafeFiles.write(file, data);
    }

    private static void clearIncoming(Path serverDir) {
        Path inc = WatchtowerFiles.rulebookIncoming(serverDir);
        for (String name : List.of(GZ, SIG)) {
            try {
                Files.deleteIfExists(inc.resolve(name));
            } catch (IOException e) {
                // The next attempt replaces these files anyway.
            }
        }
    }

    // ------------------------------------------------------------------ download

    /**
     * The host (and port), then an optional path prefix, of an https address, or null when the address is not
     * https, has no host, or has a prefix that is not plain names. One trailing slash is dropped. No query,
     * fragment, user name, empty or dotted-up path part, or white space is allowed.
     */
    private static String httpsOrigin(String address) {
        String a = address.strip();
        if (!a.regionMatches(true, 0, "https://", 0, 8)) {
            return null;
        }
        String rest = a.substring(8);
        if (rest.chars().anyMatch(c -> c == '?' || c == '#' || c == '@' || Character.isWhitespace(c))) {
            return null;
        }
        if (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        int slash = rest.indexOf('/');
        String host = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
        String prefix = slash < 0 ? "" : rest.substring(slash);
        if (host.isEmpty() || !HOST_OK.matcher(host).matches()) {
            return null;
        }
        if (!prefix.isEmpty()) {
            if (!PREFIX_OK.matcher(prefix).matches() || prefix.contains("..")) {
                return null;
            }
        }
        return host + prefix;
    }

    private static byte[] body(RulebookBodySource source, String url) throws IOException {
        byte[] b;
        try {
            b = source.read(url);
        } catch (RuntimeException e) {
            throw new IOException(cause(e), e);
        }
        if (b == null) {
            throw new IOException("no data");
        }
        if (b.length > MAX_BYTES) {
            throw new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.TOO_LARGE, "too large");
        }
        return b;
    }

    private static String downloadReason(IOException e) {
        if (e instanceof RulebookBodySource.Failure f) {
            switch (f.kind()) {
                case REDIRECT:
                    return RulebookText.say("text.outbound.rulebook_redirect_generic", RulebookText.values());
                case TOO_LARGE:
                    return RulebookText.say("text.outbound.rulebook_download_too_large", RulebookText.values());
                case SCHEME:
                    return RulebookText.say("text.outbound.rulebook_scheme", RulebookText.values());
                default:
                    break;
            }
        }
        return RulebookText.say("text.outbound.rulebook_download_failed", RulebookText.values("cause", cause(e)));
    }

    private static String cause(Exception e) {
        String m = e.getMessage();
        String text = m == null || m.isBlank() ? e.getClass().getSimpleName() : m.strip().replaceAll("\\s+", " ");
        return text.length() > 120 ? text.substring(0, 120) : text;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Of(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
