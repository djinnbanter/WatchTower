package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMutateHttpTest {

    @TempDir
    java.nio.file.Path tmp;

    @Test
    void changeJarRefusesAnIllegalJarNameWithoutThrowing() throws Exception {
        java.nio.file.Path mods = java.nio.file.Files.createDirectories(tmp.resolve("mods"));
        for (String bad : new String[] {"a*b.jar", "a:b.jar", "x?y.jar", "a|b.jar", "CON.jar"}) {
            var result = ModMutateHttp.changeJar(mods, bad, true, null, "127.0.0.1");
            assertFalse(result.ok(), bad);
            assertEquals("invalid_jar", result.errorCode(), bad);
        }
    }

    @Test
    void changeJarStillTakesARealLookingJarName() throws Exception {
        java.nio.file.Path mods = java.nio.file.Files.createDirectories(tmp.resolve("mods"));
        String real = "create-1.21.1-6.0.4+mc1.21.jar";
        java.nio.file.Files.writeString(mods.resolve(real), "x");
        var result = ModMutateHttp.changeJar(mods, real, true, null, "127.0.0.1");
        assertTrue(result.errorCode() == null || !"invalid_jar".equals(result.errorCode()), String.valueOf(result.errorCode()));
        var bracket = ModMutateHttp.changeJar(mods, "My Mod [fabric], v1.jar", true, null, "127.0.0.1");
        assertTrue(bracket.errorCode() == null || !"invalid_jar".equals(bracket.errorCode()));
    }

    @Test
    void parseBatchStepsRejectsNonObjectElements() {
        JsonArray steps = JsonParser.parseString("""
                [
                  {"mod_id":"a","modrinth_version_id":"v1"},
                  "not-an-object",
                  {"mod_id":"b","modrinth_version_id":"v2"}
                ]
                """).getAsJsonArray();
        List<ModMutateJob.Step> out = new ArrayList<>();
        assertEquals("invalid_step", ModMutateHttp.parseBatchSteps(steps, out));
        assertEquals(0, out.size());
        assertEquals("Each step must be a JSON object", ModMutateHttp.batchStepErrorMessage(steps));
    }

    @Test
    void parseBatchStepsRejectsMissingModIdOrVersion() {
        JsonArray missingModId = JsonParser.parseString("""
                [{"modrinth_version_id":"v1"}]
                """).getAsJsonArray();
        List<ModMutateJob.Step> outModId = new ArrayList<>();
        assertEquals("invalid_step", ModMutateHttp.parseBatchSteps(missingModId, outModId));
        assertEquals(0, outModId.size());
        assertEquals("Each step needs mod_id and modrinth_version_id",
                ModMutateHttp.batchStepErrorMessage(missingModId));

        JsonArray missingVersion = JsonParser.parseString("""
                [{"mod_id":"a"}]
                """).getAsJsonArray();
        List<ModMutateJob.Step> outVersion = new ArrayList<>();
        assertEquals("invalid_step", ModMutateHttp.parseBatchSteps(missingVersion, outVersion));
        assertEquals(0, outVersion.size());
        assertEquals("Each step needs mod_id and modrinth_version_id",
                ModMutateHttp.batchStepErrorMessage(missingVersion));
    }

    @Test
    void batchStepErrorMessageForNonObjectElement() {
        JsonArray steps = JsonParser.parseString("""
                [42]
                """).getAsJsonArray();
        assertEquals("Each step must be a JSON object", ModMutateHttp.batchStepErrorMessage(steps));
    }

    @Test
    void batchStepErrorMessageForMissingFields() {
        JsonArray steps = JsonParser.parseString("""
                [{"mod_id":"a"}]
                """).getAsJsonArray();
        assertEquals("Each step needs mod_id and modrinth_version_id",
                ModMutateHttp.batchStepErrorMessage(steps));
    }

    @Test
    void needsWorldRiskConfirmWhenHighAndUnconfirmed() {
        JsonObject body = new JsonObject();
        body.addProperty("confirm", true);
        JsonObject risk = new JsonObject();
        risk.addProperty("level", "high");
        assertTrue(ModMutateHttp.needsWorldRiskConfirm(body, risk));
    }

    @Test
    void needsWorldRiskConfirmFalseWhenConfirmed() {
        JsonObject body = new JsonObject();
        body.addProperty("confirm_world_risk", true);
        JsonObject risk = new JsonObject();
        risk.addProperty("level", "high");
        assertFalse(ModMutateHttp.needsWorldRiskConfirm(body, risk));
    }

    @Test
    void needsWorldRiskConfirmFalseWhenLevelNone() {
        JsonObject body = new JsonObject();
        JsonObject risk = new JsonObject();
        risk.addProperty("level", "none");
        assertFalse(ModMutateHttp.needsWorldRiskConfirm(body, risk));
    }

    @Test
    void installFingerprintMatchesSwapCompute() {
        String expected = ModMutateImpactFingerprint.compute(
                "create", "ver_1", "safe", "ok", "[]");
        assertTrue(ModMutateImpactFingerprint.matches(expected, expected));
        assertFalse(ModMutateImpactFingerprint.matches(
                expected,
                ModMutateImpactFingerprint.compute("create", "ver_2", "safe", "ok", "[]")));
    }

    @Test
    void impactFingerprintBlankIsRejected() {
        assertTrue(ModMutateHttp.isBlankImpactFingerprint(new JsonObject()));
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", "   ");
        assertTrue(ModMutateHttp.isBlankImpactFingerprint(body));
        body.addProperty("impact_fingerprint", "ifp_abc");
        assertFalse(ModMutateHttp.isBlankImpactFingerprint(body));
    }

    @Test
    void parseBatchStepsAcceptsValidObjects() {
        JsonArray steps = JsonParser.parseString("""
                [
                  {"mod_id":"a","modrinth_version_id":"v1","jar":"a.jar"},
                  {"mod_id":"b","version_id":"v2"}
                ]
                """).getAsJsonArray();
        List<ModMutateJob.Step> out = new ArrayList<>();
        assertNull(ModMutateHttp.parseBatchSteps(steps, out));
        assertEquals(2, out.size());
        assertEquals("a", out.get(0).mod_id);
        assertEquals("v1", out.get(0).version_id);
        assertEquals("a.jar", out.get(0).jar_basename);
        assertEquals("b", out.get(1).mod_id);
        assertEquals("v2", out.get(1).version_id);
    }

    private static ModMutateHttp.ImpactSnapshot snap(String verdict) {
        return new ModMutateHttp.ImpactSnapshot(verdict, "summary " + verdict, "[]");
    }

    private static String fp(String modId, String versionId, ModMutateHttp.ImpactSnapshot s) {
        return ModMutateImpactFingerprint.compute(
                modId, versionId, s.verdict(), s.summary(), s.blockersCanonical());
    }

    private static List<ModMutateJob.Step> steps(String... modAndVersion) {
        List<ModMutateJob.Step> out = new ArrayList<>();
        for (int i = 0; i < modAndVersion.length; i += 2) {
            ModMutateJob.Step st = new ModMutateJob.Step();
            st.mod_id = modAndVersion[i];
            st.version_id = modAndVersion[i + 1];
            out.add(st);
        }
        return out;
    }

    @Test
    void perStepFingerprintsAccepted() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        for (String[] pair : new String[][] {{"a", "1"}, {"b", "2"}}) {
            JsonObject e = new JsonObject();
            e.addProperty("mod_id", pair[0]);
            e.addProperty("version_id", pair[1]);
            e.addProperty("fingerprint", fp(pair[0], pair[1], safe));
            list.add(e);
        }
        body.add("impact_fingerprints", list);
        assertNull(ModMutateHttp.batchRefusal(body, steps("a", "1", "b", "2"), false, id -> safe));
    }

    @Test
    void perStepFingerprintWithOneStaleStepGives409() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("mod_id", "a");
        a.addProperty("version_id", "1");
        a.addProperty("fingerprint", fp("a", "1", safe));
        list.add(a);
        JsonObject b = new JsonObject();
        b.addProperty("mod_id", "b");
        b.addProperty("version_id", "2");
        b.addProperty("fingerprint", fp("b", "2", snap("caution")));
        list.add(b);
        body.add("impact_fingerprints", list);
        ModMutateHttp.FingerprintRefusal r =
                ModMutateHttp.batchRefusal(body, steps("a", "1", "b", "2"), false, id -> safe);
        assertEquals(409, r.status());
        assertEquals("impact_fingerprint_mismatch", r.code());
        assertEquals(RulebookText.say("text.mods.mutation.batch_impact_changed", RulebookText.values()), r.message());
    }

    @Test
    void perStepMissingEntryGives400() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("mod_id", "a");
        a.addProperty("version_id", "1");
        a.addProperty("fingerprint", fp("a", "1", safe));
        list.add(a);
        body.add("impact_fingerprints", list);
        ModMutateHttp.FingerprintRefusal r =
                ModMutateHttp.batchRefusal(body, steps("a", "1", "b", "2"), false, id -> safe);
        assertEquals(400, r.status());
        assertEquals("impact_fingerprint_required", r.code());
    }

    @Test
    void perStepKeepsTheNonSafeCheck() {
        ModMutateHttp.ImpactSnapshot caution = snap("caution");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("mod_id", "a");
        a.addProperty("version_id", "1");
        a.addProperty("fingerprint", fp("a", "1", caution));
        list.add(a);
        body.add("impact_fingerprints", list);
        ModMutateHttp.FingerprintRefusal refused =
                ModMutateHttp.batchRefusal(body, steps("a", "1"), false, id -> caution);
        assertEquals(400, refused.status());
        assertEquals("non_safe_confirm_required", refused.code());
        assertNull(ModMutateHttp.batchRefusal(body, steps("a", "1"), true, id -> caution));
    }

    @Test
    void oldBatchFingerprintStillAccepted() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        List<ModMutateJob.Step> st = steps("b", "2", "a", "1");
        String old = ModMutateImpactFingerprint.computeBatch(
                "a:1,b:2", "safe", "batch:a,b",
                ModMutateImpactFingerprint.blockersCanonical(JsonParser.parseString(
                        "[{\"mod_id\":\"b\",\"modrinth_version_id\":\"2\"},"
                                + "{\"mod_id\":\"a\",\"modrinth_version_id\":\"1\"}]")));
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", old);
        assertNull(ModMutateHttp.batchRefusal(body, st, false, id -> safe));
    }

    @Test
    void swapWithListedVersionUsesItsFingerprint() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonArray versions = JsonParser.parseString(
                "[{\"id\":\"v_row\"},{\"id\":\"v_other\"},{\"name\":\"no id\"}]").getAsJsonArray();
        JsonArray out = ModMutateHttp.withVersionFingerprints(versions, "create", safe);
        String other = out.get(1).getAsJsonObject().get("impact_fingerprint").getAsString();
        assertEquals(fp("create", "v_other", safe), other);
        assertNotEquals(out.get(0).getAsJsonObject().get("impact_fingerprint").getAsString(), other);
        assertFalse(out.get(2).getAsJsonObject().has("impact_fingerprint"));
        assertNull(ModMutateHttp.swapRefusal(other, "create", "v_other", safe));
    }

    @Test
    void staleFingerprintGives409() {
        String confirmed = fp("create", "v1", snap("safe"));
        ModMutateHttp.FingerprintRefusal r =
                ModMutateHttp.swapRefusal(confirmed, "create", "v1", snap("caution"));
        assertEquals(409, r.status());
        assertEquals("impact_fingerprint_mismatch", r.code());
        assertEquals(RulebookText.say("text.mods.mutation.impact_changed", RulebookText.values()), r.message());
        assertTrue(r.message().startsWith("Impact changed"));
    }

    @Test
    void blockersCanonicalSortsByModIdThenId() {
        JsonArray in = JsonParser.parseString("[{\"mod_id\":\"b\"},{\"mod_id\":\"a\"},{\"id\":\"c\"}]")
                .getAsJsonArray();
        assertEquals("[a, b, c]", ModMutateImpactFingerprint.blockersCanonical(in));
    }

    @Test
    void worseVerdictOrdersBreakCautionUnknownSafeEmpty() {
        String[] order = {"break", "caution", "unknown", "safe", ""};
        for (int i = 0; i < order.length; i++) {
            for (int j = i; j < order.length; j++) {
                assertEquals(order[i], ModMutateHttp.worseVerdict(order[i], order[j]));
                assertEquals(order[i], ModMutateHttp.worseVerdict(order[j], order[i]));
            }
        }
        assertEquals("break", ModMutateHttp.worseVerdict(" BREAK ", "safe"));
    }

    @Test
    void oldBatchBindsTheWorstVerdictAcrossMixedSteps() {
        List<ModMutateJob.Step> st = steps("a", "1", "b", "2", "c", "3");
        java.util.function.Function<String, ModMutateHttp.ImpactSnapshot> mixed =
                id -> snap("b".equals(id) ? "caution" : "safe");
        String worst = ModMutateHttp.oldBatchExpected(st, mixed);
        assertEquals(ModMutateImpactFingerprint.computeBatch(
                "a:1,b:2,c:3", "caution", "batch:a,b,c",
                ModMutateImpactFingerprint.blockersCanonical(JsonParser.parseString(
                        "[{\"mod_id\":\"a\"},{\"mod_id\":\"b\"},{\"mod_id\":\"c\"}]"))), worst);
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", worst);
        assertNull(ModMutateHttp.batchRefusal(body, st, true, mixed));
        // Same steps with a safe verdict throughout give a different value, so the verdict is bound in.
        assertNotEquals(worst, ModMutateHttp.oldBatchExpected(st, id -> snap("safe")));
    }

    @Test
    void oldBatchStaleWithAllowNonSafeGives409() {
        List<ModMutateJob.Step> st = steps("a", "1", "b", "2");
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", ModMutateHttp.oldBatchExpected(st, id -> snap("safe")));
        ModMutateHttp.FingerprintRefusal r = ModMutateHttp.batchRefusal(body, st, true, id -> snap("break"));
        assertEquals(409, r.status());
        assertEquals("impact_fingerprint_mismatch", r.code());
        assertEquals(RulebookText.say("text.mods.mutation.batch_impact_changed", RulebookText.values()), r.message());
    }

    @Test
    void swapWithTheWrongVersionGives409() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        ModMutateHttp.FingerprintRefusal r =
                ModMutateHttp.swapRefusal(fp("create", "v1", safe), "create", "v2", safe);
        assertEquals(409, r.status());
        assertEquals("impact_fingerprint_mismatch", r.code());
    }

    @Test
    void perStepEntryForTheWrongVersionGives400() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject e = new JsonObject();
        e.addProperty("mod_id", "a");
        e.addProperty("version_id", "other");
        e.addProperty("fingerprint", fp("a", "other", safe));
        list.add(e);
        body.add("impact_fingerprints", list);
        ModMutateHttp.FingerprintRefusal r = ModMutateHttp.batchRefusal(body, steps("a", "1"), false, id -> safe);
        assertEquals(400, r.status());
        assertEquals("impact_fingerprint_required", r.code());
    }

    @Test
    void handlerPreCheckCombinations() {
        JsonObject blank = new JsonObject();
        ModMutateHttp.FingerprintRefusal r = ModMutateHttp.batchPreRefusal(blank);
        assertEquals(400, r.status());
        assertEquals("impact_fingerprint_required", r.code());

        JsonObject emptyArray = new JsonObject();
        emptyArray.add("impact_fingerprints", new JsonArray());
        assertEquals(400, ModMutateHttp.batchPreRefusal(emptyArray).status());
        emptyArray.addProperty("impact_fingerprint", "ifp_1");
        assertNull(ModMutateHttp.batchPreRefusal(emptyArray));

        JsonObject both = new JsonObject();
        JsonArray list = new JsonArray();
        list.add(new JsonObject());
        both.add("impact_fingerprints", list);
        both.addProperty("impact_fingerprint", "ifp_1");
        assertNull(ModMutateHttp.batchPreRefusal(both));
    }

    @Test
    void whenBothFieldsAreGivenThePerStepListDecides() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", "ifp_wrong");
        JsonArray list = new JsonArray();
        JsonObject e = new JsonObject();
        e.addProperty("mod_id", "a");
        e.addProperty("version_id", "1");
        e.addProperty("fingerprint", fp("a", "1", safe));
        list.add(e);
        body.add("impact_fingerprints", list);
        assertNull(ModMutateHttp.batchRefusal(body, steps("a", "1"), false, id -> safe));
    }

    @Test
    void batchJobStoresOnlyServerComputedValues() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        JsonObject body = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject e = new JsonObject();
        e.addProperty("mod_id", "a");
        e.addProperty("version_id", "1");
        e.addProperty("fingerprint", fp("a", "1", safe).toUpperCase());
        e.addProperty("note", "<script>x</script>");
        list.add(e);
        body.add("impact_fingerprints", list);
        String stored = ModMutateHttp.batchJobFingerprint(body, steps("a", "1"), id -> safe);
        assertEquals(fp("a", "1", safe), stored);
        assertFalse(stored.contains("<"));
        JsonObject old = new JsonObject();
        old.addProperty("impact_fingerprint", "ifp_client_text");
        assertEquals(ModMutateHttp.oldBatchExpected(steps("a", "1"), id -> safe),
                ModMutateHttp.batchJobFingerprint(old, steps("a", "1"), id -> safe));
    }

    @Test
    void theRefusalWordsComeFromTheRulebookKeys() {
        var b = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        java.util.Map<String, String> text = new java.util.LinkedHashMap<>(b.text());
        text.put("text.mods.mutation.fingerprint_required", "NEEDFP");
        text.put("text.mods.mutation.non_safe_confirm_required", "NEEDCONFIRM");
        try {
            RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                    b.id(), b.version(), b.rules(), b.limits(), b.lists(), text, b.factsRead(),
                    b.minWatchtower(), b.maxWatchtower()));
            assertEquals("NEEDFP", ModMutateHttp.batchPreRefusal(new JsonObject()).message());
            JsonObject body = new JsonObject();
            body.addProperty("impact_fingerprint", "ifp_x");
            assertEquals("NEEDCONFIRM",
                    ModMutateHttp.batchRefusal(body, steps("a", "1"), false, id -> snap("caution")).message());
        } finally {
            RulebookText.install(null);
        }
    }

    @Test
    void theRefusalWordsKeepTheirOldSentences() {
        assertEquals("Confirm again after reviewing impact. The impact_fingerprint field is required",
                ModMutateHttp.batchPreRefusal(new JsonObject()).message());
        JsonObject body = new JsonObject();
        body.addProperty("impact_fingerprint", "ifp_x");
        assertEquals("This batch includes Caution or Break updates. Confirm allow_non_safe after reviewing impact",
                ModMutateHttp.batchRefusal(body, steps("a", "1"), false, id -> snap("break")).message());
    }

    @Test
    void swapAndInstallJobsStoreTheServerValue() {
        ModMutateHttp.ImpactSnapshot safe = snap("safe");
        // The client may send it in capitals or with spaces. The job keeps the server's own text.
        String clientText = "  " + fp("create", "v1", safe).toUpperCase() + " ";
        assertTrue(ModMutateImpactFingerprint.matches(clientText, fp("create", "v1", safe)));
        assertEquals(fp("create", "v1", safe), ModMutateHttp.jobFingerprint("create", "v1", safe));
        assertNotEquals(clientText, ModMutateHttp.jobFingerprint("create", "v1", safe));
    }

    @Test
    void completeUpdateTogetherGroupWithModrinthVersionIdDoesNotRequireAllowNonSafe() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("wt-together-");
        try {
            java.nio.file.Path wt = dir.resolve("watchtower");
            java.nio.file.Files.createDirectories(wt);
            JsonObject doc = new JsonObject();
            JsonObject scan = new JsonObject();
            JsonArray updates = new JsonArray();

            JsonObject dep = new JsonObject();
            dep.addProperty("mod_id", "deployer");
            dep.addProperty("impact_verdict", "caution");
            dep.addProperty("impact_reason", "update_together");
            dep.addProperty("impact_summary", "Deployer + Create: Extra Gauges: update together");
            JsonArray depCo = new JsonArray();
            JsonObject depPeer = new JsonObject();
            depPeer.addProperty("mod_id", "extra_gauges");
            depPeer.addProperty("reason", "updated_with_plan");
            depPeer.addProperty("suggested", "2.4.0");
            depPeer.addProperty("modrinth_version_id", "eg-240");
            depCo.add(depPeer);
            dep.add("co_updates", depCo);
            updates.add(dep);

            JsonObject eg = new JsonObject();
            eg.addProperty("mod_id", "extra_gauges");
            eg.addProperty("impact_verdict", "caution");
            eg.addProperty("impact_reason", "update_together");
            eg.addProperty("impact_summary", "Deployer + Create: Extra Gauges: update together");
            JsonArray egCo = new JsonArray();
            JsonObject egPeer = new JsonObject();
            egPeer.addProperty("mod_id", "deployer");
            egPeer.addProperty("reason", "needed_by_new_version");
            egPeer.addProperty("suggested", "1.3.0");
            egPeer.addProperty("modrinth_version_id", "dep-130");
            egCo.add(egPeer);
            eg.add("co_updates", egCo);
            updates.add(eg);

            scan.add("updates", updates);
            doc.add("modrinth_scan", scan);
            java.nio.file.Files.writeString(wt.resolve("ops-cache.json"), doc.toString());

            ModMutateJob.Step s1 = new ModMutateJob.Step();
            s1.mod_id = "deployer";
            s1.version_id = "dep-130";
            ModMutateJob.Step s2 = new ModMutateJob.Step();
            s2.mod_id = "extra_gauges";
            s2.version_id = "eg-240";

            ModMutateHttp.ImpactSnapshot depSnap = ModMutateHttp.loadImpactSnapshot(dir, "deployer");
            ModMutateHttp.ImpactSnapshot egSnap = ModMutateHttp.loadImpactSnapshot(dir, "extra_gauges");
            assertEquals("eg-240", depSnap.coUpdates().get(0).targetVersionId());
            assertEquals("dep-130", egSnap.coUpdates().get(0).targetVersionId());

            JsonObject bothBody = new JsonObject();
            JsonArray fps = new JsonArray();
            JsonObject f1 = new JsonObject();
            f1.addProperty("mod_id", "deployer");
            f1.addProperty("version_id", "dep-130");
            f1.addProperty("fingerprint", fp("deployer", "dep-130", depSnap));
            fps.add(f1);
            JsonObject f2 = new JsonObject();
            f2.addProperty("mod_id", "extra_gauges");
            f2.addProperty("version_id", "eg-240");
            f2.addProperty("fingerprint", fp("extra_gauges", "eg-240", egSnap));
            fps.add(f2);
            bothBody.add("impact_fingerprints", fps);

            assertNull(ModMutateHttp.batchRefusal(
                    bothBody, List.of(s1, s2), false, id -> ModMutateHttp.loadImpactSnapshot(dir, id)));

            JsonObject singleBody = new JsonObject();
            JsonArray singleFps = new JsonArray();
            singleFps.add(f1);
            singleBody.add("impact_fingerprints", singleFps);
            ModMutateHttp.FingerprintRefusal refused = ModMutateHttp.batchRefusal(
                    singleBody, List.of(s1), false, id -> ModMutateHttp.loadImpactSnapshot(dir, id));
            assertNotNull(refused);
            assertEquals(400, refused.status());
            assertEquals("non_safe_confirm_required", refused.code());
        } finally {
            try (var stream = java.nio.file.Files.walk(dir)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
