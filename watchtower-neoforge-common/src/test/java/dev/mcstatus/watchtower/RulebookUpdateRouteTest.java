package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.update.RulebookBodySource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** POST /api/rulebook/update with a fake body source: the five actions of spec 3.6, no network. */
class RulebookUpdateRouteTest {

    private static final String JAR = "1.2.0-beta.2";
    private static final String RULE_ID = "issue.lag.route-test";
    private static final String NL = System.lineSeparator();
    private static final String PATH = "/api/rulebook/update";
    private static final String OFF_LINES = "RULEBOOK_UPDATES=off\nRULEBOOK_PIN=\nRULEBOOK_SOURCE=builtin\n";
    private static final String ON_LINES = "RULEBOOK_UPDATES=on\nRULEBOOK_SOURCE=official\n"
            + "RULEBOOK_DEV_URL=https://packs.test\n";

    @TempDir
    Path server;

    private KeyPair pair;
    private RulebookService service;
    private RulebookRoutes.Context ctx;
    private Fake fake;

    private static final class Fake implements RulebookBodySource {
        final List<String> urls = new ArrayList<>();
        byte[] gz;
        byte[] sig;

        @Override
        public byte[] read(String url) {
            urls.add(url);
            return url.endsWith(".sig") ? sig : gz;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        RulebookRoutes.keysForTest = List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
        fake = new Fake();
        RulebookRoutes.bodySourceForTest = userAgent -> fake;
        service = RulebookService.builtin();
        ctx = new RulebookRoutes.Context(server, WatchtowerFiles.conf(server), service, new InMemoryStateStore(),
                new InMemoryOpsStore(), JAR);
        RulebookRuntime.install(service, List.of());
        Files.createDirectories(WatchtowerFiles.conf(server).getParent());
    }

    @AfterEach
    void tearDown() {
        RulebookRoutes.keysForTest = null;
        RulebookRoutes.bodySourceForTest = null;
        DashboardAuthServices.setAuditPathForTest(null);
        RulebookRuntime.clearForTest();
    }

    // ------------------------------------------------------------------ helpers

    private static SessionManager.SessionState session(AccountRole role) {
        return new SessionManager.SessionState("s1", "acct-" + role.wire(), role.wire() + "-user", role, 0L,
                Long.MAX_VALUE, false, false, false);
    }

    private RulebookRoutes.Result post(AccountRole role, String json) {
        return RulebookRoutes.handle("POST", PATH, JsonParser.parseString(json).getAsJsonObject(), session(role),
                ctx);
    }

    private Path conf() {
        return WatchtowerFiles.conf(server);
    }

    private void writeConf(String text) throws IOException {
        Files.writeString(conf(), text, StandardCharsets.UTF_8);
    }

    private String confText() throws IOException {
        return Files.readString(conf(), StandardCharsets.UTF_8);
    }

    private List<AuditEvent> audit(String event) {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500).stream()
                .filter(e -> e.event().equals(event)).toList();
    }

    private static boolean hasOfficialRule(RulebookService s) {
        return s.current().rules().stream().anyMatch(r -> r.source() == Source.OFFICIAL);
    }

    private static byte[] pack(String version) throws IOException {
        Path root = Files.createTempDirectory("rb-route-test");
        try {
            Files.writeString(root.resolve("rulebook.yaml"),
                    "id: test" + NL + "version: \"" + version + "\"" + NL, StandardCharsets.UTF_8);
            Path rule = root.resolve("rules").resolve(RULE_ID.replace('.', '/') + ".yaml");
            Files.createDirectories(rule.getParent());
            Files.writeString(rule, """
                    id: %s
                    shows_on: issues
                    applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                    priority: 50
                    when: { fact: mc.tps.overworld.mspt, above: 50 }
                    result: { severity: warning }
                    text: { summary: Tick lag detected }
                    """.formatted(RULE_ID), StandardCharsets.UTF_8);
            Path out = root.resolve("out.json.gz");
            LoadResult r = RulebookLoader.bundleFolder(root, out);
            assertEquals(List.of(), r.diagnostics().stream()
                    .filter(d -> d.level() == Diagnostic.Level.ERROR).toList());
            return Files.readAllBytes(out);
        } finally {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private byte[] sign(byte[] gz) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update(gz);
        return HexFormat.of().formatHex(s.sign()).getBytes(StandardCharsets.UTF_8);
    }

    private void serve(String version) throws Exception {
        fake.gz = pack(version);
        fake.sig = sign(fake.gz);
    }

    /** Downloads one version through the route itself, with the conf the test already wrote. */
    private void download(String version) throws Exception {
        serve(version);
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"check\"}");
        assertEquals("ok", r.body().get("result").getAsString(), r.body().toString());
        assertEquals(dev.mcstatus.watchtower.core.update.RulebookUpdate.officialEnabled(server), r.body().get("applied").getAsBoolean());
    }

    private JsonObject status() throws IOException {
        return JsonParser.parseString(Files.readString(WatchtowerFiles.rulebookStatus(server))).getAsJsonObject();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void checkWhileOff() throws Exception {
        // Updates are on when the key is missing (12 Dec 2026), so "off" now has to be written.
        writeConf(OFF_LINES);
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"check\"}");
        assertEquals(200, r.status());
        assertEquals("Rulebook updates are off.", r.body().get("last_reason").getAsString());
        assertEquals("skipped", r.body().get("result").getAsString());
        assertFalse(r.body().get("applied").getAsBoolean());
        assertEquals(1, audit("rulebook_update").size());
        assertTrue(fake.urls.isEmpty());
    }

    @Test
    void manualCheckRunsBeforeSetupIsFinished() throws Exception {
        writeConf(ON_LINES);
        assertFalse(Files.exists(WatchtowerPaths.watchtowerRoot(server).resolve(SetupWizardStore.FILE)));
        serve("5");
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"check\"}");
        assertEquals("ok", r.body().get("result").getAsString(), r.body().toString());
        assertEquals(2, fake.urls.size(), "the owner asked, so the check does not wait for setup");
    }

    @Test
    void pinWritesKey() throws Exception {
        String before = "LOOKBACK_HOURS=24\r\nTPS_WARN=15.0\r\nRULEBOOK_PIN=\r\n# a note\r\n";
        writeConf(before);
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"pin\",\"version\":\"3\"}");
        assertEquals(200, r.status());
        assertEquals("ok", r.body().get("result").getAsString());
        assertEquals("3", r.body().get("pin").getAsString());
        assertEquals(before.replace("RULEBOOK_PIN=\r", "RULEBOOK_PIN=3\r"), confText());
        assertTrue(fake.urls.isEmpty());
        assertEquals(1, audit("conf_line_written").size());
        assertEquals("RULEBOOK_PIN=3", audit("conf_line_written").get(0).target());
        assertEquals(1, audit("rulebook_update").size());
    }

    @Test
    void pinEmptyClears() throws Exception {
        writeConf("RULEBOOK_PIN=3\n");
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"pin\",\"version\":\"\"}");
        assertEquals(200, r.status());
        assertTrue(r.body().get("pin").isJsonNull());
        assertEquals("RULEBOOK_PIN=", confText().strip());
    }

    @Test
    void builtinWritesSourceAndReloads() throws Exception {
        writeConf(ON_LINES);
        download("5");
        assertTrue(hasOfficialRule(service));
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"builtin\"}");
        assertEquals(200, r.status());
        assertEquals("ok", r.body().get("result").getAsString());
        assertTrue(confText().contains("RULEBOOK_SOURCE=builtin"));
        assertFalse(confText().contains("RULEBOOK_SOURCE=official"));
        assertFalse(hasOfficialRule(service));
        assertEquals("builtin", r.body().get("source").getAsString());
        assertEquals("RULEBOOK_SOURCE=builtin", audit("conf_line_written").get(0).target());
    }

    @Test
    void officialWritesSourceAndReloads() throws Exception {
        writeConf(ON_LINES.replace("official", "builtin"));
        download("5");
        assertFalse(hasOfficialRule(service), "staying on built-in does not swap the book");
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"official\"}");
        assertEquals(200, r.status());
        assertTrue(confText().contains("RULEBOOK_SOURCE=official"));
        assertTrue(hasOfficialRule(service));
        assertEquals("official", r.body().get("source").getAsString());
        assertEquals("5", r.body().get("current_version").getAsString());
        assertEquals(1, audit("conf_line_written").size());
    }

    @Test
    void aSettingsSaveOfTheSourceReloadsTheLiveBookAndTheLoadedLine() throws Exception {
        writeConf(ON_LINES + "RULEBOOK_SOURCE=builtin\n");
        download("5");
        assertFalse(hasOfficialRule(service));
        writeConf(ON_LINES);
        RulebookRoutes.reloadAfterSettings(ctx);
        assertTrue(hasOfficialRule(service));
        assertEquals("5", status().get("loaded_version").getAsString());
        assertEquals("official", status().get("loaded_source").getAsString());
        writeConf(ON_LINES + "RULEBOOK_SOURCE=builtin\n");
        RulebookRoutes.reloadAfterSettings(ctx);
        assertFalse(hasOfficialRule(service));
        assertFalse(status().has("loaded_version"));
        assertEquals("builtin", status().get("loaded_source").getAsString());
    }

    @Test
    void rollbackPinsRestoredVersion() throws Exception {
        writeConf(ON_LINES);
        download("4");
        download("5");
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"rollback\"}");
        assertEquals(200, r.status());
        assertEquals("ok", r.body().get("result").getAsString(), r.body().toString());
        assertTrue(confText().contains("RULEBOOK_PIN=4"));
        assertEquals(1, audit("rulebook_rollback").size());
        assertEquals("ok", audit("rulebook_rollback").get(0).result());
        assertEquals("RULEBOOK_PIN=4", audit("conf_line_written").get(0).target());
        assertEquals("4", status().get("current_version").getAsString());
        assertEquals("Restored 4 and pinned updates to it.", r.body().get("last_reason").getAsString());

        serve("6");
        fake.urls.clear();
        RulebookRoutes.Result next = post(AccountRole.ADMIN, "{\"action\":\"check\"}");
        assertEquals("skipped", next.body().get("result").getAsString());
        assertEquals("Updates are pinned to 4.", next.body().get("last_reason").getAsString());
        assertEquals("4", status().get("current_version").getAsString());
    }

    @Test
    void rollbackToAVersionThatCannotBePinnedStillRestoresAndSaysSo() throws Exception {
        writeConf(ON_LINES);
        download("4 beta");
        download("5");
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"rollback\"}");
        assertEquals("ok", r.body().get("result").getAsString(), r.body().toString());
        assertEquals("4 beta", status().get("current_version").getAsString());
        assertEquals("Restored 4 beta, but the pin could not be saved. The next daily check may install the newer rulebook again.",
                r.body().get("last_reason").getAsString());
        assertFalse(confText().contains("RULEBOOK_PIN"));
        assertEquals(0, audit("conf_line_written").size());
    }

    @Test
    void rollbackWhoseConfWriteFailsStillRestoresAndSaysSo() throws Exception {
        writeConf(ON_LINES);
        download("4");
        download("5");
        Path blocker = Files.writeString(server.resolve("not-a-folder"), "x");
        RulebookRoutes.Context broken = new RulebookRoutes.Context(server, blocker.resolve("watchtower.conf"),
                service, new InMemoryStateStore(), new InMemoryOpsStore(), JAR);
        RulebookRoutes.Result r = RulebookRoutes.handle("POST", PATH,
                JsonParser.parseString("{\"action\":\"rollback\"}").getAsJsonObject(), session(AccountRole.ADMIN),
                broken);
        assertEquals("ok", r.body().get("result").getAsString(), r.body().toString());
        assertEquals("4", status().get("current_version").getAsString());
        assertEquals("Restored 4, but the pin could not be saved. The next daily check may install the newer rulebook again.",
                r.body().get("last_reason").getAsString());
    }

    @Test
    void failedRollbackWritesNoPin() throws Exception {
        writeConf(ON_LINES);
        String before = confText();
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"action\":\"rollback\"}");
        assertEquals(200, r.status());
        assertEquals("failed", r.body().get("result").getAsString());
        assertEquals("There is no previous rulebook to restore.", r.body().get("last_reason").getAsString());
        assertEquals(before, confText());
        assertEquals(1, audit("rulebook_rollback").size());
        assertEquals("failed", audit("rulebook_rollback").get(0).result());
        assertEquals(0, audit("conf_line_written").size());
    }

    @Test
    void switchKeepsBuiltinSource() throws Exception {
        writeConf(ON_LINES);
        download("5");
        writeConf(ON_LINES.replace("official", "builtin"));
        RulebookRuntime.install(service, List.of());
        RulebookRoutes.Result sw = RulebookRoutes.handle("POST", RulebookRoutes.PATH_SWITCH,
                JsonParser.parseString("{\"id\":\"" + RULE_ID + "\",\"on\":false}").getAsJsonObject(),
                session(AccountRole.ADMIN), ctx);
        // The switch is refused or accepted; either way no official rule may appear.
        assertEquals(200, sw.status());
        assertFalse(hasOfficialRule(service));
        RulebookRoutes.Result back = RulebookRoutes.handle("POST", RulebookRoutes.PATH_SWITCH,
                JsonParser.parseString("{\"id\":\"" + RULE_ID + "\",\"on\":true}").getAsJsonObject(),
                session(AccountRole.ADMIN), ctx);
        assertEquals(200, back.status());
        assertFalse(hasOfficialRule(service));
    }

    @Test
    void unknownActionIs400() {
        assertEquals(400, post(AccountRole.ADMIN, "{\"action\":\"explode\"}").status());
        assertEquals(400, post(AccountRole.ADMIN, "{}").status());
        assertEquals(400, post(AccountRole.ADMIN, "{\"action\":\"pin\"}").status());
        assertEquals(400, post(AccountRole.ADMIN, "{\"action\":\"pin\",\"version\":\"a b\\nRULEBOOK_SOURCE=official\"}")
                .status());
    }

    @Test
    void a404FromTheHostIsReportedAsNotPublished() throws Exception {
        assertEquals("not_published", RulebookRoutes.reasonCode("Server answered 404."));
        assertNull(RulebookRoutes.reasonCode("Server answered 500."));
        assertNull(RulebookRoutes.reasonCode("The download timed out."));
        assertNull(RulebookRoutes.reasonCode(null));
    }

    @Test
    void getMethodIs405AndUpdateObjectHasThirteenKeys() throws Exception {
        assertEquals(405, RulebookRoutes.handle("GET", PATH, null, session(AccountRole.ADMIN), ctx).status());
        writeConf(OFF_LINES);
        JsonObject summary = RulebookRoutes.handle("GET", "/api/rulebook", null, session(AccountRole.VIEWER), ctx)
                .body();
        JsonObject update = summary.getAsJsonObject("update");
        assertEquals(Set.of("updates_enabled", "source", "pin", "loaded_version", "loaded_at", "current_version",
                "previous_version", "last_check_at", "last_result", "last_reason", "last_reason_code",
                "import_result", "import_reason"), update.keySet());
        assertFalse(update.get("updates_enabled").getAsBoolean());
        assertEquals("builtin", update.get("source").getAsString());
        assertTrue(update.get("pin").isJsonNull());
        assertTrue(update.get("loaded_version").isJsonNull());
    }
}
