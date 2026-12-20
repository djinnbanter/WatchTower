package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.JoinRejectionSignatures;
import dev.mcstatus.watchtower.core.collect.SilentFailSignatures;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 T11: external kill, script, world risk and join are built-in rules, and the old Java raisers are gone. */
class LiveRulesBatch4Test {

    @TempDir
    Path temp;

    private static final String OOM = "{\"external_kill\":{\"subtype\":\"oom\",\"killed_at\":\"2026-11-09T10:00:00Z\","
            + "\"display_label\":\"Killed by the kernel (OOM)\",\"fix_hints\":[\"Raise the memory limit.\","
            + "\"Lower -Xmx.\"]}}";
    private static final String PANEL = "{\"external_kill\":{\"subtype\":\"panel_watchdog\","
            + "\"killed_at\":\"2026-11-09T10:00:00Z\"}}";
    private static final String OTHER = "{\"external_kill\":{\"subtype\":\"sig-term\","
            + "\"killed_at\":\"2026-11-09T10:00:00Z\"}}";
    private static final String KUBE = "{\"silent_fails\":{\"entries\":[{\"kind\":\"kubejs\",\"severity\":\"warning\","
            + "\"title\":\"KubeJS script error\",\"path\":\"kubejs/server_scripts/a.js\",\"line\":12}]}}";
    private static final String RISK = "{\"mods_light\":{\"mods\":[{\"id\":\"create\",\"disabled\":true,"
            + "\"jar_file\":\"create.jar.disabled\",\"world_risk\":{\"level\":\"high\","
            + "\"reasons\":[\"world_dimension_folders:create\",\"live_dimension:create:x\"]}}]}}";

    /** One join-clinic entry: the key is {@code kind|player|mods}, as the analyzer writes it. */
    private static String entry(String kind, String player, String mods, String missing, String wrong, String extra) {
        return "{\"key\":\"" + kind + "|" + player + "|" + mods + "\",\"kind\":\"" + kind + "\",\"player\":\"" + player
                + "\",\"missing\":" + modList(missing) + ",\"wrong_version\":" + modList(wrong)
                + ",\"extra\":" + modList(extra) + "}";
    }

    private static String modList(String ids) {
        if (ids == null || ids.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (String id : ids.split(",")) {
            sb.append(sb.length() > 1 ? "," : "").append("{\"mod_id\":\"").append(id).append("\"}");
        }
        return sb.append("]").toString();
    }

    private static JsonObject join(String... entries) {
        return cache("{\"join_clinic\":{\"entries\":[" + String.join(",", entries) + "]}}");
    }

    private static String joinId(String idKind, String kind, String... mods) {
        return "issue.join." + idKind + "." + IssueKeyMoves.joinKey(kind, List.of(mods)).split("\\|")[1];
    }

    // ------------------------------------------------------------------ external kill

    @Test
    void oomRowUsesTheCacheLabelAndHints() {
        IssuesLiveRecord row = one(raise(cache(OOM)), "issue.external.oom");
        assertEquals("Killed by the kernel (OOM)", row.message());
        assertEquals("warning", row.severity());
        assertEquals(List.of("Raise the memory limit.", "Lower -Xmx."), row.fixSteps());
        assertEquals("EXTERNAL_KILL:oom", row.legacyKey());
    }

    @Test
    void panelRowWithoutLabelOrHintsGetsTheDefaults() {
        IssuesLiveRecord row = one(raise(cache(PANEL)), "issue.external.panel-watchdog");
        assertEquals("Force-killed from outside the server", row.message());
        assertEquals(List.of("Open Crashes for the full external-kill fix plan."), row.fixSteps());
        assertEquals("EXTERNAL_KILL:panel_watchdog", row.legacyKey());
    }

    @Test
    void otherKillKeysOnTheSubtype() {
        IssuesLiveRecord row = one(raise(cache(OTHER)), "issue.external.other.sig-term");
        assertEquals("External kill (sig-term)", row.message());
        assertEquals("EXTERNAL_KILL:sig-term", row.legacyKey());
        assertEquals("issue.external.other|2026-11-09T10:00:00Z", row.evidenceFingerprint());
    }

    @Test
    void killFingerprintCarriesTheKillTime() {
        assertEquals("issue.external.oom|2026-11-09T10:00:00Z",
                one(raise(cache(OOM)), "issue.external.oom").evidenceFingerprint());
        assertEquals("issue.external.oom|-", one(raise(cache("{\"external_kill\":{\"subtype\":\"oom\"}}")),
                "issue.external.oom").evidenceFingerprint());
    }

    @Test
    void killRowIsOffWhenTheCheckIsOff() {
        List<IssuesLiveRecord> rows = raise(cache(OOM), List.of(),
                new DetectorSettings(true, false, true, true, true, true));
        assertFalse(has(rows, "issue.external.oom"));
    }

    private static IssuesLiveRecord reviewedKill(String killedAt) {
        return IssuesLiveRecord.builder().id("issue.external.oom").key("issue.external.oom").status("reviewed")
                .window("live").source("ops").severity("warning").message("m")
                .evidenceFingerprint("issue.external.oom|" + killedAt).ruleId("issue.external.oom")
                .ruleSource("builtin").legacyKey("EXTERNAL_KILL:oom").build();
    }

    private static List<IssuesLiveRecord> pass(JsonObject seed, IssuesLiveRecord carried, Path state) throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> {
            seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue()));
            IssuesLiveStore.writeAll(save.document(), List.of(carried), "2026-10-01T00:00:00Z");
        });
        OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0,
                IssueSuppressionStore.load(state, "", ""), RulebookService.builtin());
        return IssuesLiveStore.readAll(store.readDocument());
    }

    @Test
    void aCarriedReviewedKillStaysReviewedOnItsFirstLivePass() throws Exception {
        List<IssuesLiveRecord> rows = pass(cache(OOM), reviewedKill("2026-11-09T10:00:00Z"), temp.resolve("a.json"));
        assertEquals("reviewed", one(rows, "issue.external.oom").status());
    }

    @Test
    void secondKillReopensReviewed() throws Exception {
        List<IssuesLiveRecord> rows = pass(cache(OOM), reviewedKill("2026-11-08T09:00:00Z"), temp.resolve("b.json"));
        assertEquals("open", one(rows, "issue.external.oom").status());
    }

    // ------------------------------------------------------------------ scripts

    @Test
    void scriptRowWordsStepsAndKey() {
        IssuesLiveRecord row = one(raise(cache(KUBE)), "issue.script.kubejs.kubejs-server-scripts-a-js-12");
        assertEquals("KubeJS script error — `kubejs/server_scripts/a.js:12`", row.message());
        assertEquals("warning", row.severity());
        assertEquals(SilentFailSignatures.fixStepsFor("kubejs"), row.fixSteps());
        assertEquals("issue.script.kubejs", row.evidenceFingerprint());
        assertEquals("SILENT_FAIL:kubejs|kubejs/server_scripts/a.js:12", row.legacyKey());
    }

    @Test
    void everyScriptKindHasItsOwnRuleAndSteps() {
        for (String kind : new String[] {"kubejs", "crafttweaker", "datapack_json", "datapack_vanilla", "reload_failed"}) {
            IssuesLiveRecord row = raise(cache("{\"silent_fails\":{\"entries\":[{\"kind\":\"" + kind + "\","
                    + "\"path\":\"p.x\"}]}}")).getFirst();
            assertEquals("issue.script." + kind.replace('_', '-'), row.ruleId(), kind);
            assertEquals(SilentFailSignatures.fixStepsFor(kind), row.fixSteps(), kind);
        }
    }

    /** B1: the same log lines are in the one data-files row, so this kind raises no row of its own. */
    @Test
    void datapackRegistryRaisesNoRow() {
        assertTrue(raise(cache("{\"silent_fails\":{\"entries\":[{\"kind\":\"datapack_registry\","
                + "\"path\":\"railways\"}]}}")).isEmpty());
    }

    @Test
    void scriptRowWithoutTitleOrPathUsesTheDefault() {
        IssuesLiveRecord row = one(raise(cache("{\"silent_fails\":{\"entries\":[{\"kind\":\"reload_failed\","
                + "\"key\":\"reload_failed\"}]}}")), "issue.script.reload-failed");
        assertEquals("Silent script/datapack failure", row.message());
        assertEquals("warning", row.severity());
        assertEquals("SILENT_FAIL:reload_failed", row.legacyKey());
    }

    @Test
    void scriptSeverityIsTheEntrys() {
        IssuesLiveRecord row = raise(cache("{\"silent_fails\":{\"entries\":[{\"kind\":\"reload_failed\","
                + "\"key\":\"reload_failed\",\"severity\":\"info\",\"title\":\"/reload command failed\"}]}}")).getFirst();
        assertEquals("info", row.severity());
    }

    /** A17: 40 entries with repeats. The old raiser stopped at 30 entries; the rules stop at 30 distinct rows. */
    @Test
    void scriptRowsAreDedupedBeforeTheCap() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append(i > 0 ? "," : "").append("{\"kind\":\"kubejs\",\"path\":\"s").append(i % 35).append(".js\"}");
        }
        List<IssuesLiveRecord> rows = raise(cache("{\"silent_fails\":{\"entries\":[" + sb + "]}}"));
        assertEquals(30, rows.size());
        assertEquals(30, rows.stream().map(IssuesLiveRecord::id).distinct().count());
    }

    // ------------------------------------------------------------------ world risk

    @Test
    void riskRowWordsStepsAndKey() {
        IssuesLiveRecord row = one(raise(cache(RISK)), "issue.world.risk-disabled.create");
        assertEquals("Disabled mod create still looks tied to the world (create.jar.disabled)", row.message());
        assertEquals("warning", row.severity());
        assertEquals(List.of(
                "Put the mod's jar back and start the server. If you must remove the mod, stop the server and copy the whole world folder first. Then follow the mod's own removal guide. Do not delete region or data files by hand. Do not start the server without the mod until you have that copy.",
                "Evidence: world_dimension_folders:create", "Evidence: live_dimension:create:x"), row.fixSteps());
        assertEquals("issue.world.risk-disabled", row.evidenceFingerprint());
        assertEquals("WORLD_RISK_DISABLED:create", row.legacyKey());
    }

    @Test
    void riskRowWithoutAJarOrReasons() {
        IssuesLiveRecord row = one(raise(cache("{\"mods_light\":{\"mods\":[{\"mod_id\":\"x\",\"disabled\":true,"
                + "\"world_risk\":{\"level\":\"HIGH\"}}]}}")), "issue.world.risk-disabled.x");
        assertEquals("Disabled mod x still looks tied to the world", row.message());
        assertEquals(1, row.fixSteps().size());
    }

    @Test
    void riskRowNeedsDisabledAndHigh() {
        assertTrue(raise(cache("{\"mods_light\":{\"mods\":[{\"id\":\"a\",\"disabled\":false,"
                + "\"world_risk\":{\"level\":\"high\"}},{\"id\":\"b\",\"disabled\":true,"
                + "\"world_risk\":{\"level\":\"low\"}}]}}")).isEmpty());
    }

    /** A17: 30 mods with repeats, the cap is 20 distinct rows. */
    @Test
    void riskRowsAreDedupedBeforeTheCap() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            sb.append(i > 0 ? "," : "").append("{\"id\":\"m").append(i % 25).append("\",\"disabled\":true,"
                    + "\"world_risk\":{\"level\":\"high\"}}");
        }
        List<IssuesLiveRecord> rows = raise(cache("{\"mods_light\":{\"mods\":[" + sb + "]}}"));
        assertEquals(20, rows.size());
        assertEquals(20, rows.stream().map(IssuesLiveRecord::id).distinct().count());
    }

    // ------------------------------------------------------------------ join

    @Test
    void missingModIsWarning() {
        IssuesLiveRecord row = one(raise(join(entry("missing_mod", "Steve", "create", "create", "", ""))),
                joinId("missing-mod", "missing_mod", "create"));
        assertEquals("warning", row.severity());
        assertEquals("Steve can't join — create (missing mods)", row.message());
        assertEquals(List.of("Steve"), row.players());
    }

    @Test
    void wrongVersionIsWarning() {
        IssuesLiveRecord row = one(raise(join(entry("wrong_version", "Alex", "jei", "", "jei", ""))),
                joinId("wrong-version", "wrong_version", "jei"));
        assertEquals("warning", row.severity());
        assertEquals("Alex can't join — jei (wrong mod versions)", row.message());
    }

    @Test
    void extraOnlyStaysInfoSameId() {
        IssuesLiveRecord row = one(raise(join(entry("missing_mod", "Alex", "xaeros", "", "", "xaeros"))),
                joinId("missing-mod", "missing_mod", "xaeros"));
        assertEquals("info", row.severity());
        assertEquals("Alex can't join — xaeros (missing mods)", row.message());
    }

    @Test
    void joinRowKeepsItsOldKeyAndFingerprint() {
        IssuesLiveRecord row = one(raise(join(entry("registry", "Steve", "a,b", "a", "", ""))),
                joinId("registry", "registry", "a", "b"));
        assertEquals(IssueKeyMoves.joinKey("registry", List.of("a", "b")), row.legacyKey());
        assertEquals("issue.join.registry", row.evidenceFingerprint());
    }

    @Test
    void joinMessageNamesPlayersMods() {
        String a = entry("mismatched_channel", "Steve", "a,b", "a,b", "", "");
        String b = entry("mismatched_channel", "Alex", "a,b", "a,b", "", "");
        String c = entry("mismatched_channel", "Kim", "a,b", "a,b", "", "");
        assertEquals("Join rejected — a, b (mismatched channels)", messageOf(
                "{\"key\":\"mismatched_channel||a,b\",\"kind\":\"mismatched_channel\",\"missing\":"
                        + modList("a,b") + "}"));
        assertEquals("Steve and 1 other can't join — a, b (mismatched channels)", messageOf(a, b));
        assertEquals("Steve and 2 others can't join — a, b (mismatched channels)", messageOf(a, b, c));
        assertEquals(List.of("Steve", "Alex", "Kim"), raise(join(a, b, c)).getFirst().players());
    }

    private static String messageOf(String... entries) {
        return raise(join(entries)).getFirst().message();
    }

    @Test
    void joinPlayersStopAtTwentyButTheCountIsTrue() {
        List<String> es = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            es.add(entry("missing_mod", "p" + i, "a", "a", "", ""));
        }
        IssuesLiveRecord row = raise(join(es.toArray(new String[0]))).getFirst();
        assertEquals(20, row.players().size());
        assertEquals("p0 and 24 others can't join — a (missing mods)", row.message());
    }

    @Test
    void joinKindsHaveTheirOwnRules() {
        String[][] kinds = {{"mismatched_channel", "mismatched-channel"}, {"missing_mod", "missing-mod"},
            {"wrong_version", "wrong-version"}, {"registry", "registry"}, {"unknown_pack", "unknown-pack"},
            {"neoforge", "neoforge"}, {"fabric", "fabric"}, {"forge", "forge"}, {"unknown", "unknown"},
            {"weird_kind", "unknown"}};
        for (String[] k : kinds) {
            IssuesLiveRecord row = raise(join(entry(k[0], "Steve", "a", "a", "", ""))).getFirst();
            assertEquals("issue.join." + k[1], row.ruleId(), k[0]);
            List<String> steps = new ArrayList<>(JoinRejectionSignatures.fixStepsFor(k[0]));
            steps.add("Open Session → Join clinic and Copy fix for a player-safe list.");
            assertEquals(steps, row.fixSteps(), k[0]);
            assertEquals("JOIN_SYNC:" + k[0] + "|" + IssueKeyMoves.joinKey(k[0], List.of("a")).split("\\|")[1],
                    row.legacyKey(), k[0]);
        }
    }

    @Test
    void joinWithNoKindIsTheUnknownRule() {
        IssuesLiveRecord row = raise(cache("{\"join_clinic\":{\"entries\":[{\"key\":\"|Steve|a\",\"player\":\"Steve\","
                + "\"missing\":" + modList("a") + "}]}}")).getFirst();
        assertEquals("issue.join.unknown", row.ruleId());
        assertEquals("Steve can't join — a (pack sync mismatch)", row.message());
    }

    @Test
    void joinNamesAreFourAtMost() {
        IssuesLiveRecord row = raise(join(entry("missing_mod", "Steve", "a,b,c,d,e", "a,b,c,d,e", "", "")))
                .getFirst();
        assertEquals("Steve can't join — a, b, c, d (missing mods)", row.message());
    }

    @Test
    void joinRowsAreOffWhenTheCheckIsOff() {
        assertTrue(raise(join(entry("missing_mod", "Steve", "a", "a", "", "")), List.of(),
                new DetectorSettings(true, true, true, true, false, true)).isEmpty());
    }

    /** A17: 40 entries, 35 distinct mod sets. 30 rows, no repeats. */
    @Test
    void joinRowsAreDedupedBeforeTheCap() {
        List<String> es = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            es.add(entry("missing_mod", "p" + i, "m" + (i % 35), "m" + (i % 35), "", ""));
        }
        List<IssuesLiveRecord> rows = raise(join(es.toArray(new String[0])));
        assertEquals(30, rows.size());
        assertEquals(30, rows.stream().map(IssuesLiveRecord::id).distinct().count());
    }

    // ------------------------------------------------------------------ the ledger (A18, A26)

    private static final String[][] CASES = {
        {"issue.external.oom", OOM, "issue.external.oom|2026-11-09T10:00:00Z", "EXTERNAL_KILL:oom", "warning"},
        {"issue.external.other.sig-term", OTHER, "issue.external.other|2026-11-09T10:00:00Z",
            "EXTERNAL_KILL:sig-term", "warning"},
        {"issue.script.kubejs.kubejs-server-scripts-a-js-12", KUBE, "issue.script.kubejs",
            "SILENT_FAIL:kubejs|kubejs/server_scripts/a.js:12", "warning"},
        {"issue.world.risk-disabled.create", RISK, "issue.world.risk-disabled", "WORLD_RISK_DISABLED:create",
            "warning"},
    };

    @Test
    void aCarriedReviewedRowStaysReviewedOnItsFirstLivePass() throws Exception {
        for (String[] c : CASES) {
            IssuesLiveRecord carried = IssuesLiveRecord.builder().id(c[0]).key(c[0]).status("reviewed").window("live")
                    .source("ops").severity(c[4]).message("m").evidenceFingerprint(c[2])
                    .ruleId(c[2].split("[|]")[0])
                    .ruleSource("builtin").legacyKey(c[3]).build();
            List<IssuesLiveRecord> rows = pass(cache(c[1]), carried, temp.resolve(c[0] + ".json"));
            assertEquals("reviewed", one(rows, c[0]).status(), c[0]);
        }
    }

    @Test
    void aCarriedReviewedJoinRowStaysReviewed() throws Exception {
        String id = joinId("missing-mod", "missing_mod", "create");
        IssuesLiveRecord carried = IssuesLiveRecord.builder().id(id).key(id).status("reviewed").window("live")
                .source("ops").severity("warning").message("m").evidenceFingerprint("issue.join.missing-mod")
                .ruleId("issue.join.missing-mod").ruleSource("builtin")
                .legacyKey(IssueKeyMoves.joinKey("missing_mod", List.of("create"))).build();
        List<IssuesLiveRecord> rows = pass(join(entry("missing_mod", "Steve", "create", "create", "", "")), carried,
                temp.resolve("j.json"));
        assertEquals("reviewed", one(rows, id).status());
    }

    @Test
    void aConfRegexOnTheOldIdMutesANewlyRaisedRow() throws Exception {
        List<String[]> cases = new ArrayList<>(List.of(CASES));
        cases.add(new String[] {joinId("missing-mod", "missing_mod", "create"),
            join(entry("missing_mod", "Steve", "create", "create", "", "")).toString(), "",
            IssueKeyMoves.joinKey("missing_mod", List.of("create")), "warning"});
        for (String[] c : cases) {
            InMemoryOpsStore store = new InMemoryOpsStore();
            JsonObject seed = cache(c[1]);
            store.save(save -> seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue())));
            IssueSuppressionStore mutes = IssueSuppressionStore.load(temp.resolve("s.json"), "",
                    "^" + Pattern.quote(c[3]) + "$");
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, mutes, RulebookService.builtin());
            IssuesLiveRecord row = one(IssuesLiveStore.readAll(store.readDocument()), c[0]);
            assertEquals("suppressed", row.status(), c[0]);
            assertEquals("conf", row.suppressedBy(), c[0]);
            assertEquals(c[3], row.legacyKey(), c[0]);
        }
    }
}
