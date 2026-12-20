package dev.mcstatus.watchtower.core.update;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import dev.mcstatus.watchtower.core.update.RulebookUpdate.Attempt;
import dev.mcstatus.watchtower.core.update.RulebookUpdate.Handles;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The update step with a fake body source: every branch of spec 3.3, with no network. */
class RulebookUpdateTest {

    private static final String JAR = "1.2.0-beta.2";
    private static final String RULE_ID = "issue.lag.mspt-high";
    private static final String NL = System.lineSeparator();
    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");

    @TempDir
    Path server;

    private KeyPair pair;
    private byte[] publicRaw;
    private InMemoryStateStore state;
    private RulebookService service;
    private AtomicInteger verifyCalls;
    private Handles h;
    private final InMemoryOpsStore ops = new InMemoryOpsStore();

    // ------------------------------------------------------------------ helpers

    private static String ruleYaml(String id, String fact) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: %s, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """.formatted(id, fact);
    }

    /** Packs a one-rule folder into a gzip bundle the way the publish tool does. */
    private static byte[] pack(String bookId, String version, String min, String max, String ruleId)
            throws IOException {
        Path root = Files.createTempDirectory("rb-update-test");
        try {
            StringBuilder head = new StringBuilder("id: " + bookId + NL + "version: \"" + version + "\"" + NL);
            if (!min.isEmpty()) {
                head.append("min_watchtower: \"").append(min).append("\"").append(NL);
            }
            if (!max.isEmpty()) {
                head.append("max_watchtower: \"").append(max).append("\"").append(NL);
            }
            Files.writeString(root.resolve("rulebook.yaml"), head.toString(), StandardCharsets.UTF_8);
            Path rule = root.resolve("rules").resolve(ruleId.replace('.', '/') + ".yaml");
            Files.createDirectories(rule.getParent());
            Files.writeString(rule, ruleYaml(ruleId, "mc.tps.overworld.mspt"), StandardCharsets.UTF_8);
            Path out = root.resolve("out.json.gz");
            LoadResult r = RulebookLoader.bundleFolder(root, out);
            assertEquals(List.of(), r.diagnostics().stream()
                    .filter(d -> d.level() == Diagnostic.Level.ERROR).toList());
            return Files.readAllBytes(out);
        } finally {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static byte[] bundle(String version, String min, String max) throws IOException {
        return pack("test", version, min, max, RULE_ID);
    }

    private byte[] sign(byte[] gz) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        return HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
    }

    /** A gzip bundle for a one-rule folder with this version, and its signature. */
    private Signed signedBundle(String version) throws Exception {
        byte[] gz = bundle(version, "", "");
        return new Signed(gz, sign(gz));
    }

    private record Signed(byte[] gz, byte[] sig) {}

    /** Counts how often the update step walks the key list, which is once per signature check. */
    private final class CountingKeys extends ArrayList<byte[]> {
        private static final long serialVersionUID = 1L;

        CountingKeys(List<byte[]> keys) {
            super(keys);
        }

        @Override
        public Iterator<byte[]> iterator() {
            verifyCalls.incrementAndGet();
            return super.iterator();
        }
    }

    private static final class Fake implements RulebookBodySource {
        final List<String> urls = new ArrayList<>();
        byte[] gz;
        byte[] sig;
        IOException failure;
        Integer oversize;

        Fake serve(Signed s) {
            gz = s.gz();
            sig = s.sig();
            return this;
        }

        @Override
        public byte[] read(String url) throws IOException {
            urls.add(url);
            if (failure != null) {
                throw failure;
            }
            if (oversize != null) {
                return new byte[oversize];
            }
            return url.endsWith(".sig") ? sig : gz;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
        pair = g.generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        publicRaw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        state = new InMemoryStateStore();
        service = new RulebookService(RulebookLoader.loadBundle(new ByteArrayInputStream(builtinBytes()),
                Source.BUILTIN).book());
        verifyCalls = new AtomicInteger();
        h = handles(JAR);
    }

    private static byte[] builtinBytes() throws IOException {
        return pack("builtin", "1", "", "", "issue.lag.built-in");
    }

    private Handles handles(String jarVersion) throws IOException {
        byte[] builtin = builtinBytes();
        return new Handles(server, service, state, ops,
                () -> new ByteArrayInputStream(builtin), new CountingKeys(List.of(publicRaw)), jarVersion);
    }

    private void conf(String... lines) throws IOException {
        Path conf = WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private void confOn(String... extra) throws IOException {
        List<String> lines = new ArrayList<>(List.of("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=official",
                "RULEBOOK_DEV_URL=https://packs.test"));
        lines.addAll(List.of(extra));
        conf(lines.toArray(new String[0]));
    }

    private JsonObject status() throws IOException {
        Path p = WatchtowerFiles.rulebookStatus(server);
        return Files.isRegularFile(p) ? JsonParser.parseString(Files.readString(p)).getAsJsonObject()
                : new JsonObject();
    }

    private Path currentGz() {
        return WatchtowerFiles.rulebookCurrent(server).resolve("rulebook.json.gz");
    }

    private Path currentSig() {
        return WatchtowerFiles.rulebookCurrent(server).resolve("rulebook.json.gz.sig");
    }

    private void installGood(String version) throws Exception {
        Attempt a = RulebookUpdate.attempt(h, NOW, new Fake().serve(signedBundle(version)));
        assertEquals("ok", a.result(), a.reason());
    }

    private byte[] snapshotCurrent() throws IOException {
        return Files.isRegularFile(currentGz()) ? Files.readAllBytes(currentGz()) : new byte[0];
    }

    private static boolean hasRule(RulebookService s, String id) {
        return s.current().rules().stream().anyMatch(r -> r.id().equals(id));
    }

    private void assertFailedKeepsCurrent(Attempt a, String reason, byte[] before, int failuresBefore)
            throws IOException {
        assertEquals("failed", a.result());
        assertFalse(a.applied());
        assertEquals(reason, a.reason());
        assertArrayEquals(before, snapshotCurrent());
        assertEquals(failuresBefore + 1, status().get("consecutive_failures").getAsInt());
        assertEquals("failed", status().get("last_result").getAsString());
        assertTrue(status().has("first_failure_at"));
    }

    private Attempt run(Fake f) {
        return RulebookUpdate.attempt(h, NOW, f);
    }

    // ------------------------------------------------------------------ good path

    @Test
    void goodBundleApplies() throws Exception {
        confOn();
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertEquals("ok", a.result(), a.reason());
        assertTrue(a.applied());
        assertTrue(a.fetched());
        assertEquals("5", a.version());
        assertEquals("1+5", service.current().version());
        assertTrue(hasRule(service, RULE_ID));
        assertEquals(List.of("https://packs.test/rulebook/" + JAR + "/rulebook.json.gz.sig",
                "https://packs.test/rulebook/" + JAR + "/rulebook.json.gz"), f.urls);
        assertTrue(f.urls.stream().noneMatch(u -> u.contains("?")));
        assertArrayEquals(f.gz, Files.readAllBytes(currentGz()));
        assertArrayEquals(f.sig, Files.readAllBytes(currentSig()));
        JsonObject st = status();
        assertEquals("ok", st.get("last_result").getAsString());
        assertEquals("5", st.get("current_version").getAsString());
        assertEquals("5", st.get("loaded_version").getAsString());
        assertEquals("official", st.get("loaded_source").getAsString());
        assertEquals(0, st.get("consecutive_failures").getAsInt());
        assertEquals(NOW.toString(), st.get("last_check_at").getAsString());
    }

    @Test
    void switchSurvivesDownload() throws Exception {
        confOn();
        com.google.gson.JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(RULE_ID, false)).toJson());
        state.write(doc);
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", a.result(), a.reason());
        assertTrue(a.applied());
        assertEquals("1+5", service.current().version());
        assertFalse(hasRule(service, RULE_ID), "the admin's switch must still hold after a download");
    }

    // ------------------------------------------------------------------ skips

    @Test
    void updatesOffDoesNotRead() throws Exception {
        Fake f = new Fake().serve(signedBundle("5"));
        // An explicit off, with and without an address of the admin's own.
        conf("RULEBOOK_UPDATES=off");
        Attempt offOfficial = run(f);
        conf("RULEBOOK_UPDATES=off", "RULEBOOK_DEV_URL=https://packs.test");
        Attempt off = run(f);
        for (Attempt a : List.of(offOfficial, off)) {
            assertEquals("skipped", a.result());
            assertEquals("Rulebook updates are off.", a.reason());
            assertFalse(a.fetched());
            assertFalse(a.applied());
        }
        assertEquals(List.of(), f.urls);
    }

    @Test
    void updatesAreOnWhenTheKeyIsAbsent() throws Exception {
        Fake f = new Fake().serve(signedBundle("5"));
        // No conf file at all, then a conf with no RULEBOOK_UPDATES line: both are on (12 Dec 2026).
        Attempt none = run(f);
        conf("RULEBOOK_DEV_URL=https://packs.test");
        Attempt noKey = run(f);
        assertTrue(none.fetched(), none.reason());
        assertTrue(noKey.fetched(), noKey.reason());
        assertEquals(4, f.urls.size());
        assertTrue(RulebookUpdate.updatesOn(server));
    }

    @Test
    void officialSourceIsTheDefaultAndRunsTheBuiltInBookWithNoCopy() throws Exception {
        // No conf file: the source is official, but nothing was ever downloaded, so the built-in book runs.
        assertTrue(RulebookUpdate.officialEnabled(server));
        RulebookUpdate.reload(h, NOW);
        assertEquals("1", service.current().version(), "official part is empty: no copy was downloaded");
        assertTrue(hasRule(service, "issue.lag.built-in"));
        assertFalse(hasRule(service, RULE_ID));
        assertEquals("builtin", status().get("loaded_source").getAsString());
        conf("RULEBOOK_SOURCE=builtin");
        assertFalse(RulebookUpdate.officialEnabled(server));
        conf("RULEBOOK_SOURCE=official");
        assertTrue(RulebookUpdate.officialEnabled(server));
    }

    @Test
    void blankAddressUsesTheOfficialOne() throws Exception {
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=", "INTEL_PACK_URL=");
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertTrue(a.fetched(), a.reason());
        assertEquals("https://djinnbanter.github.io/watchtower-rulebook/rulebook/" + JAR + "/rulebook.json.gz.sig",
                f.urls.get(0));
        assertEquals("https://djinnbanter.github.io/watchtower-rulebook/rulebook/" + JAR + "/rulebook.json.gz",
                f.urls.get(1));
        assertEquals(OfficialRulebook.ADDRESS, "https://" + OfficialRulebook.HOST + "/watchtower-rulebook");
    }

    @Test
    void devAddressWinsOverLegacyAndOfficial() throws Exception {
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=https://dev.test/x", "INTEL_PACK_URL=https://old.test");
        Fake f = new Fake().serve(signedBundle("5"));
        run(f);
        assertEquals("https://dev.test/x/rulebook/" + JAR + "/rulebook.json.gz.sig", f.urls.get(0));
    }

    @Test
    void addressKeepsItsPathPrefix() throws Exception {
        Map<String, String> good = new java.util.LinkedHashMap<>();
        good.put("https://host.test/a", "https://host.test/a");
        good.put("https://host.test/a/b-c_d.e~f/", "https://host.test/a/b-c_d.e~f");
        good.put("https://Host.Test:8443/pre", "https://host.test:8443/pre");
        good.put("https://host.test/", "https://host.test");
        for (Map.Entry<String, String> e : good.entrySet()) {
            conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=" + e.getKey());
            Fake f = new Fake().serve(signedBundle("5"));
            run(f);
            assertEquals(e.getValue() + "/rulebook/" + JAR + "/rulebook.json.gz.sig", f.urls.get(0), e.getKey());
            assertEquals(e.getValue() + "/rulebook/" + JAR + "/rulebook.json.gz", f.urls.get(1), e.getKey());
        }
    }

    @Test
    void badPathPrefixesAreRefusedWithoutReading() throws Exception {
        for (String bad : List.of("https://host.test/a/../b", "https://host.test/..", "https://host.test/a..b",
                "https://host.test//a", "https://host.test/a//b", "https://host.test/a?x=1", "https://host.test/a#f",
                "https://host.test/a b", "https://host.test/a@b", "https://u@host.test/a", "https://host.test/a%2Fb",
                "https://host.test/a\\b", "https://host.test/a;b", "http://host.test/a", "https://host.test//")) {
            conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=" + bad);
            Fake f = new Fake().serve(signedBundle("5"));
            Attempt a = run(f);
            assertEquals("failed", a.result(), bad);
            assertEquals("Rulebook addresses must start with https://.", a.reason(), bad);
            assertEquals(List.of(), f.urls, bad);
        }
    }

    @Test
    void buildPartOfTheJarVersionIsCutFromTheFolder() throws Exception {
        confOn();
        h = handles("1.0.0-beta.1+dev.abc1234");
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertTrue(a.fetched(), a.reason());
        assertEquals("https://packs.test/rulebook/1.0.0-beta.1/rulebook.json.gz.sig", f.urls.get(0));
        assertEquals("https://packs.test/rulebook/1.0.0-beta.1/rulebook.json.gz", f.urls.get(1));
    }

    @Test
    void legacyAddressIsUsedWhenDevUrlIsBlank() throws Exception {
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=official", "INTEL_PACK_URL=https://old.test/");
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertEquals("ok", a.result(), a.reason());
        assertEquals("https://old.test/rulebook/" + JAR + "/rulebook.json.gz.sig", f.urls.get(0));
    }

    /** Installs the built-in book with new words for the given text ids, so a test can see which key a sentence uses. */
    private static void installWords(String... idAndText) {
        var b = RulebookService.builtinBook();
        Map<String, String> text = new java.util.LinkedHashMap<>(b.text());
        for (int i = 0; i < idAndText.length; i += 2) {
            text.put(idAndText[i], idAndText[i + 1]);
        }
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                b.id(), b.version(), b.rules(), b.limits(), b.lists(), text, b.factsRead(),
                b.minWatchtower(), b.maxWatchtower()));
    }

    @Test
    void theShownWordsComeFromTheRulebookKeys() throws Exception {
        try {
            installWords(
                    "text.outbound.rulebook_pinned", "PINWORDS {pin}",
                    "text.outbound.rulebook_update_failing", "FAILWORDS");
            confOn("RULEBOOK_PIN=3");
            Attempt a = run(new Fake().serve(signedBundle("4")));
            assertEquals("PINWORDS 3", a.reason());
            assertEquals("FAILWORDS", RulebookUpdate.noticeMessage());
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(null);
        }
    }

    @Test
    void noShownSentenceIsHardCodedInTheUpdateClass() throws Exception {
        String src = Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/core/update/RulebookUpdate.java"),
                StandardCharsets.UTF_8);
        for (String old : new String[] {
                "could not be saved (", "could not be installed (", "could not be read (", "could not be moved (",
                "Restored rulebook ", "Updates are pinned to ", "Imported rulebook ", "Loaded rulebook ",
                "have been failing for 7 days"}) {
            assertFalse(src.contains("\"" + old) || src.contains(old + "\"") || src.contains(" " + old),
                    "hard-coded words: " + old);
        }
    }

    @Test
    void everyMovedSentenceKeepsItsWords() {
        assertEquals("The rulebook could not be saved (disk full).", say("rulebook_not_saved", "cause", "disk full"));
        assertEquals("The rulebook could not be installed (x).", say("rulebook_not_installed", "cause", "x"));
        assertEquals("The previous rulebook could not be read (x).", say("rulebook_previous_unreadable", "cause", "x"));
        assertEquals("The rulebook files could not be moved (x).", say("rulebook_not_moved", "cause", "x"));
        assertEquals("Restored rulebook 2.", say("rulebook_restored", "version", "2"));
        assertEquals("Imported rulebook 2.", say("rulebook_imported", "version", "2"));
        assertEquals("Loaded rulebook 2.", say("rulebook_loaded", "version", "2"));
        assertEquals("Updates are pinned to 3.", say("rulebook_pinned", "pin", "3"));
    }

    private static String say(String name, String k, String v) {
        return dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.outbound." + name,
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values(k, v));
    }

    @Test
    void pinMismatchIsSkipped() throws Exception {
        confOn("RULEBOOK_PIN=3");
        byte[] before = snapshotCurrent();
        Fake f = new Fake().serve(signedBundle("4"));
        Attempt a = run(f);
        assertEquals("skipped", a.result());
        assertFalse(a.applied());
        assertEquals("Updates are pinned to 3.", a.reason());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
        assertArrayEquals(before, snapshotCurrent());
        assertFalse(Files.exists(currentGz()));
    }

    @Test
    void sameVersionIsOk() throws Exception {
        confOn();
        installGood("5");
        JsonObject st = status();
        assertEquals("5", st.get("current_version").getAsString());
        byte[] before = snapshotCurrent();
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", a.result());
        assertFalse(a.applied());
        assertEquals("Already up to date.", a.reason());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
        assertArrayEquals(before, snapshotCurrent());
    }

    @Test
    void builtinSourceStoresButDoesNotSwap() throws Exception {
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=builtin", "RULEBOOK_DEV_URL=https://packs.test");
        String versionBefore = service.current().version();
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertEquals("ok", a.result(), a.reason());
        assertFalse(a.applied());
        assertEquals("Staying on the built-in rulebook.", a.reason());
        assertArrayEquals(f.gz, Files.readAllBytes(currentGz()));
        assertArrayEquals(f.sig, Files.readAllBytes(currentSig()));
        assertEquals(versionBefore, service.current().version());
        assertFalse(hasRule(service, RULE_ID));
        assertEquals("5", status().get("current_version").getAsString());
    }

    @Test
    void reloadStampsTheLoadedLineForTheSourceInForce() throws Exception {
        confOn("RULEBOOK_DEV_URL=https://packs.test", "RULEBOOK_SOURCE=builtin");
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", a.result(), a.reason());
        assertEquals("builtin", status().get("loaded_source").getAsString());
        assertFalse(status().has("loaded_version"));
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=https://packs.test", "RULEBOOK_SOURCE=official");
        RulebookUpdate.reload(h);
        JsonObject st = status();
        assertEquals("official", st.get("loaded_source").getAsString());
        assertEquals("5", st.get("loaded_version").getAsString());
        assertEquals("5", st.get("current_version").getAsString());
        assertTrue(hasRule(service, RULE_ID));
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_DEV_URL=https://packs.test", "RULEBOOK_SOURCE=builtin");
        RulebookUpdate.reload(h);
        st = status();
        assertEquals("builtin", st.get("loaded_source").getAsString());
        assertFalse(st.has("loaded_version"));
        assertFalse(st.has("loaded_at"));
        assertEquals("5", st.get("current_version").getAsString());
        assertFalse(hasRule(service, RULE_ID));
    }

    // ------------------------------------------------------------------ failures

    @Test
    void versionWithSlashDoesNotRead() throws Exception {
        confOn();
        h = handles("1/2");
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertEquals("failed", a.result());
        assertEquals("This jar's version cannot be used in an address.", a.reason());
        assertEquals(List.of(), f.urls);
        h = handles("1..2");
        assertEquals("failed", run(f).result());
        h = handles("1\\2");
        assertEquals("failed", run(f).result());
        assertEquals(List.of(), f.urls);
    }

    @Test
    void badSignatureKeepsCurrent() throws Exception {
        confOn();
        installGood("4");
        byte[] before = snapshotCurrent();
        Signed good = signedBundle("5");
        byte[] otherSig = sign(bundle("9", "", ""));
        Attempt a = run(new Fake().serve(new Signed(good.gz(), otherSig)));
        assertFailedKeepsCurrent(a, "The signature did not match.", before, 0);
        assertEquals("1+4", service.current().version());
    }

    @Test
    void downloadVerifiedBeforeWrite() throws Exception {
        confOn();
        installGood("4");
        Path inc = WatchtowerFiles.rulebookIncoming(server);
        assertFalse(Files.exists(inc), "a good install moves incoming/ away");
        Signed good = signedBundle("5");
        byte[] otherSig = sign(bundle("9", "", ""));
        Attempt a = run(new Fake().serve(new Signed(good.gz(), otherSig)));
        assertEquals("The signature did not match.", a.reason());
        // Checked in memory first: nothing was written, so not even the folder exists.
        assertFalse(Files.exists(inc), "a bad signature must leave nothing in incoming/");
    }

    @Test
    void notHexSignatureIsABadSignature() throws Exception {
        confOn();
        byte[] before = snapshotCurrent();
        Attempt a = run(new Fake().serve(new Signed(bundle("5", "", ""), "not hex".getBytes(StandardCharsets.UTF_8))));
        assertFailedKeepsCurrent(a, "The signature did not match.", before, 0);
    }

    @Test
    void wrongKeyKeepsCurrent() throws Exception {
        confOn();
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] gz = bundle("5", "", "");
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(other.getPrivate());
        s.update(gz);
        byte[] sig = HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
        Attempt a = run(new Fake().serve(new Signed(gz, sig)));
        assertFailedKeepsCurrent(a, "The signature did not match.", new byte[0], 0);
    }

    @Test
    void aBundleSignedByTheBackupKeyApplies() throws Exception {
        confOn();
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = other.getPublic().getEncoded();
        byte[] otherRaw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        byte[] builtin = builtinBytes();
        // The signing key is the second one in the list, like the backup key in the jar.
        h = new Handles(server, service, state, ops, () -> new ByteArrayInputStream(builtin),
                List.of(otherRaw, publicRaw), JAR);
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", a.result(), a.reason());
        assertTrue(a.applied());
        assertEquals("1+5", service.current().version());
    }

    @Test
    void unparseableKeysFailTheSignatureAndKeepCurrent() throws Exception {
        confOn();
        installGood("4");
        byte[] before = snapshotCurrent();
        byte[] builtin = builtinBytes();
        h = new Handles(server, service, state, ops, () -> new ByteArrayInputStream(builtin),
                List.of(new byte[5], "replace-before-publish".getBytes(StandardCharsets.UTF_8)), JAR);
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertFailedKeepsCurrent(a, "The signature did not match.", before, 0);
        assertEquals("1+4", service.current().version());
    }

    @Test
    void httpIsRejected() throws Exception {
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=official", "RULEBOOK_DEV_URL=http://packs.test");
        Fake f = new Fake().serve(signedBundle("5"));
        Attempt a = run(f);
        assertFailedKeepsCurrent(a, "Rulebook addresses must start with https://.", new byte[0], 0);
        assertEquals(List.of(), f.urls);
    }

    @Test
    void hostlessAddressesAreRejectedWithoutReading() throws Exception {
        for (String bad : List.of("https://:8443", "https://my_host.lan", "https://my_host", "https:///a")) {
            conf("RULEBOOK_UPDATES=on", "RULEBOOK_SOURCE=official", "RULEBOOK_DEV_URL=" + bad);
            Fake f = new Fake().serve(signedBundle("5"));
            int before = status().has("consecutive_failures") ? status().get("consecutive_failures").getAsInt() : 0;
            Attempt a = run(f);
            assertEquals("failed", a.result(), bad);
            assertEquals("Rulebook addresses must start with https://.", a.reason(), bad);
            assertEquals(List.of(), f.urls, bad);
            assertEquals(before + 1, status().get("consecutive_failures").getAsInt(), bad);
        }
    }

    @Test
    void jarVersionMustBeAllowListed() throws Exception {
        confOn();
        for (String bad : List.of("1.2?x", "1.2#x", "1.2%20x", "1.2 x", "")) {
            h = handles(bad);
            Fake f = new Fake().serve(signedBundle("5"));
            Attempt a = run(f);
            assertEquals("failed", a.result(), bad);
            assertEquals("This jar's version cannot be used in an address.", a.reason(), bad);
            assertEquals(List.of(), f.urls, bad);
        }
    }

    @Test
    void anUncheckedErrorFromTheSourceIsADownloadFailure() throws Exception {
        confOn();
        RulebookBodySource boom = url -> {
            throw new IllegalArgumentException("bad uri");
        };
        Attempt a = run2(boom);
        assertEquals("failed", a.result());
        assertEquals("The rulebook could not be downloaded (bad uri).", a.reason());
        assertEquals(1, status().get("consecutive_failures").getAsInt());
        assertEquals("failed", status().get("last_result").getAsString());
    }

    private Attempt run2(RulebookBodySource s) {
        return RulebookUpdate.attempt(h, NOW, s);
    }

    @Test
    void oversizeIsRejected() throws Exception {
        confOn();
        installGood("4");
        byte[] before = snapshotCurrent();
        Fake f = new Fake();
        f.oversize = RulebookUpdate.MAX_BYTES + 1;
        Attempt a = run(f);
        assertFailedKeepsCurrent(a, "The download is bigger than 2 MB.", before, 0);
        // A source that reports its own limit failure is explained the same way.
        Fake g = new Fake();
        g.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.TOO_LARGE, "too big");
        Attempt b = run(g);
        assertEquals("The download is bigger than 2 MB.", b.reason());
        assertEquals(2, status().get("consecutive_failures").getAsInt());
    }

    @Test
    void timeoutIsFailure() throws Exception {
        confOn();
        installGood("4");
        byte[] before = snapshotCurrent();
        Fake f = new Fake();
        f.failure = new IOException("timed out");
        Attempt a = run(f);
        assertFailedKeepsCurrent(a, "The rulebook could not be downloaded (timed out).", before, 0);
        assertFalse(a.fetched());
    }

    @Test
    void redirectAndStatusAreExplained() throws Exception {
        confOn();
        Fake f = new Fake();
        f.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.REDIRECT, "302");
        assertEquals("The download was redirected. WatchTower does not follow redirects.", run(f).reason());
        f.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.STATUS, "HTTP 404");
        assertEquals("The rulebook could not be downloaded (HTTP 404).", run(f).reason());
        f.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.SCHEME, "http");
        assertEquals("Rulebook addresses must start with https://.", run(f).reason());
        assertEquals(3, status().get("consecutive_failures").getAsInt());
        assertEquals(NOW.toString(), status().get("first_failure_at").getAsString());
    }

    @Test
    void jarTooOld() throws Exception {
        confOn();
        byte[] gz = bundle("5", "9.0.0", "");
        Attempt a = run(new Fake().serve(new Signed(gz, sign(gz))));
        assertFailedKeepsCurrent(a, "This WatchTower cannot load that rulebook.", new byte[0], 0);
    }

    @Test
    void jarTooNew() throws Exception {
        confOn();
        byte[] gz = bundle("5", "", "1.0.0");
        Attempt a = run(new Fake().serve(new Signed(gz, sign(gz))));
        assertFailedKeepsCurrent(a, "This WatchTower cannot load that rulebook.", new byte[0], 0);
    }

    @Test
    void downgradeRejected() throws Exception {
        confOn();
        installGood("5");
        byte[] before = snapshotCurrent();
        Attempt a = run(new Fake().serve(signedBundle("4")));
        assertFailedKeepsCurrent(a, "That rulebook is not newer than the one already loaded.", before, 0);
        assertEquals("5", status().get("current_version").getAsString());
    }

    @Test
    void downgradeIsRejectedEvenWithoutStatus() throws Exception {
        confOn();
        installGood("5");
        Files.delete(WatchtowerFiles.rulebookStatus(server));
        byte[] before = snapshotCurrent();
        Attempt a = run(new Fake().serve(signedBundle("4")));
        assertEquals("failed", a.result());
        assertEquals("That rulebook is not newer than the one already loaded.", a.reason());
        assertArrayEquals(before, snapshotCurrent());
        // The same version is "already up to date", not an install.
        Attempt same = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", same.result());
        assertEquals("Already up to date.", same.reason());
        assertArrayEquals(before, snapshotCurrent());
    }

    @Test
    void brokenBundleIsRejectedWithFirstErrorMessage() throws Exception {
        confOn();
        byte[] gz = "this is not a gzip".getBytes(StandardCharsets.UTF_8);
        Attempt a = run(new Fake().serve(new Signed(gz, sign(gz))));
        assertEquals("failed", a.result());
        assertFalse(a.reason().isBlank());
        assertFalse(Files.exists(currentGz()));
    }

    @Test
    void failureThenSuccessResetsTheCount() throws Exception {
        confOn();
        Fake bad = new Fake();
        bad.failure = new IOException("down");
        run(bad);
        run(bad);
        assertEquals(2, status().get("consecutive_failures").getAsInt());
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("ok", a.result());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
        assertFalse(status().has("first_failure_at"));
    }

    // ------------------------------------------------------------------ seven-day notice

    private static final String NOTICE = "issue.rulebook.update-failed";

    private IssuesLiveRecord notice() throws IOException {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(ops.readDocument())) {
            if (NOTICE.equals(r.id())) {
                return r;
            }
        }
        return null;
    }

    private void firstFailureDaysAgo(int days) throws IOException {
        Path p = WatchtowerFiles.rulebookStatus(server);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "{\"consecutive_failures\":2,\"first_failure_at\":\""
                + NOW.minus(java.time.Duration.ofDays(days)) + "\"}", StandardCharsets.UTF_8);
    }

    private Fake down() {
        Fake f = new Fake();
        f.failure = new IOException("down");
        return f;
    }

    @Test
    void noticeAfterSevenDays() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        run(down());
        IssuesLiveRecord r = notice();
        assertNotNull(r);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status());
        assertEquals("info", r.severity());
        assertEquals("", r.ruleId());
        assertEquals("Rulebook updates have been failing for 7 days. The last good copy is still in use.",
                r.message());
    }

    @Test
    void noticeDoesNotChangeGrade() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        run(down());
        com.google.gson.JsonArray issues = new com.google.gson.JsonArray();
        issues.add(IssuesLiveStore.readAll(ops.readDocument()).get(0).toJson());
        assertEquals("ok", dev.mcstatus.watchtower.core.status.StatusRows.of(issues, 0, false).status());
    }

    @Test
    void successResolvesNotice() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        run(down());
        assertEquals("ok", run(new Fake().serve(signedBundle("5"))).result());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, notice().status());
    }

    @Test
    void skippedResolvesNotice() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        run(down());
        conf("RULEBOOK_UPDATES=off");
        assertEquals("skipped", run(down()).result());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, notice().status());
    }

    @Test
    void noticeOpensOnTheSevenDayLineAndNotBefore() throws Exception {
        confOn();
        Path p = WatchtowerFiles.rulebookStatus(server);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "{\"consecutive_failures\":2,\"first_failure_at\":\""
                + NOW.minus(java.time.Duration.ofDays(7)).plusSeconds(1) + "\"}", StandardCharsets.UTF_8);
        run(down());
        assertNull(notice(), "one second short of 7 days must not open");
        Files.writeString(p, "{\"consecutive_failures\":2,\"first_failure_at\":\""
                + NOW.minus(java.time.Duration.ofDays(7)) + "\"}", StandardCharsets.UTF_8);
        run(down());
        assertNotNull(notice(), "exactly 7 days counts");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, notice().status());
    }

    @Test
    void aNoticeThatCannotBeSavedIsLogged() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        dev.mcstatus.watchtower.core.ops.OpsStore broken = new dev.mcstatus.watchtower.core.ops.OpsStore() {
            @Override
            public JsonObject readDocument() throws IOException {
                return ops.readDocument();
            }

            @Override
            public com.google.gson.JsonElement readSection(String section) throws IOException {
                return ops.readSection(section);
            }

            @Override
            public JsonObject save(dev.mcstatus.watchtower.core.ops.OpsChange change) throws IOException {
                throw new IOException("disk full");
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Handles withBroken = new Handles(server, service, state, broken,
                h.builtinBundle(), h.publicKeys(), JAR);
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(RulebookUpdate.class.getName());
        List<java.util.logging.LogRecord> seen = new ArrayList<>();
        java.util.logging.Handler catcher = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                seen.add(r);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        log.addHandler(catcher);
        try {
            Attempt a = RulebookUpdate.attempt(withBroken, NOW, down());
            assertEquals("failed", a.result(), "the check result must not change");
        } finally {
            log.removeHandler(catcher);
        }
        assertTrue(seen.stream().anyMatch(r -> r.getLevel() == java.util.logging.Level.WARNING
                && r.getMessage().contains("notice")), seen.toString());
    }

    @Test
    void acceptedImportResolvesTheNotice() throws Exception {
        confOn();
        firstFailureDaysAgo(8);
        run(down());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, notice().status());
        dropImport(signedBundle("5"));
        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(5));
        assertEquals("ok", a.result(), a.reason());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, notice().status());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
    }

    @Test
    void youngFailureDoesNotOpen() throws Exception {
        confOn();
        firstFailureDaysAgo(1);
        run(down());
        assertNull(notice());
    }

    @Test
    void skippedChecksNeverOpen() throws Exception {
        conf("RULEBOOK_UPDATES=off", "RULEBOOK_SOURCE=official");
        for (int day = 0; day < 9; day++) {
            RulebookUpdate.attempt(h, NOW.minus(java.time.Duration.ofDays(8 - day)), down());
        }
        assertNull(notice());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
    }

    @Test
    void rejectedImportNeverOpens() throws Exception {
        conf("RULEBOOK_UPDATES=off", "RULEBOOK_SOURCE=official");
        dropImport(new Signed("not a gzip".getBytes(StandardCharsets.UTF_8), "00".getBytes(StandardCharsets.UTF_8)));
        for (int day = 0; day < 9; day++) {
            Instant t = NOW.minus(java.time.Duration.ofDays(8 - day));
            RulebookUpdate.importLocal(h, t);
            RulebookUpdate.attempt(h, t, down());
        }
        assertNull(notice());
    }

    @Test
    void noticeIsRulebookNotice() {
        assertTrue(dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink.isRulebookNotice(NOTICE));
    }

    // ------------------------------------------------------------------ import

    private void dropImport(Signed s) throws IOException {
        Path dir = WatchtowerFiles.rulebookImport(server);
        Files.createDirectories(dir);
        Files.write(dir.resolve("rulebook.json.gz"), s.gz());
        Files.write(dir.resolve("rulebook.json.gz.sig"), s.sig());
    }

    private long filesIn(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void importInstallsAndEmptiesImport() throws Exception {
        conf("RULEBOOK_UPDATES=off", "RULEBOOK_SOURCE=official");
        Signed s = signedBundle("5");
        dropImport(s);
        Attempt a = RulebookUpdate.importLocal(h, NOW);
        assertEquals("ok", a.result(), a.reason());
        assertFalse(a.fetched());
        assertTrue(a.applied());
        assertEquals("5", a.version());
        assertEquals(0, filesIn(WatchtowerFiles.rulebookImport(server)));
        assertArrayEquals(s.gz(), Files.readAllBytes(currentGz()));
        assertArrayEquals(s.sig(), Files.readAllBytes(currentSig()));
        assertEquals("1+5", service.current().version());
        assertEquals("ok", status().get("import_result").getAsString());
        // Nothing left to import: the next wake does nothing.
        Attempt again = RulebookUpdate.importLocal(h, NOW.plusSeconds(60));
        assertFalse(again.applied());
    }

    @Test
    void importWithNothingWaitingDoesNothing() throws Exception {
        Attempt a = RulebookUpdate.importLocal(h, NOW);
        assertEquals("skipped", a.result());
        assertFalse(a.applied());
        assertFalse(Files.exists(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void rejectedImportDoesNotCount() throws Exception {
        confOn();
        installGood("4");
        // One failure on record so "unchanged" means something.
        Fake bad = new Fake();
        bad.failure = new IOException("down");
        run(bad);
        assertEquals(1, status().get("consecutive_failures").getAsInt());
        String firstFailure = status().get("first_failure_at").getAsString();
        byte[] before = snapshotCurrent();
        Signed good = signedBundle("6");
        Signed bad2 = new Signed(good.gz(), sign(bundle("9", "", "")));
        dropImport(bad2);
        verifyCalls.set(0);

        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(10));
        assertEquals("failed", a.result());
        assertFalse(a.applied());
        JsonObject st = status();
        assertEquals("failed", st.get("import_result").getAsString());
        assertEquals("The signature did not match.", st.get("import_reason").getAsString());
        String sha = st.get("import_sha256").getAsString();
        assertEquals(64, sha.length());
        assertEquals(2, filesIn(WatchtowerFiles.rulebookImport(server)));
        assertEquals(1, st.get("consecutive_failures").getAsInt());
        assertEquals(firstFailure, st.get("first_failure_at").getAsString());
        assertEquals("failed", st.get("last_result").getAsString());
        assertArrayEquals(before, snapshotCurrent());
        assertEquals(1, verifyCalls.get());

        // The same pair on the next wake is skipped, not checked again.
        Attempt b = RulebookUpdate.importLocal(h, NOW.plusSeconds(20));
        assertFalse(b.applied());
        assertEquals(1, verifyCalls.get(), "a rejected pair must not be verified twice");
        JsonObject st2 = status();
        assertEquals(sha, st2.get("import_sha256").getAsString());
        assertEquals("The signature did not match.", st2.get("import_reason").getAsString());
        assertEquals(2, filesIn(WatchtowerFiles.rulebookImport(server)));
        assertEquals(1, st2.get("consecutive_failures").getAsInt());
    }

    // ------------------------------------------------------------------ rollback

    @Test
    void rollbackRestoresPrevious() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        assertEquals("4", status().get("previous_version").getAsString());
        Fake f = new Fake();
        Attempt a = RulebookUpdate.rollback(h, NOW.plusSeconds(5));
        assertEquals("ok", a.result(), a.reason());
        assertEquals("4", a.version());
        assertTrue(a.applied());
        assertEquals(List.of(), f.urls);
        JsonObject st = status();
        assertEquals("4", st.get("current_version").getAsString());
        assertEquals("5", st.get("previous_version").getAsString());
        assertEquals("1+4", service.current().version());
        // And forward again.
        Attempt b = RulebookUpdate.rollback(h, NOW.plusSeconds(10));
        assertEquals("5", b.version());
        assertEquals("1+5", service.current().version());
    }

    @Test
    void rollbackWithoutPrevious() throws Exception {
        confOn();
        installGood("4");
        byte[] before = snapshotCurrent();
        Attempt a = RulebookUpdate.rollback(h, NOW);
        assertEquals("failed", a.result());
        assertFalse(a.applied());
        assertEquals("There is no previous rulebook to restore.", a.reason());
        assertArrayEquals(before, snapshotCurrent());
        assertEquals("There is no previous rulebook to restore.", status().get("last_reason").getAsString());
        assertEquals(0, status().get("consecutive_failures").getAsInt());
    }

    @Test
    void rollbackRefusesAPreviousThatFailsTheSignature() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        Files.writeString(WatchtowerFiles.rulebookPrevious(server).resolve("rulebook.json.gz.sig"),
                "0".repeat(128));
        byte[] before = snapshotCurrent();
        Attempt a = RulebookUpdate.rollback(h, NOW);
        assertEquals("failed", a.result());
        assertEquals("The signature did not match.", a.reason());
        assertArrayEquals(before, snapshotCurrent());
        assertEquals("1+5", service.current().version());
    }

    // ------------------------------------------------------------------ failed moves and the lock

    private Path previousGz() {
        return WatchtowerFiles.rulebookPrevious(server).resolve("rulebook.json.gz");
    }

    private Path previousSig() {
        return WatchtowerFiles.rulebookPrevious(server).resolve("rulebook.json.gz.sig");
    }

    /** All four installed files, so a test can prove current/ and previous/ did not move by one byte. */
    private List<byte[]> folders() throws IOException {
        List<byte[]> out = new ArrayList<>();
        for (Path p : List.of(currentGz(), currentSig(), previousGz(), previousSig())) {
            out.add(Files.isRegularFile(p) ? Files.readAllBytes(p) : new byte[0]);
        }
        return out;
    }

    private void assertFolders(List<byte[]> before) throws IOException {
        List<byte[]> now = folders();
        for (int i = 0; i < before.size(); i++) {
            assertArrayEquals(before.get(i), now.get(i), "file " + i + " changed");
        }
    }

    /** Same checks as {@link #assertFailedKeepsCurrent}, and previous/ must be byte-identical too. */
    private void assertFailedKeepsBoth(Attempt a, List<byte[]> before) throws IOException {
        assertEquals("failed", a.result());
        assertFalse(a.applied());
        assertFolders(before);
        assertEquals(0, filesIn(WatchtowerFiles.rulebookIncoming(server)));
    }

    @org.junit.jupiter.api.AfterEach
    void clearFault() {
        RulebookUpdate.fault = null;
    }

    private void failAt(String step, int nth) {
        AtomicInteger seen = new AtomicInteger();
        RulebookUpdate.fault = at -> {
            if (at.equals(step) && seen.incrementAndGet() == nth) {
                throw new IOException("injected at " + step);
            }
        };
    }

    private void installFailsAt(String step) throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        failAt(step, 1);
        Attempt a = run(new Fake().serve(signedBundle("6")));
        assertFailedKeepsBoth(a, before);
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());
        assertEquals("1+5", service.current().version());
        // With the fault gone the same install goes through, so nothing was left half done.
        RulebookUpdate.fault = null;
        Attempt ok = run(new Fake().serve(signedBundle("6")));
        assertEquals("ok", ok.result(), ok.reason());
        assertEquals("1+6", service.current().version());
        assertEquals("5", status().get("previous_version").getAsString());
    }

    @Test
    void installFailureWhenSettingPreviousAsideKeepsBothFolders() throws Exception {
        installFailsAt("previous-aside");
    }

    @Test
    void installFailureWhenMovingCurrentToPreviousKeepsBothFolders() throws Exception {
        installFailsAt("current-to-previous");
    }

    @Test
    void installFailureWhenMovingIncomingToCurrentKeepsBothFolders() throws Exception {
        installFailsAt("incoming-to-current");
    }

    @Test
    void firstInstallFailureLeavesNoCurrent() throws Exception {
        confOn();
        failAt("incoming-to-current", 1);
        Attempt a = run(new Fake().serve(signedBundle("5")));
        assertEquals("failed", a.result());
        assertFalse(Files.exists(currentGz()));
        assertFalse(Files.exists(previousGz()));
        assertEquals(0, filesIn(WatchtowerFiles.rulebookIncoming(server)));
        RulebookUpdate.fault = null;
        assertEquals("ok", run(new Fake().serve(signedBundle("5"))).result());
    }

    private void rollbackFailsAt(String step) throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        failAt(step, 1);
        Attempt a = RulebookUpdate.rollback(h, NOW.plusSeconds(5));
        assertFailedKeepsBoth(a, before);
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());
        assertEquals("1+5", service.current().version());
        RulebookUpdate.fault = null;
        Attempt ok = RulebookUpdate.rollback(h, NOW.plusSeconds(10));
        assertEquals("ok", ok.result(), ok.reason());
        assertEquals("4", ok.version());
    }

    @Test
    void rollbackFailureAfterSettingCurrentAsideKeepsBothFolders() throws Exception {
        rollbackFailsAt("rollback-previous-to-current");
    }

    @Test
    void rollbackFailureOnTheLastMoveKeepsBothFolders() throws Exception {
        rollbackFailsAt("rollback-aside-to-previous");
    }

    @Test
    void rollbackFailureOnTheFirstMoveKeepsBothFolders() throws Exception {
        rollbackFailsAt("rollback-current-aside");
    }

    // A crash is an unchecked error thrown past the undo stack: nothing is put back by the failing call itself.

    private void crashAt(String step) {
        RulebookUpdate.fault = at -> {
            if (at.equals(step)) {
                throw new IllegalStateException("crash at " + step);
            }
        };
    }

    private void installCrashThenRollback(String step) throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        crashAt(step);
        Signed six = signedBundle("6");
        assertThrows(IllegalStateException.class, () -> run(new Fake().serve(six)));
        RulebookUpdate.fault = null;
        // The next call puts back what status.json still says: 5 in current/, 4 in previous/.
        Attempt back = RulebookUpdate.rollback(h, NOW.plusSeconds(20));
        assertEquals("ok", back.result(), back.reason());
        assertEquals("4", status().get("current_version").getAsString());
        assertEquals("5", status().get("previous_version").getAsString());
        List<byte[]> after = folders();
        assertArrayEquals(before.get(2), after.get(0), "current/ must hold 4");
        assertArrayEquals(before.get(0), after.get(2), "previous/ must hold 5");
    }

    private void installCrashThenInstall(String step) throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        crashAt(step);
        Signed six = signedBundle("6");
        assertThrows(IllegalStateException.class, () -> run(new Fake().serve(six)));
        RulebookUpdate.fault = null;
        Attempt ok = run(new Fake().serve(six));
        assertEquals("ok", ok.result(), ok.reason());
        assertEquals("6", status().get("current_version").getAsString());
        assertEquals("5", status().get("previous_version").getAsString());
        assertArrayEquals(six.gz(), Files.readAllBytes(currentGz()));
        assertArrayEquals(before.get(0), Files.readAllBytes(previousGz()), "previous/ must hold 5");
        assertEquals(0, filesIn(WatchtowerFiles.rulebookDir(server).resolve("previous.old")));
        assertFalse(Files.exists(WatchtowerFiles.rulebookDir(server).resolve("previous.old")));
    }

    @Test
    void crashAfterPreviousAsideIsRecovered() throws Exception {
        installCrashThenRollback("current-to-previous");
    }

    @Test
    void crashBetweenCurrentToPreviousAndIncomingToCurrentIsRecovered() throws Exception {
        installCrashThenRollback("incoming-to-current");
    }

    @Test
    void crashAtTheFirstInstallMoveIsRecovered() throws Exception {
        installCrashThenRollback("previous-aside");
    }

    /** Crashes an install after current/ went to previous/, so current/ is missing until something recovers. */
    private List<byte[]> crashMidInstall() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        crashAt("incoming-to-current");
        Signed six = signedBundle("6");
        assertThrows(IllegalStateException.class, () -> run(new Fake().serve(six)));
        RulebookUpdate.fault = null;
        assertFalse(Files.exists(currentGz()), "the crash must leave current/ missing");
        return before;
    }

    @Test
    void recoverAtStartupPutsTheFoldersBack() throws Exception {
        List<byte[]> before = crashMidInstall();
        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertFolders(before);
        assertFalse(Files.exists(WatchtowerFiles.rulebookDir(server).resolve("previous.old")));
        assertFalse(RulebookUpdate.recoverAtStartup(server), "nothing is left to put back");
    }

    @Test
    void theFirstWakeRecoversAndLoadsTheOfficialBook() throws Exception {
        List<byte[]> before = crashMidInstall();
        // What boot builds from the broken folders: the official copy is missing, so only the built-in book.
        service.swap(dev.mcstatus.watchtower.core.rulebook.RulebookSources.rebuild(server,
                new ByteArrayInputStream(builtinBytes()), state,
                new dev.mcstatus.watchtower.core.rulebook.RebuildInputs(true, Map.of())));
        assertFalse(hasRule(service, RULE_ID));
        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(60));
        assertEquals("skipped", a.result());
        assertFolders(before);
        assertEquals("1+5", service.current().version());
        assertEquals("5", status().get("loaded_version").getAsString());
    }

    @Test
    void installAfterCrashAtCurrentToPrevious() throws Exception {
        installCrashThenInstall("current-to-previous");
    }

    @Test
    void installAfterCrashAtIncomingToCurrent() throws Exception {
        installCrashThenInstall("incoming-to-current");
    }

    @Test
    void installAfterCrashAtPreviousAside() throws Exception {
        installCrashThenInstall("previous-aside");
    }

    private void rollbackCrashThenRollback(String step) throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        List<byte[]> before = folders();
        crashAt(step);
        assertThrows(IllegalStateException.class, () -> RulebookUpdate.rollback(h, NOW.plusSeconds(5)));
        RulebookUpdate.fault = null;
        // Nothing was lost: the newer book is still current, and the next rollback does what the first meant to.
        Attempt back = RulebookUpdate.rollback(h, NOW.plusSeconds(20));
        assertEquals("ok", back.result(), back.reason());
        assertEquals("4", back.version());
        assertEquals("4", status().get("current_version").getAsString());
        assertEquals("5", status().get("previous_version").getAsString());
        List<byte[]> after = folders();
        assertArrayEquals(before.get(2), after.get(0));
        assertArrayEquals(before.get(0), after.get(2), "the newer book must not be deleted");
        assertFalse(Files.exists(WatchtowerFiles.rulebookDir(server).resolve("swap")));
    }

    @Test
    void rollbackCrashAfterCurrentAsideIsRecovered() throws Exception {
        rollbackCrashThenRollback("rollback-previous-to-current");
    }

    @Test
    void rollbackCrashBeforeTheLastMoveKeepsTheNewerBook() throws Exception {
        rollbackCrashThenRollback("rollback-aside-to-previous");
    }

    @Test
    void failedImportInstallPutsThePairBackAndCanRetry() throws Exception {
        confOn();
        installGood("4");
        Signed s = signedBundle("6");
        dropImport(s);
        List<byte[]> before = folders();
        failAt("incoming-to-current", 1);
        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(10));
        assertEquals("failed", a.result());
        assertFalse(a.applied());
        assertFolders(before);
        Path imp = WatchtowerFiles.rulebookImport(server);
        assertArrayEquals(s.gz(), Files.readAllBytes(imp.resolve("rulebook.json.gz")));
        assertArrayEquals(s.sig(), Files.readAllBytes(imp.resolve("rulebook.json.gz.sig")));
        assertEquals(0, filesIn(WatchtowerFiles.rulebookIncoming(server)));
        assertNotEquals("ok", status().get("import_result").getAsString());
        // A broken move is not a rejected pair: the same files are tried again.
        RulebookUpdate.fault = null;
        Attempt retry = RulebookUpdate.importLocal(h, NOW.plusSeconds(20));
        assertEquals("ok", retry.result(), retry.reason());
        assertEquals("ok", status().get("import_result").getAsString());
        assertEquals(0, filesIn(imp));
    }

    @Test
    void importCrashLeavesTheAdminsFilesInImport() throws Exception {
        confOn();
        installGood("4");
        Signed s = signedBundle("6");
        dropImport(s);
        crashAt("incoming-to-current");
        assertThrows(IllegalStateException.class, () -> RulebookUpdate.importLocal(h, NOW.plusSeconds(10)));
        RulebookUpdate.fault = null;
        Path imp = WatchtowerFiles.rulebookImport(server);
        assertArrayEquals(s.gz(), Files.readAllBytes(imp.resolve("rulebook.json.gz")));
        assertArrayEquals(s.sig(), Files.readAllBytes(imp.resolve("rulebook.json.gz.sig")));
        // The next wake recovers, then installs the same checked pair and only then empties import/.
        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(20));
        assertEquals("ok", a.result(), a.reason());
        assertEquals("6", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());
        assertArrayEquals(s.gz(), Files.readAllBytes(currentGz()));
        assertEquals(0, filesIn(imp));
        assertEquals(0, filesIn(WatchtowerFiles.rulebookIncoming(server)));
    }

    @Test
    void importInstallsTheBytesThatWereChecked() throws Exception {
        confOn();
        installGood("4");
        Signed s = signedBundle("6");
        dropImport(s);
        Path imp = WatchtowerFiles.rulebookImport(server);
        // A file swapped in after the check must not reach current/.
        RulebookUpdate.fault = step -> {
            if (step.equals("current-to-previous")) {
                Files.write(imp.resolve("rulebook.json.gz"), "swapped".getBytes(StandardCharsets.UTF_8));
            }
        };
        Attempt a = RulebookUpdate.importLocal(h, NOW.plusSeconds(10));
        assertEquals("ok", a.result(), a.reason());
        assertArrayEquals(s.gz(), Files.readAllBytes(currentGz()));
    }

    @Test
    void importResultIsOkOnlyAfterInstallSucceeds() throws Exception {
        confOn();
        installGood("4");
        dropImport(signedBundle("6"));
        failAt("current-to-previous", 1);
        RulebookUpdate.importLocal(h, NOW.plusSeconds(10));
        assertNotEquals("ok", status().get("import_result").getAsString());
        assertEquals("4", status().get("current_version").getAsString());
    }

    @Test
    void aBlockedDownloadDoesNotHoldTheLock() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Signed six = signedBundle("6");
        RulebookBodySource slow = url -> {
            inside.countDown();
            try {
                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("test timed out");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            return url.endsWith(".sig") ? six.sig() : six.gz();
        };
        Attempt[] first = new Attempt[1];
        Attempt[] second = new Attempt[1];
        Thread t1 = new Thread(() -> first[0] = RulebookUpdate.attempt(h, NOW.plusSeconds(5), slow));
        Thread t2 = new Thread(() -> second[0] = RulebookUpdate.rollback(h, NOW.plusSeconds(6)));
        t1.start();
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS));
        t2.start();
        t2.join(5_000);
        assertFalse(t2.isAlive(), "rollback must not wait for a download that is still running");
        assertEquals("ok", second[0].result(), second[0].reason());
        assertEquals("4", status().get("current_version").getAsString());
        release.countDown();
        t1.join(10_000);
        assertFalse(t1.isAlive());
        // The install re-read the status after the rollback and saw its marker, so 6 did not undo it (RC L285).
        assertEquals("skipped", first[0].result(), first[0].reason());
        JsonObject st = status();
        assertEquals("4", st.get("current_version").getAsString());
        assertEquals("5", st.get("previous_version").getAsString());
        assertEquals("1+4", service.current().version());
    }

    @Test
    void aRollbackDuringADownloadIsNotUndoneByIt() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Signed six = signedBundle("6");
        RulebookBodySource slow = url -> {
            inside.countDown();
            try {
                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("test timed out");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            return url.endsWith(".sig") ? six.sig() : six.gz();
        };
        Attempt[] first = new Attempt[1];
        Thread t1 = new Thread(() -> first[0] = RulebookUpdate.attempt(h, NOW.plusSeconds(5), slow));
        t1.start();
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS));
        byte[] fourGz = Files.readAllBytes(previousGz());
        Attempt back = RulebookUpdate.rollback(h, NOW.plusSeconds(6));
        assertEquals("ok", back.result(), back.reason());
        release.countDown();
        t1.join(10_000);
        assertFalse(t1.isAlive());
        // The check started before the rollback, so it must not install the newer book over it.
        assertEquals("skipped", first[0].result(), first[0].reason());
        assertFalse(first[0].applied());
        assertEquals("4", status().get("current_version").getAsString());
        assertEquals("5", status().get("previous_version").getAsString());
        assertArrayEquals(fourGz, Files.readAllBytes(currentGz()));
        assertEquals("1+4", service.current().version());
        assertFalse(Files.exists(WatchtowerFiles.rulebookIncoming(server)));
        // A check that starts after the rollback runs as usual (the route's pin is what holds it back).
        Attempt later = run(new Fake().serve(six));
        assertEquals("ok", later.result(), later.reason());
        assertEquals("6", status().get("current_version").getAsString());
    }

    @Test
    void installAndRollbackStillTakeTurns() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        RulebookUpdate.fault = step -> {
            if (step.equals("current-to-previous")) {
                inside.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Signed six = signedBundle("6");
        Attempt[] first = new Attempt[1];
        Attempt[] second = new Attempt[1];
        Thread t1 = new Thread(() -> first[0] = RulebookUpdate.attempt(h, NOW.plusSeconds(5), new Fake().serve(six)));
        Thread t2 = new Thread(() -> second[0] = RulebookUpdate.rollback(h, NOW.plusSeconds(6)));
        t1.start();
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS));
        t2.start();
        t2.join(400);
        assertTrue(t2.isAlive(), "the second caller must wait while an install holds the lock");
        release.countDown();
        t1.join(10_000);
        t2.join(10_000);
        assertEquals("ok", first[0].result(), first[0].reason());
        assertEquals("ok", second[0].result(), second[0].reason());
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("6", status().get("previous_version").getAsString());
    }

    // ------------------------------------------------------------------ due, source

    @Test
    void dueAfter24Hours() throws Exception {
        assertTrue(RulebookUpdate.due(server, NOW));
        confOn();
        installGood("4");
        Instant checked = NOW;
        assertFalse(RulebookUpdate.due(server, checked.plusSeconds(23 * 3600)));
        assertTrue(RulebookUpdate.due(server, checked.plusSeconds(24 * 3600)));
    }

    @Test
    void officialEnabledReadsOnlyTheOfficialValue() throws Exception {
        assertTrue(RulebookUpdate.officialEnabled(server), "absent means official since 12 Dec 2026");
        conf("RULEBOOK_SOURCE=official");
        assertTrue(RulebookUpdate.officialEnabled(server));
        conf("RULEBOOK_SOURCE=builtin");
        assertFalse(RulebookUpdate.officialEnabled(server));
        conf("RULEBOOK_SOURCE=anything");
        assertFalse(RulebookUpdate.officialEnabled(server));
        conf("# RULEBOOK_SOURCE=builtin");
        assertTrue(RulebookUpdate.officialEnabled(server), "a commented line is absent, so the default applies");
    }

    @Test
    void aDuplicateKeyInTheConfIsReadLastWinsLikeTheSettingsPage() throws Exception {
        conf("RULEBOOK_UPDATES=off", "RULEBOOK_SOURCE=official", "RULEBOOK_DEV_URL=https://packs.test",
                "RULEBOOK_UPDATES=on");
        assertTrue(RulebookUpdate.updatesOn(server));
        Fake f = new Fake().serve(signedBundle("5"));
        assertEquals("ok", run(f).result());
        assertEquals(2, f.urls.size());
        conf("RULEBOOK_UPDATES=on", "RULEBOOK_UPDATES=off");
        assertFalse(RulebookUpdate.updatesOn(server));
        conf("RULEBOOK_SOURCE=builtin", "RULEBOOK_SOURCE=official");
        assertTrue(RulebookUpdate.officialEnabled(server));
        conf("# RULEBOOK_UPDATES=off");
        assertTrue(RulebookUpdate.updatesOn(server), "a commented line is absent, so the default applies");
    }

    @Test
    void reloadHonoursTheSourceAndTheSwitches() throws Exception {
        confOn();
        installGood("5");
        assertTrue(hasRule(service, RULE_ID));
        conf("RULEBOOK_SOURCE=builtin");
        RulebookUpdate.reload(h);
        assertFalse(hasRule(service, RULE_ID));
        confOn();
        RulebookUpdate.reload(h);
        assertTrue(hasRule(service, RULE_ID));
    }

    private void overwriteStatus(String json) throws IOException {
        Files.writeString(WatchtowerFiles.rulebookStatus(server), json, StandardCharsets.UTF_8);
    }

    @Test
    void bootRepairsAStatusThatLagsTheFolders() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\"}");

        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());

        byte[] after = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));
        assertFalse(RulebookUpdate.recoverAtStartup(server), "nothing left to repair");
        assertArrayEquals(after, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void bootLeavesAMatchingStatusAlone() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        byte[] before = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));

        assertFalse(RulebookUpdate.recoverAtStartup(server));
        assertArrayEquals(before, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void aFolderMoveBackAlsoRepairsTheStatus() throws Exception {
        crashMidInstall();
        overwriteStatus("{\"current_version\":\"9\"}");

        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());
    }

    @Test
    void anUnreadableStatusIsNotReplacedByTwoVersionKeys() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\",\"last_check_at\":\"2026-01-01T00:00:00Z\",\"last_result\":");
        byte[] before = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));

        assertFalse(RulebookUpdate.recoverAtStartup(server), "nothing is repaired from a status that cannot be read");
        assertArrayEquals(before, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void aStatusThatIsNotAnObjectIsLeftAlone() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("[1,2,3]");
        byte[] before = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));

        assertFalse(RulebookUpdate.recoverAtStartup(server));
        assertArrayEquals(before, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void aMissingStatusIsRebuiltFromTheFolders() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        Files.delete(WatchtowerFiles.rulebookStatus(server));

        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertEquals("5", status().get("current_version").getAsString());
        assertEquals("4", status().get("previous_version").getAsString());
    }

    private static void deleteTree(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    @Test
    void aMissingCurrentFolderLeavesTheStatusAlone() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\",\"last_result\":\"ok\"}");
        byte[] before = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));
        deleteTree(WatchtowerFiles.rulebookCurrent(server));

        assertFalse(RulebookUpdate.recoverAtStartup(server));
        assertArrayEquals(before, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void anInvalidCurrentFolderLeavesTheStatusAlone() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\",\"last_result\":\"ok\"}");
        byte[] before = Files.readAllBytes(WatchtowerFiles.rulebookStatus(server));
        Files.write(currentGz(), new byte[] {1, 2, 3});

        assertFalse(RulebookUpdate.recoverAtStartup(server));
        assertArrayEquals(before, Files.readAllBytes(WatchtowerFiles.rulebookStatus(server)));
    }

    @Test
    void aMissingPreviousFolderDropsThePreviousVersion() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\",\"previous_version\":\"3\"}");
        deleteTree(WatchtowerFiles.rulebookPrevious(server));

        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertEquals("5", status().get("current_version").getAsString());
        assertFalse(status().has("previous_version"));
    }

    @Test
    void anInvalidPreviousFolderDropsThePreviousVersion() throws Exception {
        confOn();
        installGood("4");
        installGood("5");
        overwriteStatus("{\"current_version\":\"4\",\"previous_version\":\"3\"}");
        Files.write(WatchtowerFiles.rulebookPrevious(server).resolve("rulebook.json.gz"), new byte[] {9, 9});

        assertTrue(RulebookUpdate.recoverAtStartup(server));
        assertEquals("5", status().get("current_version").getAsString());
        assertFalse(status().has("previous_version"));
    }

    @Test
    void redirectReasonIsAlwaysTheGeneralSentence() throws Exception {
        confOn();
        Fake other = new Fake();
        other.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.REDIRECT,
                dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.outbound.rulebook_other_host",
                        dev.mcstatus.watchtower.core.rulebook.RulebookText.values()));
        // The check shows one sentence for every redirect, as before R64: the detail stays in the body source.
        String general = "The download was redirected. WatchTower does not follow redirects.";
        assertEquals(general, run(other).reason());
        Fake coded = new Fake();
        coded.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.REDIRECT,
                dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.outbound.rulebook_redirected",
                        dev.mcstatus.watchtower.core.rulebook.RulebookText.values("code", "302")));
        assertEquals(general, run(coded).reason());
        Fake undotted = new Fake();
        undotted.failure = new RulebookBodySource.Failure(RulebookBodySource.Failure.Kind.REDIRECT, "moved elsewhere");
        assertEquals(general, run(undotted).reason());
    }
}
