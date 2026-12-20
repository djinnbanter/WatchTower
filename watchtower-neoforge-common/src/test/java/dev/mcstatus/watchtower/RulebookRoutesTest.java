package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookRoutesTest {

    private static final String CRASH_ID = "crash.create.contraption-null-axis";
    private static final String SWITCH = "/api/rulebook/rules/switch";

    @TempDir
    Path server;

    private StateStore state;
    private RulebookService service;
    private RulebookRoutes.Context ctx;

    @BeforeEach
    void setUp() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        // The switch route writes through the state batch, so the test reads and writes the same state file.
        state = StorageHandles.stateView(WatchtowerPaths.statePath(server));
        service = RulebookService.builtin();
        ctx = new RulebookRoutes.Context(server, WatchtowerPaths.confPath(server), service, state,
                new InMemoryOpsStore(), "1.2.0-beta.2");
        RulebookRuntime.install(service, List.of());
    }

    @AfterEach
    void tearDown() {
        DashboardAuthServices.setAuditPathForTest(null);
        RulebookRoutes.beforeSwapForTest = null;
        RulebookRoutes.keysForTest = null;
        RulebookRuntime.clearForTest();
    }

    private static SessionManager.SessionState session(AccountRole role) {
        return new SessionManager.SessionState("s1", "acct-" + role.wire(), role.wire() + "-user", role, 0L,
                Long.MAX_VALUE, false, false, false);
    }

    private RulebookRoutes.Result get(String path) {
        return RulebookRoutes.handle("GET", path, null, session(AccountRole.VIEWER), ctx);
    }

    private RulebookRoutes.Result post(AccountRole role, String json) {
        return RulebookRoutes.handle("POST", SWITCH, JsonParser.parseString(json).getAsJsonObject(), session(role),
                ctx);
    }

    private List<AuditEvent> auditRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500);
    }

    private static JsonObject ruleRow(JsonObject rules, String id) {
        for (JsonElement e : rules.getAsJsonArray("rules")) {
            if (id.equals(e.getAsJsonObject().get("id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    /** Puts one rule in a signed official copy, the way the update step leaves it. */
    private void writeOfficial(String ruleJson) throws Exception {
        String json = "{\"id\":\"test\",\"version\":\"2\",\"limits\":{},\"lists\":{},\"text\":{},\"rules\":["
                + ruleJson + "]}";
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bo)) {
            gz.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] bytes = bo.toByteArray();
        Path copy = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(copy.getParent());
        Files.write(copy, bytes);
        java.security.KeyPair pair = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] enc = pair.getPublic().getEncoded();
        RulebookRoutes.keysForTest = List.of(java.util.Arrays.copyOfRange(enc, enc.length - 32, enc.length));
        java.security.Signature sig = java.security.Signature.getInstance("Ed25519");
        sig.initSign(pair.getPrivate());
        sig.update(bytes);
        Files.writeString(copy.resolveSibling(copy.getFileName() + ".sig"),
                java.util.HexFormat.of().formatHex(sig.sign()));
    }

    private static String officialRule(String id, String fact, String text) {
        return "{\"file\":\"rules/" + id.replace('.', '/') + ".yaml\",\"rule\":{\"id\":\"" + id
                + "\",\"shows_on\":\"issues\",\"priority\":50,"
                + "\"applies_to\":{\"minecraft\":[\"all versions\"],\"loader\":[\"all loaders\"]},"
                + "\"when\":{\"fact\":\"" + fact + "\",\"above\":50},\"result\":{\"severity\":\"warning\"},"
                + "\"text\":" + text + "}}";
    }

    @Test
    void limitsRouteListsDisplayLimitsFromTheLiveResolver() throws Exception {
        RulebookRoutes.Result r = get("/api/rulebook/limits");
        assertEquals(200, r.status());
        assertEquals(Set.of("limits"), r.body().keySet());
        java.util.Map<String, JsonObject> byName = new java.util.HashMap<>();
        for (JsonElement e : r.body().getAsJsonArray("limits")) {
            JsonObject o = e.getAsJsonObject();
            assertEquals(Set.of("name", "value", "source"), o.keySet());
            byName.put(o.get("name").getAsString(), o);
        }
        // R61 plan GAP-01: "Add display: true to the six limits" (limit.spark.tick_*) -> 13 bands/backup + 6 = 19.
        assertEquals(19, byName.size());
        assertEquals(15.0, byName.get("limit.spark.tick_tps_critical").get("value").getAsDouble());
        assertEquals(18.0, byName.get("limit.spark.tick_tps_warn").get("value").getAsDouble());
        assertEquals(100.0, byName.get("limit.spark.tick_mspt_critical").get("value").getAsDouble());
        assertEquals(60.0, byName.get("limit.spark.tick_mspt_warn").get("value").getAsDouble());
        assertEquals(1000.0, byName.get("limit.spark.tick_hitch_critical_ms").get("value").getAsDouble());
        assertEquals(250.0, byName.get("limit.spark.tick_hitch_warn_ms").get("value").getAsDouble());
        assertEquals(50000.0, byName.get("limit.backup.verify_warn_files").get("value").getAsDouble());
        assertEquals(18.0, byName.get("limit.band.tps.warn").get("value").getAsDouble());
        assertEquals("built-in", byName.get("limit.band.tps.warn").get("source").getAsString());
        assertEquals(85.0, byName.get("limit.band.disk_pct.danger").get("value").getAsDouble());
        for (String name : byName.keySet()) {
            assertTrue(service.current().limitDefs().get(name).display(), name);
        }
        assertFalse(service.current().limitDefs().values().stream().allMatch(d -> d.display()),
                "book must hold at least one non-display limit for this test to mean something");
    }

    @Test
    void limitsRouteSeesConfAndRefusesPost() {
        service.useConf(dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("DISK_WARN_PCT=95\n"));
        RulebookRoutes.Result r = get("/api/rulebook/limits");
        JsonObject disk = null;
        for (JsonElement e : r.body().getAsJsonArray("limits")) {
            if ("limit.band.disk_pct.danger".equals(e.getAsJsonObject().get("name").getAsString())) {
                disk = e.getAsJsonObject();
            }
        }
        assertNotNull(disk);
        assertEquals(95.0, disk.get("value").getAsDouble());
        assertEquals("conf", disk.get("source").getAsString());
        assertEquals(405, RulebookRoutes.handle("POST", "/api/rulebook/limits", new JsonObject(),
                session(AccountRole.ADMIN), ctx).status());
        assertTrue(RulebookRoutes.handles("/api/rulebook/limits"));
    }

    @Test
    void numberOnlyOfficialLimitStillLosesToConfAndStaysListed() {
        var official = new dev.mcstatus.watchtower.core.rulebook.Rulebook("o", "2", List.of(),
                java.util.Map.of("limit.band.tps.warn", 19), java.util.Map.of(), java.util.Map.of(), Set.of());
        service.swap(dev.mcstatus.watchtower.core.rulebook.RulebookSources.merge(service.current(), official,
                dev.mcstatus.watchtower.core.rulebook.Switches.none()));
        service.useConf(dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("TPS_WARN=18\n"));
        JsonObject tps = null;
        for (JsonElement e : get("/api/rulebook/limits").body().getAsJsonArray("limits")) {
            if ("limit.band.tps.warn".equals(e.getAsJsonObject().get("name").getAsString())) {
                tps = e.getAsJsonObject();
            }
        }
        assertNotNull(tps);
        assertEquals(18.0, tps.get("value").getAsDouble());
        assertEquals("conf", tps.get("source").getAsString());
    }

    @Test
    void rulebookSummaryShape() {
        RulebookRoutes.Result r = get("/api/rulebook");
        assertEquals(200, r.status());
        JsonObject body = r.body();
        assertEquals(Set.of("merged_version", "sources", "switched_off", "paused", "needs_newer", "update"), body.keySet());
        JsonArray sources = body.getAsJsonArray("sources");
        assertEquals(2, sources.size());
        assertEquals("builtin", sources.get(0).getAsJsonObject().get("source").getAsString());
        assertEquals("official", sources.get(1).getAsJsonObject().get("source").getAsString());
        JsonObject builtin = sources.get(0).getAsJsonObject();
        assertTrue(builtin.get("rules").getAsInt() > 0);
        assertEquals(Set.of("source", "version", "rules", "diagnostics", "messages"), builtin.keySet());
        assertEquals(0, body.get("switched_off").getAsInt());
        assertEquals(0, body.get("needs_newer").getAsInt());
        assertEquals(0, body.get("paused").getAsInt());
    }

    private static dev.mcstatus.watchtower.core.rulebook.Rule builtinRule(String id) {
        return RulebookService.builtinBook().rules().stream().filter(r -> r.id().equals(id)).findFirst()
                .orElseThrow();
    }

    @Test
    void pausedCountAndNote() {
        dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.clear();
        try {
            dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.pause(builtinRule(CRASH_ID), 42);
            assertEquals(1, get("/api/rulebook").body().get("paused").getAsInt());
            JsonObject row = ruleRow(get("/api/rulebook/rules").body(), CRASH_ID);
            assertTrue(row.get("note").getAsString()
                    .contains("paused for about 42 more minutes after slow regex searches"), row.toString());
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.clear();
        }
    }

    @Test
    void aPausedRuleTheAdminSwitchedOffIsNotCounted() {
        dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.clear();
        try {
            assertEquals(200, post(AccountRole.ADMIN, "{\"id\":\"" + CRASH_ID + "\",\"on\":false}").status());
            dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.pause(builtinRule(CRASH_ID), 42);
            assertEquals(0, get("/api/rulebook").body().get("paused").getAsInt());
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulePausesTestAccess.clear();
        }
    }

    @Test
    void rulesListShape() {
        JsonObject body = get("/api/rulebook/rules").body();
        assertEquals(Set.of("rules", "unknown_switches", "groups"), body.keySet());
        assertTrue(body.getAsJsonArray("rules").size() > 0);
        Set<String> rowKeys = Set.of("id", "title", "source", "version", "shows_on", "on", "needs_newer",
                "waiting_for_data", "replaced_by", "note",
                "last_matched_at");
        for (JsonElement e : body.getAsJsonArray("rules")) {
            assertEquals(rowKeys, e.getAsJsonObject().keySet());
        }
        JsonObject groups = body.getAsJsonObject("groups");
        assertEquals(6, groups.getAsJsonArray("detector_checks").size());
        JsonArray packs = groups.getAsJsonArray("pack_switches");
        assertEquals(10, packs.size());
        assertEquals(Set.of("key", "on"), packs.get(0).getAsJsonObject().keySet());
    }

    @Test
    void sourceMessagesCarryTheConfNotices() {
        RulebookRuntime.install(service, List.of("watchtower.conf names create-contraption-npe, which is now "
                + CRASH_ID + ". Change the line to " + CRASH_ID + " when convenient."));
        JsonObject builtin = get("/api/rulebook").body().getAsJsonArray("sources").get(0).getAsJsonObject();
        JsonArray messages = builtin.getAsJsonArray("messages");
        assertTrue(messages.get(0).getAsString().contains("create-contraption-npe"));
        assertTrue(messages.get(0).getAsString().contains(CRASH_ID));
    }

    @Test
    void adminSwitchOffPersistsAndAudits() throws Exception {
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"id\":\"" + CRASH_ID + "\",\"on\":false}");
        assertEquals(200, r.status());
        assertEquals(CRASH_ID, r.body().get("id").getAsString());
        assertFalse(r.body().get("on").getAsBoolean());
        JsonObject saved = state.read().getAsJsonObject("rulebook_switches").getAsJsonObject(CRASH_ID);
        assertFalse(saved.get("on").getAsBoolean());
        assertEquals("admin-user", saved.get("by").getAsString());
        assertFalse(saved.get("at").getAsString().isBlank());
        java.time.OffsetDateTime.parse(saved.get("at").getAsString());
        assertTrue(service.current().rules().stream().noneMatch(x -> x.id().equals(CRASH_ID)),
                "the live book no longer holds the rule");
        List<AuditEvent> rows = auditRows();
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("rule_switched", rows.get(0).event());
        assertEquals(CRASH_ID, rows.get(0).target());
        assertEquals("off", rows.get(0).detail());
        assertTrue(rows.stream().noneMatch(x -> x.event().equals("api_write")));
        assertEquals(1, get("/api/rulebook").body().get("switched_off").getAsInt());

        RulebookRoutes.Result back = post(AccountRole.ADMIN, "{\"id\":\"" + CRASH_ID + "\",\"on\":true}");
        assertEquals(200, back.status());
        assertTrue(back.body().get("on").getAsBoolean());
        assertTrue(service.current().rules().stream().anyMatch(x -> x.id().equals(CRASH_ID)));
        assertFalse(state.read().has("rulebook_switches"));
    }

    @Test
    void switchKeepsTheRestOfTheStateDocument() throws Exception {
        JsonObject doc = new JsonObject();
        doc.addProperty("last_run", "2026-11-01T10:00:00+00:00");
        state.write(doc);
        post(AccountRole.OWNER, "{\"id\":\"" + CRASH_ID + "\",\"on\":false}");
        assertEquals("2026-11-01T10:00:00+00:00", state.read().get("last_run").getAsString());
    }

    @Test
    void unknownIdIs404() {
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"id\":\"crash.nothing.here\",\"on\":false}");
        assertEquals(404, r.status());
        assertEquals("No rule with that id.", r.body().get("error").getAsString());
        assertEquals(0, auditRows().size());
    }

    @Test
    void unknownSwitchListedAndClearable() throws Exception {
        JsonObject doc = new JsonObject();
        JsonObject sw = new JsonObject();
        sw.addProperty("issue.gone.rule", false);
        doc.add("rulebook_switches", sw);
        state.write(doc);
        JsonArray unknown = get("/api/rulebook/rules").body().getAsJsonArray("unknown_switches");
        assertEquals(1, unknown.size());
        assertEquals("issue.gone.rule", unknown.get(0).getAsString());

        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"id\":\"issue.gone.rule\",\"on\":null}");
        assertEquals(200, r.status());
        assertFalse(state.read().has("rulebook_switches")
                && state.read().getAsJsonObject("rulebook_switches").has("issue.gone.rule"));
        List<String> events = new ArrayList<>();
        auditRows().forEach(e -> events.add(e.event()));
        assertEquals(1, events.stream().filter("rule_switch_cleared"::equals).count(), events.toString());
        assertEquals(0, get("/api/rulebook/rules").body().getAsJsonArray("unknown_switches").size());
    }

    @Test
    void nullOnForAKnownRuleIsRefused() {
        assertEquals(400, post(AccountRole.ADMIN, "{\"id\":\"" + CRASH_ID + "\",\"on\":null}").status());
    }

    @Test
    void needsNewerCannotBeSwitchedOn() throws Exception {
        writeOfficial(officialRule("issue.lag.future", "fact.not.real", "{\"summary\":\"Needs a newer WatchTower\"}"));
        JsonObject row = ruleRow(get("/api/rulebook/rules").body(), "issue.lag.future");
        assertNotNull(row);
        assertTrue(row.get("needs_newer").getAsBoolean());
        assertEquals(1, get("/api/rulebook").body().get("needs_newer").getAsInt());
        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"id\":\"issue.lag.future\",\"on\":true}");
        assertEquals(409, r.status());
        assertEquals("This rule needs a newer WatchTower.", r.body().get("error").getAsString());
        assertFalse(state.read().has("rulebook_switches"));
    }

    @Test
    void lastMatchedAtComesFromTheIssuesLedger() throws Exception {
        JsonObject doc = new JsonObject();
        JsonArray live = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", CRASH_ID);
        a.addProperty("last_seen", "2026-10-30T08:00:00+00:00");
        live.add(a);
        JsonObject b = new JsonObject();
        b.addProperty("id", CRASH_ID);
        b.addProperty("last_seen", "2026-11-01T09:30:00+00:00");
        live.add(b);
        doc.add("issues_live", live);
        InMemoryOpsStore ops = InMemoryOpsStore.seeded(doc, server.resolve("state.json"));
        ctx = new RulebookRoutes.Context(server, ctx.confPath(), service, state, ops, "1.2.0-beta.2");
        JsonObject all = get("/api/rulebook/rules").body();
        assertEquals("2026-11-01T09:30:00+00:00", ruleRow(all, CRASH_ID).get("last_matched_at").getAsString());
        for (JsonElement e : all.getAsJsonArray("rules")) {
            if (!e.getAsJsonObject().get("id").getAsString().equals(CRASH_ID)) {
                assertTrue(e.getAsJsonObject().get("last_matched_at").isJsonNull());
                break;
            }
        }
    }

    @Test
    void packSwitchesReadTheConf() throws Exception {
        Files.createDirectories(ctx.confPath().getParent());
        Files.writeString(ctx.confPath(), "JOIN_CLINIC_ENABLED=false\n");
        JsonObject groups = get("/api/rulebook/rules").body().getAsJsonObject("groups");
        java.util.Map<String, Boolean> byKey = new java.util.HashMap<>();
        for (JsonElement e : groups.getAsJsonArray("pack_switches")) {
            byKey.put(e.getAsJsonObject().get("key").getAsString(), e.getAsJsonObject().get("on").getAsBoolean());
        }
        assertEquals(Boolean.FALSE, byKey.get("JOIN_CLINIC_ENABLED"));
        assertEquals(Boolean.TRUE, byKey.get("WORLD_PRESSURE_ENABLED"));
        assertEquals("JOIN_CLINIC_ENABLED=false\n", Files.readString(ctx.confPath()),
                "the conf is read, never written");
    }

    @Test
    void groupSwitchWritesOneConfLine() throws Exception {
        String world = "issue.world.chunk-save-backlog";
        String sibling = "issue.world.heavy-chunk-generation";
        String join = null;
        for (JsonElement e : get("/api/rulebook/rules").body().getAsJsonArray("rules")) {
            String id = e.getAsJsonObject().get("id").getAsString();
            if (id.startsWith("issue.join.")) {
                join = id;
                break;
            }
        }
        assertNotNull(join);

        String ten = "# WatchTower settings\n"
                + "DASHBOARD_PORT=8787\n"
                + "\n"
                + "# checks\n"
                + "JOIN_CLINIC_ENABLED=true\n"
                + "WORLD_PRESSURE_ENABLED=true\n"
                + "DISK_WARN_PCT=82\n"
                + "LOG_STALE_MINUTES=20\n"
                + "# end of the file\n"
                + "BACKUP_STALE_HOURS=36\n";
        Files.createDirectories(ctx.confPath().getParent());
        Files.writeString(ctx.confPath(), ten);

        RulebookRoutes.Result r = post(AccountRole.ADMIN, "{\"id\":\"" + world + "\",\"on\":false}");
        assertEquals(200, r.status(), String.valueOf(r.body()));
        assertFalse(r.body().get("on").getAsBoolean());
        assertEquals(ten.replace("WORLD_PRESSURE_ENABLED=true", "WORLD_PRESSURE_ENABLED=false"), Files.readString(ctx.confPath()),
                "exactly one line changes; the other nine are byte-identical");
        List<AuditEvent> rows = auditRows().stream().filter(x -> !x.event().equals("write_denied")).toList();
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("conf_line_written", rows.get(0).event());
        assertEquals("WORLD_PRESSURE_ENABLED=false", rows.get(0).target());
        assertTrue(rows.stream().noneMatch(x -> x.event().equals("rule_switched")));
        assertFalse(state.read().has("rulebook_switches"), "the conf is the switch, not a state entry");

        JsonObject list = get("/api/rulebook/rules").body();
        assertFalse(ruleRow(list, world).get("on").getAsBoolean());
        assertFalse(ruleRow(list, sibling).get("on").getAsBoolean(), "the whole group reads off");
        assertTrue(ruleRow(list, join).get("on").getAsBoolean(), "another group stays on");

        String afterOff = Files.readString(ctx.confPath());
        assertEquals(400, post(AccountRole.ADMIN, "{\"id\":\"" + world + "\",\"on\":\"no\"}").status());
        assertEquals(afterOff, Files.readString(ctx.confPath()), "a bad request writes nothing");

        RulebookRoutes.Result back = post(AccountRole.ADMIN, "{\"id\":\"" + sibling + "\",\"on\":true}");
        assertEquals(200, back.status());
        assertEquals(ten, Files.readString(ctx.confPath()), "switching back restores the original bytes");
        assertTrue(ruleRow(get("/api/rulebook/rules").body(), world).get("on").getAsBoolean());
    }

    @Test
    void theRulesListAndTheDetectorChecksAgreeOnOddConfValues() throws Exception {
        Files.createDirectories(ctx.confPath().getParent());
        for (String v : new String[] {"maybe", "on", "enabled", "false", "0", "yes", "TRUE", ""}) {
            Files.writeString(ctx.confPath(), "WORLD_PRESSURE_ENABLED=" + v + "\n");
            JsonObject body = get("/api/rulebook/rules").body();
            boolean check = false;
            for (JsonElement e : body.getAsJsonObject("groups").getAsJsonArray("detector_checks")) {
                if ("WORLD_PRESSURE_ENABLED".equals(e.getAsJsonObject().get("key").getAsString())) {
                    check = e.getAsJsonObject().get("enabled").getAsBoolean();
                }
            }
            assertEquals(check, ruleRow(body, "issue.world.chunk-save-backlog").get("on").getAsBoolean(),
                    "the rule row and the check agree for '" + v + "'");
        }
    }

    @Test
    void crashRuleLastMatchedIsNullEvenWhenAReviewNamesIt() throws Exception {
        JsonObject doc = new JsonObject();
        JsonObject acks = new JsonObject();
        JsonObject rec = new JsonObject();
        rec.addProperty("rule_id", CRASH_ID);
        rec.addProperty("ackedAt", "2026-11-01T09:30:00+00:00");
        acks.add("crash-1", rec);
        doc.add("acknowledged_crashes", acks);
        state.write(doc);
        assertTrue(ruleRow(get("/api/rulebook/rules").body(), CRASH_ID).get("last_matched_at").isJsonNull());
    }

    @Test
    void oldRulesRouteKeepsFieldNames() throws Exception {
        JsonObject want = JsonParser.parseString(readRecord()).getAsJsonObject();
        JsonObject out = RulesRoutes.listJson(server, true);
        assertEquals(keys(want.getAsJsonArray("top")), new TreeSet<>(out.keySet()));
        TreeSet<String> pack = new TreeSet<>();
        TreeSet<String> builtin = new TreeSet<>();
        for (JsonElement p : out.getAsJsonArray("packs")) {
            JsonObject po = p.getAsJsonObject();
            pack.addAll(po.keySet());
            for (JsonElement r : po.getAsJsonArray("rules")) {
                builtin.addAll(r.getAsJsonObject().keySet());
            }
        }
        assertEquals(keys(want.getAsJsonArray("pack")), pack);
        assertEquals(keys(want.getAsJsonArray("rule_builtin")), builtin);
    }

    @Test
    void oldRulesGetReadsABuiltinRuleAndNothingElse() throws Exception {
        JsonObject builtin = RulesRoutes.getJson(server, true, CRASH_ID);
        assertNotNull(builtin);
        assertFalse(builtin.has("source"));
        assertFalse(builtin.has("format"));
        assertNull(RulesRoutes.getJson(server, true, "no-such-rule"));
    }

    @Test
    void theSwitchRouteIsSelfAuditedAndAllThreeContextsDropTheOverviewCache() throws Exception {
        String rows = Files.readString(findSource("RulebookRoutes.java"));
        assertRouteFlags(rows, "/api/rulebook/rules/switch", "true, true, true, false");
        assertRouteFlags(rows, "/api/rulebook/update", "true, true, true, false");
        assertRouteFlags(rows, "/api/rulebook", "false, false, true, false");
        assertRouteFlags(rows, "/api/rulebook/rules", "false, false, true, false");
        assertRouteFlags(rows, "/api/rulebook/limits", "false, false, true, false");

        String server = Files.readString(findSource("DashboardHttpServer.java"));
        for (String p : List.of("/api/rulebook", "/api/rulebook/rules", "/api/rulebook/limits",
                "/api/rulebook/rules/switch", "/api/rulebook/update")) {
            assertFalse(server.contains("ctx(\"" + p + "\""), p);
        }
    }

    private static void assertRouteFlags(String src, String path, String flags) {
        int at = src.indexOf("new Route(\"" + path + "\",");
        int handler = src.indexOf("RulebookRoutes::", at);
        assertTrue(at >= 0 && handler > at, path);
        String row = src.substring(at, handler);
        assertTrue(row.contains(flags), path + " " + row);
    }

    private static TreeSet<String> keys(JsonArray a) {
        TreeSet<String> out = new TreeSet<>();
        a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    /** The old field names, recorded before the rules route changed. A tracked test resource, so a clean checkout has it. */
    private static String readRecord() throws java.io.IOException {
        try (java.io.InputStream in = RulebookRoutesTest.class.getResourceAsStream("/old-rules-route-keys.json")) {
            if (in == null) {
                throw new AssertionError("old-rules-route-keys.json is missing from src/test/resources");
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static Path findSource(String name) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path c = dir.resolve("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/" + name);
            if (Files.isRegularFile(c)) {
                return c;
            }
            Path d = dir.resolve("src/main/java/dev/mcstatus/watchtower/" + name);
            if (Files.isRegularFile(d)) {
                return d;
            }
            dir = dir.getParent();
        }
        throw new AssertionError(name + " not found");
    }

    @Test
    void rulesRouteSendsTitle() throws Exception {
        writeOfficial(officialRule("issue.lag.named", "mc.tps.overworld.mspt",
                "{\"title\":\"Named by the operator\",\"summary\":\"Fine\"}"));
        JsonObject body = get("/api/rulebook/rules").body();
        JsonObject row = ruleRow(body, "issue.lag.named");
        assertNotNull(row);
        assertEquals("Named by the operator", row.get("title").getAsString());
        JsonObject insight = ruleRow(body, "insight.lag.sticky");
        assertNotNull(insight);
        assertEquals("Sticky lag after players left", insight.get("title").getAsString());
        JsonObject bare = ruleRow(body, CRASH_ID);
        assertNotNull(bare);
        assertTrue(bare.has("title"), "every row carries title, empty when the rule has none");
    }

    @Test
    void switchingOnARuleThatIsAlreadyOnWritesNothing() throws Exception {
        Path stateFile = WatchtowerPaths.statePath(server);
        assertFalse(Files.exists(stateFile));
        RulebookRoutes.Result r = post(AccountRole.OWNER, "{\"id\":\"" + CRASH_ID + "\",\"on\":true}");
        assertEquals(200, r.status());
        assertFalse(Files.exists(stateFile), "nothing changed, so the state file is not written");
    }

    @Test
    void switchingOffKeepsAKeyAnotherWriterAddedToTheFile() throws Exception {
        Path stateFile = WatchtowerPaths.statePath(server);
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{\"other_process\": 1}");
        post(AccountRole.OWNER, "{\"id\":\"" + CRASH_ID + "\",\"on\":false}");
        JsonObject saved = state.read();
        assertTrue(saved.has("other_process"));
        assertTrue(saved.getAsJsonObject("rulebook_switches").has(CRASH_ID));
    }

    @Test
    void twoSwitchesAtOnceLeaveTheLiveBookWithBoth() throws Exception {
        java.util.List<String> ids = service.current().rules().stream()
                .filter(r -> r.id().startsWith("crash.") && r.group().isEmpty())
                .map(r -> r.id()).limit(2).toList();
        assertEquals(2, ids.size());
        java.util.concurrent.CountDownLatch inSwap = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
        RulebookRoutes.beforeSwapForTest = () -> {
            if (first.getAndSet(false)) {
                inSwap.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<RulebookRoutes.Result> a = pool.submit(
                    () -> post(AccountRole.OWNER, "{\"id\":\"" + ids.get(0) + "\",\"on\":false}"));
            assertTrue(inSwap.await(10, java.util.concurrent.TimeUnit.SECONDS));
            java.util.concurrent.Future<RulebookRoutes.Result> b = pool.submit(
                    () -> post(AccountRole.OWNER, "{\"id\":\"" + ids.get(1) + "\",\"on\":false}"));
            try {
                b.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException expected) {
                // With the lock, the second switch waits for the first to finish.
            }
            release.countDown();
            assertEquals(200, a.get(10, java.util.concurrent.TimeUnit.SECONDS).status());
            assertEquals(200, b.get(10, java.util.concurrent.TimeUnit.SECONDS).status());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        for (String id : ids) {
            assertTrue(service.current().rules().stream().noneMatch(x -> x.id().equals(id)),
                    "the live book still runs " + id);
        }
    }
}
