package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModSideScorer;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModSideScorerTest {

    @AfterEach
    void tearDown() {
        ModrinthLookupService.resetForTests();
    }

    @Test
    void flagsKnownClientModAsLikelyRemovable() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "modmenu");
        mod.addProperty("version", "1.0");
        mods.add(mod);
        optional.add("mods", mods);

        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        JsonObject entry = optional.getAsJsonArray("client_only_mods").get(0).getAsJsonObject();
        assertEquals("likely_removable", entry.get("bucket").getAsString());
        assertEquals("medium", entry.get("confidence").getAsString());
        assertTrue(entry.has("signals"));
        assertEquals("likely_removable", mods.get(0).getAsJsonObject().get("side_score").getAsString());
        assertTrue(mods.get(0).getAsJsonObject().has("side_signals"));
        assertEquals(0, mods.get(0).getAsJsonObject().get("dependents_count").getAsInt());
    }

    @Test
    void createNeverSuggestedRemovableEvenWithClientSignals() {
        JsonObject optional = baseOptional(
                mod("create", "1.0", "Create", "Client rendering for contraptions"),
                mod("flywheel", "1.0", "Flywheel", "Client rendering engine"));
        JsonArray warnings = new JsonArray();
        warnings.add(warn("create", 10));
        warnings.add(warn("flywheel", 10));
        optional.add("client_class_warnings_by_mod", warnings);

        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertFalse(containsClientOnly(optional, "create"));
        assertFalse(containsClientOnly(optional, "flywheel"));
        // Maintainer, 15 Dec findings: keep on the server is a flag, not a side; with no Modrinth data the side is unknown.
        assertTrue(keepOnServer(optional, "create"));
        assertTrue(keepOnServer(optional, "flywheel"));
        assertNull(sideScore(optional, "create"));
        assertNull(sideScore(optional, "flywheel"));
    }

    @Test
    void ponderProtectedWhenCreatePresentOtherwiseUncertain() {
        JsonObject withCreate = baseOptional(mod("create", "1.0"), mod("ponder", "1.0"));
        ModSideScorer.apply(withCreate, ReportConfig.builder().build(), "", limits());
        assertFalse(containsClientOnly(withCreate, "ponder"));
        // Maintainer, 15 Dec findings: the Create add-on is kept on the server; its side is not "server only".
        assertTrue(keepOnServer(withCreate, "ponder"));
        assertNull(sideScore(withCreate, "ponder"));

        JsonObject withoutCreate = baseOptional(mod("ponder", "1.0"));
        ModSideScorer.apply(withoutCreate, ReportConfig.builder().build(), "", limits());
        assertTrue(containsClientOnly(withoutCreate, "ponder"));
        assertEquals("uncertain", bucketOf(withoutCreate, "ponder"));
        assertNotEquals("likely_removable", bucketOf(withoutCreate, "ponder"));
    }

    @Test
    void xaeroHybridIsUncertainWithHybridReason() {
        JsonObject optional = baseOptional(mod("xaerominimap", "1.0"));
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertEquals("uncertain", bucketOf(optional, "xaerominimap"));
        String reason = optional.getAsJsonArray("client_only_mods").get(0).getAsJsonObject()
                .get("reason").getAsString();
        assertTrue(reason.contains("optional server component"));
    }

    @Test
    void protectionInheritsDependentsAndDependencies() {
        JsonObject create = mod("create", "1.0");
        JsonArray createDeps = new JsonArray();
        JsonObject dep = new JsonObject();
        dep.addProperty("modId", "somecorelib");
        dep.addProperty("mandatory", true);
        createDeps.add(dep);
        create.add("dependencies", createDeps);

        JsonObject railways = mod("railways", "1.0");
        JsonArray railDeps = new JsonArray();
        JsonObject cdep = new JsonObject();
        cdep.addProperty("modId", "create");
        cdep.addProperty("mandatory", true);
        railDeps.add(cdep);
        railways.add("dependencies", railDeps);

        JsonObject optional = baseOptional(create, mod("somecorelib", "1.0"), railways);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        // Maintainer, 15 Dec findings: protection is the keep flag, not the server_required side.
        assertTrue(keepOnServer(optional, "railways"));
        assertTrue(keepOnServer(optional, "somecorelib"));
        assertFalse(containsClientOnly(optional, "railways"));
        assertFalse(containsClientOnly(optional, "somecorelib"));
    }

    @Test
    void ignoredClientModsExcludedFromListAndSummary() {
        JsonObject optional = baseOptional(mod("modmenu", "1.0"), mod("entityculling", "1.0"));
        JsonObject ignores = new JsonObject();
        ignores.addProperty("modmenu", true);
        optional.add("ignored_client_mods", ignores);

        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertFalse(containsClientOnly(optional, "modmenu"));
        assertTrue(containsClientOnly(optional, "entityculling"));
        assertEquals("likely_removable", sideScore(optional, "modmenu"));
        assertEquals(1, optional.getAsJsonObject("client_only_mods_summary").get("detected").getAsInt());
    }

    @Test
    void trashslotAndAppleskinAreNotClientOnly() {
        JsonObject optional = baseOptional(mod("trashslot", "1.0"), mod("appleskin", "1.0"), mod("veil", "1.0"),
                mod("entityculling", "1.0"), mod("immediatelyfast", "1.0"), mod("dynamic_fps", "1.0"));
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertFalse(containsClientOnly(optional, "trashslot"));
        assertFalse(containsClientOnly(optional, "appleskin"));
        assertEquals("uncertain", bucketOf(optional, "veil"));
        for (String id : new String[]{"entityculling", "immediatelyfast", "dynamic_fps"}) {
            assertTrue(containsClientOnly(optional, id), id);
            assertEquals("likely_removable", bucketOf(optional, id), id);
        }
    }

    @Test
    void serverLibrariesAreNotClientLibraries() {
        JsonObject optional = baseOptional(mod("patchouli", "1.0"));
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertFalse(containsClientOnly(optional, "patchouli"), "Patchouli is a server library, not a Client only row");
    }

    @Test
    void lowSignalModLandsInTestRemove() {
        JsonObject optional = baseOptional(mod("unknownclientmod", "?"));
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertFalse(optional.has("client_only_mods"),
                "Mods with no client signals should not appear in client_only_mods");
    }

    @Test
    void mergeModrinthServerRequiredForcesProtection() {
        ModSideScorer.Score layer1 = new ModSideScorer.Score(
                ModSideScorer.Bucket.LIKELY_REMOVABLE,
                ModSideScorer.Confidence.MEDIUM,
                java.util.List.of("heuristic"),
                "guess",
                "advice");
        ModrinthLookupService.SideInfo info = new ModrinthLookupService.SideInfo(
                "p", "slug", "unsupported", "required", "Title", false);
        ModSideScorer.Score merged = ModSideScorer.mergeModrinth(layer1, info);
        assertEquals(ModSideScorer.Bucket.SERVER_REQUIRED, merged.bucket());
        assertTrue(merged.signals().contains("modrinth:server_required"));
    }

    @Test
    void mergeModrinthClientOnlyRaisesConfidence() {
        ModSideScorer.Score layer1 = new ModSideScorer.Score(
                ModSideScorer.Bucket.UNCERTAIN,
                ModSideScorer.Confidence.LOW,
                java.util.List.of("heuristic"),
                "guess",
                "advice");
        ModrinthLookupService.SideInfo info = new ModrinthLookupService.SideInfo(
                "p", "slug", "required", "unsupported", "Title", false);
        ModSideScorer.Score merged = ModSideScorer.mergeModrinth(layer1, info);
        assertEquals(ModSideScorer.Bucket.LIKELY_REMOVABLE, merged.bucket());
        assertEquals(ModSideScorer.Confidence.HIGH, merged.confidence());
        assertTrue(merged.signals().contains("modrinth:client_only"));
    }

    @Test
    void mergeModrinthOptionalBothKeepsLayer1() {
        ModSideScorer.Score layer1 = new ModSideScorer.Score(
                ModSideScorer.Bucket.UNCERTAIN,
                ModSideScorer.Confidence.MEDIUM,
                java.util.List.of("heuristic"),
                "hybrid",
                "advice");
        ModrinthLookupService.SideInfo info = new ModrinthLookupService.SideInfo(
                "p", "slug", "optional", "optional", "Title", false);
        ModSideScorer.Score merged = ModSideScorer.mergeModrinth(layer1, info);
        assertEquals(ModSideScorer.Bucket.UNCERTAIN, merged.bucket());
        assertTrue(merged.signals().contains("modrinth:optional_both"));
    }

    @Test
    void modrinthLookupEnrichesAllModsWithJars(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        java.nio.file.Path modsDir = dir.resolve("mods");
        java.nio.file.Files.createDirectories(modsDir);
        java.nio.file.Path jar = modsDir.resolve("randomlib-1.0.jar");
        java.nio.file.Files.write(jar, "randomlib-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        String fetchedAt = java.time.Instant.now().toString();

        java.nio.file.Path cache = dir.resolve("watchtower").resolve("modrinth-cache.json");
        java.nio.file.Files.createDirectories(cache.getParent());
        java.nio.file.Files.writeString(cache, """
                {"schema":3,"entries":{"%s":{"project_id":"rl","slug":"randomlib",
                "client_side":"required","server_side":"unsupported","title":"Random Lib",
                "version_id":"v1","version_number":"1.0","icon_url":"https://cdn.example/icon.png",
                "miss":false,"fetched_at":"%s"}}}
                """.formatted(hash, fetchedAt));

        JsonObject mod = mod("randomlib", "1.0", "Random Lib", null);
        mod.addProperty("jar_file", "randomlib-1.0.jar");
        JsonObject optional = baseOptional(mod);
        ModSideScorer.apply(optional, ReportConfig.builder().modrinthLookup(true).build(), dir.toString(), limits());

        JsonObject out = optional.getAsJsonArray("mods").get(0).getAsJsonObject();
        assertEquals("randomlib", out.get("modrinth_slug").getAsString());
        assertEquals("https://cdn.example/icon.png", out.get("modrinth_icon_url").getAsString());
        assertEquals("likely_removable", out.get("side_score").getAsString());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    private static JsonObject baseOptional(JsonObject... mods) {
        JsonObject optional = new JsonObject();
        JsonArray arr = new JsonArray();
        for (JsonObject m : mods) {
            arr.add(m);
        }
        optional.add("mods", arr);
        return optional;
    }

    private static JsonObject mod(String id, String version) {
        return mod(id, version, null, null);
    }

    private static JsonObject mod(String id, String version, String display, String description) {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", id);
        mod.addProperty("version", version);
        if (display != null) {
            mod.addProperty("display_name", display);
        }
        if (description != null) {
            mod.addProperty("description", description);
        }
        return mod;
    }

    private static JsonObject warn(String id, int count) {
        JsonObject w = new JsonObject();
        w.addProperty("mod_id", id);
        w.addProperty("count", count);
        return w;
    }

    private static boolean containsClientOnly(JsonObject optional, String id) {
        if (!optional.has("client_only_mods")) {
            return false;
        }
        for (var el : optional.getAsJsonArray("client_only_mods")) {
            if (id.equals(el.getAsJsonObject().get("mod_id").getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static String bucketOf(JsonObject optional, String id) {
        for (var el : optional.getAsJsonArray("client_only_mods")) {
            JsonObject e = el.getAsJsonObject();
            if (id.equals(e.get("mod_id").getAsString())) {
                return e.get("bucket").getAsString();
            }
        }
        return null;
    }

    private static boolean keepOnServer(JsonObject optional, String id) {
        for (var el : optional.getAsJsonArray("mods")) {
            JsonObject m = el.getAsJsonObject();
            if (id.equals(m.get("id").getAsString())) {
                return m.has("keep_on_server") && m.get("keep_on_server").getAsBoolean();
            }
        }
        return false;
    }

    /** Writes one jar per id under mods/ and a Modrinth cache entry with the given client and server sides. */
    private static JsonObject withModrinth(java.nio.file.Path dir, String[][] rows) throws Exception {
        java.nio.file.Path modsDir = java.nio.file.Files.createDirectories(dir.resolve("mods"));
        StringBuilder entries = new StringBuilder();
        JsonArray arr = new JsonArray();
        for (String[] row : rows) {
            String id = row[0];
            java.nio.file.Path jar = modsDir.resolve(id + "-1.0.jar");
            java.nio.file.Files.write(jar, (id + "-bytes").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            JsonObject mod = mod(id, "1.0");
            mod.addProperty("jar_file", id + "-1.0.jar");
            arr.add(mod);
            if (row.length < 3) {
                continue;
            }
            if (entries.length() > 0) {
                entries.append(',');
            }
            entries.append("\"").append(ModrinthLookupService.sha512Hex(jar)).append("\":{\"project_id\":\"p-")
                    .append(id).append("\",\"slug\":\"").append(id).append("\",\"client_side\":\"").append(row[1])
                    .append("\",\"server_side\":\"").append(row[2]).append("\",\"title\":\"").append(id)
                    .append("\",\"miss\":false,\"fetched_at\":\"").append(java.time.Instant.now()).append("\"}");
        }
        java.nio.file.Path cache = dir.resolve("watchtower").resolve("modrinth-cache.json");
        java.nio.file.Files.createDirectories(cache.getParent());
        java.nio.file.Files.writeString(cache, "{\"schema\":3,\"entries\":{" + entries + "}}");
        JsonObject optional = new JsonObject();
        optional.add("mods", arr);
        ModSideScorer.apply(optional, ReportConfig.builder().modrinthLookup(true).build(), dir.toString(), limits());
        return optional;
    }

    // Beta.5 task 1.3: "keep on the server" is a protection flag; the side comes from Modrinth.
    @Test
    void createWithModrinthBothRequiredIsBothAndKept(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        JsonObject optional = withModrinth(dir, new String[][] {{"create", "required", "required"}});
        assertEquals("both", sideScore(optional, "create"));
        assertTrue(keepOnServer(optional, "create"));
        assertFalse(containsClientOnly(optional, "create"));
    }

    @Test
    void modrinthServerOnlyModIsServerRequired(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        JsonObject optional = withModrinth(dir, new String[][] {{"servercore", "unsupported", "required"}});
        assertEquals("server_required", sideScore(optional, "servercore"));
        assertFalse(keepOnServer(optional, "servercore"));
    }

    @Test
    void keptModWithServerOnlyModrinthSidesIsServerRequired(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        JsonObject optional = withModrinth(dir, new String[][] {{"create", "unsupported", "required"}});
        assertEquals("server_required", sideScore(optional, "create"));
        assertTrue(keepOnServer(optional, "create"));
    }

    @Test
    void keptModWithNoModrinthDataIsUnknownAndKept(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        JsonObject optional = withModrinth(dir, new String[][] {{"create"}});
        assertNull(sideScore(optional, "create"));
        assertTrue(keepOnServer(optional, "create"));
        assertFalse(containsClientOnly(optional, "create"));
    }

    private static String sideScore(JsonObject optional, String id) {
        for (var el : optional.getAsJsonArray("mods")) {
            JsonObject m = el.getAsJsonObject();
            if (id.equals(m.get("id").getAsString())) {
                return m.has("side_score") ? m.get("side_score").getAsString() : null;
            }
        }
        return null;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    /** Control: no block or item resources in the jar, so client signals still say likely_removable. */
    @Test
    void clientSignalsAloneStillLikelyRemovable(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        JsonObject optional = decorOptional();
        writeJar(dir, "decorblocks", false);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), dir.toString(), limits());
        assertEquals("likely_removable", bucketOf(optional, "decorblocks"));
    }

    /** Q4: a jar that ships block or item resources adds content to the world, so never likely_removable. */
    @Test
    void contentModCappedAtUncertain(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        JsonObject optional = decorOptional();
        writeJar(dir, "decorblocks", true);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), dir.toString(), limits());
        assertEquals("uncertain", bucketOf(optional, "decorblocks"));
        assertEquals("uncertain", sideScore(optional, "decorblocks"));
    }

    /** T18: the capped mod says why, so the Desk and the DR viewer can show it. */
    @Test
    void contentModRecordsTheSignal(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        JsonObject optional = decorOptional();
        writeJar(dir, "decorblocks", true);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), dir.toString(), limits());
        JsonObject out = optional.getAsJsonArray("mods").get(0).getAsJsonObject();
        assertTrue(out.get("registers_content").getAsBoolean());
        assertTrue(out.getAsJsonArray("side_signals").toString().contains("registers_content"));
        JsonObject entry = optional.getAsJsonArray("client_only_mods").get(0).getAsJsonObject();
        assertTrue(entry.get("registers_content").getAsBoolean());
    }

    /** T18: no server folder (DR, goldens) means no jar to open, so nothing is capped and nothing throws. */
    @Test
    void noServerFolderMeansNoCap() {
        JsonObject optional = decorOptional();
        ModSideScorer.apply(optional, ReportConfig.builder().build(), null, limits());
        assertEquals("likely_removable", bucketOf(optional, "decorblocks"));
        assertFalse(optional.getAsJsonArray("mods").get(0).getAsJsonObject().has("registers_content"));
    }

    private static JsonObject decorOptional() {
        JsonObject optional = baseOptional(mod("decorblocks", "1.0", "Decor Blocks", "Client rendering for decor"));
        JsonArray warnings = new JsonArray();
        warnings.add(warn("decorblocks", 10));
        optional.add("client_class_warnings_by_mod", warnings);
        return optional;
    }

    private static void writeJar(java.nio.file.Path dir, String id, boolean content) throws Exception {
        java.nio.file.Path jar = dir.resolve("mods").resolve(id + ".jar");
        java.nio.file.Files.createDirectories(jar.getParent());
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(jar))) {
            java.util.List<String> names = new java.util.ArrayList<>();
            names.add("META-INF/neoforge.mods.toml");
            if (content) {
                names.add("assets/" + id + "/blockstates/chair.json");
                names.add("assets/" + id + "/models/block/chair.json");
                names.add("assets/" + id + "/models/item/chair.json");
            }
            for (String n : names) {
                zip.putNextEntry(new java.util.zip.ZipEntry(n));
                zip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    // Code review, beta.5: re-scoring stored facts drops a beta.4 side of a kept mod, and the flag of a mod off the list.
    @Test
    void rescoringDropsAStaleSideAndAStaleKeepFlag() {
        JsonObject create = mod("create", "1.0", "Create", "Mechanical contraptions");
        create.addProperty("side_score", "server_required");
        JsonObject other = mod("decorblocks", "1.0", "Decor Blocks", "Decorative blocks");
        other.addProperty("keep_on_server", true);
        JsonObject optional = baseOptional(create, other);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        assertTrue(keepOnServer(optional, "create"));
        assertNull(sideScore(optional, "create"));
        assertFalse(keepOnServer(optional, "decorblocks"));
        for (var el : optional.getAsJsonArray("mods")) {
            assertFalse("decorblocks".equals(el.getAsJsonObject().get("id").getAsString())
                    && el.getAsJsonObject().has("keep_on_server"));
        }
    }
}
