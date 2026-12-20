package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModrinthLookupServiceTest {

    @AfterEach
    void tearDown() {
        ModrinthLookupService.resetForTests();
        RulebookText.install(RulebookService.builtin().current());
    }

    @Test
    void disabledConfigReturnsEmptyAndCreatesNoHttpClient(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("mod.jar");
        Files.writeString(jar, "dummy");
        ReportConfig config = ReportConfig.builder().modrinthLookup(false).build();
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("mod", jar)),
                dir.resolve("cache.json"),
                config);
        assertTrue(out.isEmpty());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    @Test
    void disasterRecoveryReturnsEmpty(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("mod.jar");
        Files.writeString(jar, "dummy");
        ReportConfig config = ReportConfig.builder()
                .modrinthLookup(true)
                .reportMode("dr")
                .build();
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("mod", jar)),
                dir.resolve("cache.json"),
                config);
        assertTrue(out.isEmpty());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    @Test
    void cacheRoundTripPreservesVersionFields(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("mod.jar");
        Files.write(jar, "payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"abc\",\"id\":\"ver1\",\"version_number\":\"1.2.3\"}}";
            }

            @Override
            public String getJson(String url) {
                return "[{\"id\":\"abc\",\"slug\":\"testmod\",\"client_side\":\"required\","
                        + "\"server_side\":\"unsupported\",\"title\":\"Test Mod\"}]";
            }
        });

        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> first = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("testmod", jar)),
                cache,
                config);
        assertEquals(1, first.size());
        ModrinthLookupService.SideInfo info = first.get(hash);
        assertEquals("required", info.clientSide());
        assertEquals("ver1", info.versionId());
        assertEquals("1.2.3", info.versionNumber());
        assertEquals("https://modrinth.com/mod/testmod", info.projectUrl());
        assertEquals("https://modrinth.com/mod/testmod/version/ver1", info.versionUrl());
        assertTrue(Files.isRegularFile(cache));

        ModrinthLookupService.resetForTests();
        Map<String, ModrinthLookupService.SideInfo> second = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("testmod", jar)),
                cache,
                config);
        assertEquals("required", second.get(hash).clientSide());
        assertEquals("ver1", second.get(hash).versionId());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    // Beta.4 task 7.5: the long project text rides in the same response, is cut at a line end and cached.
    @Test
    void longBodyIsCutAtALineEndCachedAndWrittenToTheRow(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("bodymod.jar");
        Files.write(jar, "body-payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");
        StringBuilder body = new StringBuilder();
        for (int i = 0; body.length() < 30_000; i++) {
            body.append("Line ").append(i).append(" of the long text about this mod END\n");
        }
        String bodyJson = new com.google.gson.JsonPrimitive(body.toString()).toString();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String sent) {
                return "{\"" + hash + "\":{\"project_id\":\"abc\",\"id\":\"ver1\",\"version_number\":\"1.0\"}}";
            }

            @Override
            public String getJson(String url) {
                return "[{\"id\":\"abc\",\"slug\":\"bodymod\",\"client_side\":\"required\","
                        + "\"server_side\":\"required\",\"title\":\"Body Mod\",\"body\":" + bodyJson + "}]";
            }
        });
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        ModrinthLookupService.SideInfo info = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("bodymod", jar)), cache, config).get(hash);
        assertTrue(info.body().length() <= ModrinthLookupService.BODY_MAX_CHARS, "length " + info.body().length());
        assertTrue(info.body().endsWith("END"), "cut at a line end: " + info.body().substring(info.body().length() - 20));

        ModrinthLookupService.resetForTests();
        ModrinthLookupService.SideInfo again = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("bodymod", jar)), cache, config).get(hash);
        assertEquals(info.body(), again.body());

        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "bodymod");
        mods.add(mod);
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("bodymod", again);
        mod.addProperty("modrinth_body", "text from a report saved before beta.6");
        ModrinthLookupService.applyIdentityToMods(mods, byId);
        // beta.6: the row keeps no page text, an old one included; GET /api/mods/modrinth-text serves it.
        assertFalse(mods.get(0).getAsJsonObject().has("modrinth_body"));
    }

    /** A server folder with one mod jar and a cache hit for it carrying this body. */
    private static Path serverWithCachedBody(Path dir, String body) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        Path jar = mods.resolve("textmod-1.0.jar");
        Files.write(jar, "text-payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        JsonObject entry = new JsonObject();
        entry.addProperty("project_id", "abc");
        entry.addProperty("slug", "textmod");
        entry.addProperty("client_side", "required");
        entry.addProperty("server_side", "required");
        entry.addProperty("title", "Text Mod");
        entry.addProperty("fetched_at", Instant.now().toString());
        if (body != null) {
            entry.addProperty("body", body);
        }
        JsonObject entries = new JsonObject();
        entries.add(hash, entry);
        JsonObject root = new JsonObject();
        root.addProperty("schema", 3);
        root.add("entries", entries);
        Path cache = dev.mcstatus.watchtower.core.WatchtowerFiles.modrinthCache(dir);
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, root.toString(), StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void cachedTextReadsTheBodyAndLinkFromTheCacheWithoutAskingModrinth(@TempDir Path dir) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; body.length() < 30_000; i++) {
            body.append("Line ").append(i).append(" of the page END\n");
        }
        serverWithCachedBody(dir, body.toString());
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String sent) {
                throw new AssertionError("no Modrinth call: " + url);
            }

            @Override
            public String getJson(String url) {
                throw new AssertionError("no Modrinth call: " + url);
            }
        });
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        ModrinthLookupService.CachedText text = ModrinthLookupService.cachedText("textmod", config, dir.toString());
        assertEquals("https://modrinth.com/mod/textmod", text.url());
        assertTrue(text.body().length() <= ModrinthLookupService.BODY_MAX_CHARS, "length " + text.body().length());
        assertTrue(text.body().endsWith("END"), "cut at a line end");
    }

    /**
     * AMP beta.6: the route answered body null and url null for Create. The tests above use a jar with no mod
     * metadata, which only the file-name fallback finds. This one is a real mod jar named like Create's.
     */
    @Test
    void cachedTextFindsARealModJarByItsModId(@TempDir Path dir) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        Path jar = mods.resolve("create-1.21.1-6.0.6.jar");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(("modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"create\"\n"
                    + "version=\"6.0.6\"\ndisplayName=\"Create\"\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("project_id", "LNytGWDc");
        entry.addProperty("slug", "create");
        entry.addProperty("client_side", "required");
        entry.addProperty("server_side", "required");
        entry.addProperty("title", "Create");
        entry.addProperty("fetched_at", Instant.now().toString());
        entry.addProperty("body", "## Create\nBelts and gears.");
        JsonObject entries = new JsonObject();
        entries.add(ModrinthLookupService.sha512Hex(jar), entry);
        JsonObject root = new JsonObject();
        root.addProperty("schema", 3);
        root.add("entries", entries);
        Path cache = dev.mcstatus.watchtower.core.WatchtowerFiles.modrinthCache(dir);
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, root.toString(), StandardCharsets.UTF_8);

        System.out.println("rows: " + dev.mcstatus.watchtower.core.collect.mods.InstalledModIds.rowsForServer(dir.toString()));
        ReportConfig on = ReportConfig.builder().modrinthLookup(true).build();
        ModrinthLookupService.CachedText text = ModrinthLookupService.cachedText("create", on, dir.toString());
        assertEquals("https://modrinth.com/mod/create", text.url());
        assertEquals("## Create\nBelts and gears.", text.body());
    }

    @Test
    void cachedTextIsEmptyWhenLookupIsOffOrNothingIsCached(@TempDir Path dir) throws Exception {
        serverWithCachedBody(dir, "Some text");
        ReportConfig off = ReportConfig.builder().modrinthLookup(false).build();
        ModrinthLookupService.CachedText none = ModrinthLookupService.cachedText("textmod", off, dir.toString());
        assertNull(none.body());
        assertNull(none.url());
        ReportConfig on = ReportConfig.builder().modrinthLookup(true).build();
        ModrinthLookupService.CachedText other = ModrinthLookupService.cachedText("othermod", on, dir.toString());
        assertNull(other.body());
        assertNull(other.url());
    }

    @Test
    void cachedTextWithNoBodyStillGivesTheLink(@TempDir Path dir) throws Exception {
        serverWithCachedBody(dir, null);
        ReportConfig on = ReportConfig.builder().modrinthLookup(true).build();
        ModrinthLookupService.CachedText text = ModrinthLookupService.cachedText("textmod", on, dir.toString());
        assertNull(text.body());
        assertEquals("https://modrinth.com/mod/textmod", text.url());
    }

    @Test
    void dropPageTextClearsOldRows() {
        JsonObject holder = JsonParser.parseString(
                "{\"mods\":[{\"id\":\"a\",\"modrinth_body\":\"x\",\"modrinth_description\":\"d\"},{\"id\":\"b\"}]}")
                .getAsJsonObject();
        ModrinthLookupService.dropPageText(holder);
        JsonObject a = holder.getAsJsonArray("mods").get(0).getAsJsonObject();
        assertFalse(a.has("modrinth_body"));
        assertEquals("d", a.get("modrinth_description").getAsString());
    }

    @Test
    void withoutABodyTheFieldIsAbsent() {
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "testmod");
        mods.add(mod);
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("testmod", new ModrinthLookupService.SideInfo("abc", "testmod", "required", "required", "Test Mod", false));
        ModrinthLookupService.applyIdentityToMods(mods, byId);
        assertFalse(mods.get(0).getAsJsonObject().has("modrinth_body"));
    }

    @Test
    void lookupOffMakesNoBody(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("offmod.jar");
        Files.write(jar, "off".getBytes(StandardCharsets.UTF_8));
        ReportConfig config = ReportConfig.builder().modrinthLookup(false).build();
        assertTrue(ModrinthLookupService.lookup(List.of(new ModrinthLookupService.Candidate("offmod", jar)),
                dir.resolve("c.json"), config).isEmpty());
    }

    @Test
    void applyIdentityWritesModrinthUrl() {
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "testmod");
        mods.add(mod);
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("testmod", new ModrinthLookupService.SideInfo(
                "abc", "testmod", "required", "unsupported", "Test Mod", false,
                "ver1", "1.2.3", false, null, null, null,
                "https://wiki.example", "https://src.example", "https://issues.example",
                "https://discord.gg/example", "https://cdn.modrinth.com/icon.png",
                "A short description"));
        ModrinthLookupService.applyIdentityToMods(mods, byId);
        JsonObject out = mods.get(0).getAsJsonObject();
        assertEquals("testmod", out.get("modrinth_slug").getAsString());
        assertEquals("https://modrinth.com/mod/testmod", out.get("modrinth_url").getAsString());
        assertEquals("https://modrinth.com/mod/testmod/version/ver1",
                out.get("modrinth_version_url").getAsString());
        assertEquals("https://wiki.example", out.get("modrinth_wiki_url").getAsString());
        assertEquals("https://src.example", out.get("modrinth_source_url").getAsString());
        assertEquals("https://issues.example", out.get("modrinth_issues_url").getAsString());
        assertEquals("https://discord.gg/example", out.get("modrinth_discord_url").getAsString());
        assertEquals("https://cdn.modrinth.com/icon.png", out.get("modrinth_icon_url").getAsString());
        assertEquals("A short description", out.get("modrinth_description").getAsString());
    }

    @Test
    void lookupParsesCategoriesAndApplyIdentityWritesThem(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("catmod.jar");
        Files.write(jar, "cat-payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"cat1\",\"id\":\"verC\",\"version_number\":\"2.0.0\"}}";
            }

            @Override
            public String getJson(String url) {
                return "[{\"id\":\"cat1\",\"slug\":\"catmod\",\"client_side\":\"required\","
                        + "\"server_side\":\"required\",\"title\":\"Cat Mod\","
                        + "\"categories\":[\"technology\",\"utility\"]}]";
            }
        });

        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> first = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("catmod", jar)),
                cache,
                config);
        ModrinthLookupService.SideInfo info = first.get(hash);
        assertNotNull(info);
        assertEquals(List.of("technology", "utility"), info.categories());

        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "catmod");
        mods.add(mod);
        ModrinthLookupService.applyIdentityToMods(mods, Map.of("catmod", info));
        JsonArray written = mods.get(0).getAsJsonObject().getAsJsonArray("modrinth_categories");
        assertNotNull(written);
        assertEquals(2, written.size());
        assertEquals("technology", written.get(0).getAsString());
        assertEquals("utility", written.get(1).getAsString());

        ModrinthLookupService.resetForTests();
        Map<String, ModrinthLookupService.SideInfo> second = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("catmod", jar)),
                cache,
                config);
        assertEquals(List.of("technology", "utility"), second.get(hash).categories());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    @Test
    void lookupParsesProjectLinkFieldsAndCaches(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("linked.jar");
        Files.write(jar, "linked-payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"proj1\",\"id\":\"ver9\",\"version_number\":\"9.9.9\"}}";
            }

            @Override
            public String getJson(String url) {
                return "[{\"id\":\"proj1\",\"slug\":\"linkedmod\",\"client_side\":\"optional\","
                        + "\"server_side\":\"required\",\"title\":\"Linked Mod\","
                        + "\"wiki_url\":\"https://wiki.linked\",\"source_url\":\"https://github.com/linked\","
                        + "\"issues_url\":\"https://github.com/linked/issues\","
                        + "\"discord_url\":\"https://discord.gg/linked\","
                        + "\"icon_url\":\"https://cdn.modrinth.com/data/proj1/icon.png\","
                        + "\"description\":\"Linked mod description text\"}]";
            }
        });

        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> first = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("linkedmod", jar)),
                cache,
                config);
        ModrinthLookupService.SideInfo info = first.get(hash);
        assertEquals("https://wiki.linked", info.wikiUrl());
        assertEquals("https://github.com/linked", info.sourceUrl());
        assertEquals("https://github.com/linked/issues", info.issuesUrl());
        assertEquals("https://discord.gg/linked", info.discordUrl());
        assertEquals("https://cdn.modrinth.com/data/proj1/icon.png", info.iconUrl());
        assertEquals("Linked mod description text", info.description());

        ModrinthLookupService.resetForTests();
        Map<String, ModrinthLookupService.SideInfo> second = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("linkedmod", jar)),
                cache,
                config);
        assertEquals("https://wiki.linked", second.get(hash).wikiUrl());
        assertEquals(0, ModrinthLookupService.httpClientCreationsForTests());
    }

    @Test
    void maxJarsPerReportIs512() {
        assertEquals(512, ModrinthLookupService.maxJarsPerReport());
    }

    @Test
    void enrichCompatibleMarksOutdatedWhenHashDiffers(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("create.jar");
        Files.write(jar, "old-create".getBytes(StandardCharsets.UTF_8));
        String installedHash = ModrinthLookupService.sha512Hex(jar);

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                return "[{\"id\":\"newver\",\"version_number\":\"6.0.1\","
                        + "\"dependencies\":[{\"project_id\":\"flywheelproj\",\"dependency_type\":\"required\"}],"
                        + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"deadbeef\"}}]}]";
            }
        });

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", new ModrinthLookupService.SideInfo(
                "proj", "create", "optional", "required", "Create", false,
                "oldver", "6.0.0", false, null, null, null));
        Map<String, String> hashes = Map.of("create", installedHash);
        ModrinthLookupService.enrichCompatibleUpdates(
                byId, hashes, Set.of("create"), "neoforge", "1.21.1", 10);
        ModrinthLookupService.SideInfo updated = byId.get("create");
        assertTrue(updated.outdated());
        assertEquals("newver", updated.compatibleVersionId());
        assertEquals("6.0.1", updated.compatibleVersionNumber());
        assertTrue(updated.compatibleUrl().contains("/version/newver"));
        assertEquals(1, updated.compatibleDependencies().size());
        assertEquals("required", updated.compatibleDependencies().get(0).dependencyType());
        assertEquals("flywheelproj", updated.compatibleDependencies().get(0).projectId());
    }

    @Test
    void minecraftVersionFromServerDirReadsSnapshotThenPlatform(@TempDir Path dir) throws Exception {
        Path wt = dir.resolve("watchtower");
        Files.createDirectories(wt);
        Files.writeString(wt.resolve("snapshot.json"), """
                {"source":"watchtower","minecraft_version":"1.21.1","overworld":{"tps":20,"mspt":1}}
                """);
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromServerDir(dir.toString()));

        Files.delete(wt.resolve("snapshot.json"));
        Files.writeString(wt.resolve("platform.json"), """
                {"loader":"neoforge","minecraft_version":"1.21.1"}
                """);
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromServerDir(dir.toString()));
    }

    @Test
    void minecraftVersionFromFactsUsesSparkWhenModsOmitMinecraft() {
        JsonObject facts = JsonParser.parseString("""
                {
                  "meta": { "loader": "neoforge" },
                  "optional": {
                    "mods": [{ "id": "create", "version": "6.0.0" }],
                    "spark_profile": {
                      "platform": { "minecraft": "1.21.1", "loader": "NeoForge" }
                    }
                  }
                }
                """).getAsJsonObject();
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromFacts(facts));
    }

    @Test
    void minecraftVersionFromFactsMapsNeoForgeVersion() {
        JsonObject facts = JsonParser.parseString("""
                {
                  "optional": {
                    "mods": [{ "id": "neoforge", "version": "21.1.233" }]
                  }
                }
                """).getAsJsonObject();
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromFacts(facts));
    }

    @Test
    void minecraftVersionFromFactsPrefersPatchOverParentMcTag() {
        JsonObject facts = JsonParser.parseString("""
                {
                  "optional": {
                    "mods": [
                      { "id": "appleskin", "version": "3.0.9+mc1.21", "jar_file": "appleskin-neoforge-mc1.21-3.0.9.jar" },
                      { "id": "farmersdelight", "version": "1.3.2", "jar_file": "FarmersDelight-1.21.1-1.3.2.jar",
                        "modrinth_version_number": "1.21.1-1.3.2" },
                      { "id": "create", "version": "6.0.0", "jar_file": "create-1.21.1-6.0.0.jar" },
                      { "id": "yungs", "version": "1.21.1-NeoForge-5.1.1", "jar_file": "Yungs-1.21.1-NeoForge-5.1.1.jar" }
                    ]
                  }
                }
                """).getAsJsonObject();
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromFacts(facts));
    }

    @Test
    void enrichCrashSuspectsDoesNotCallEnrichWithEmptyByIdWhenPriorImpactExists() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("id", "create");
        create.addProperty("version", "6.0.0");
        create.addProperty("modrinth_outdated", true);
        create.addProperty("modrinth_compatible_version", "6.0.1");
        mods.add(create);
        optional.add("mods", mods);

        JsonArray prior = new JsonArray();
        JsonObject priorRow = new JsonObject();
        priorRow.addProperty("mod_id", "create");
        priorRow.addProperty("latest_compatible", "6.0.1");
        priorRow.addProperty("impact_verdict", "break");
        JsonArray blockers = new JsonArray();
        JsonObject b = new JsonObject();
        b.addProperty("kind", "need_install");
        b.addProperty("mod_id", "flywheel");
        blockers.add(b);
        priorRow.add("blockers", blockers);
        prior.add(priorRow);
        optional.add("modrinth_updates", prior);

        ModrinthLookupService.enrichCrashSuspects(optional, null, null);

        JsonObject out = optional.getAsJsonArray("modrinth_updates").get(0).getAsJsonObject();
        assertEquals("break", out.get("impact_verdict").getAsString());
        assertEquals("need_install",
                out.getAsJsonArray("blockers").get(0).getAsJsonObject().get("kind").getAsString());
    }

    @Test
    void minecraftVersionPrefersSnapshotOverJarSuffixHeuristic(@TempDir Path serverDir) throws Exception {
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.writeString(watchtower.resolve("snapshot.json"),
                "{\"minecraft_version\":\"1.21.1\"}", StandardCharsets.UTF_8);

        JsonObject facts = new JsonObject();
        facts.add("meta", new JsonObject());
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        for (int i = 0; i < 5; i++) {
            JsonObject m = new JsonObject();
            m.addProperty("id", "mod" + i);
            m.addProperty("version", "1.0.0+mc1.21");
            mods.add(m);
        }
        optional.add("mods", mods);
        facts.add("optional", optional);

        String fromFactsOnly = ModrinthLookupService.minecraftVersionFromFacts(facts);
        String resolved = ModrinthLookupService.resolveMinecraftVersion(facts, serverDir.toString());
        assertEquals("1.21.1", resolved,
                "snapshot/platform MC must beat coarse jar-suffix heuristic; factsAlone=" + fromFactsOnly);
    }

    @Test
    void pickBestMinecraftVotePrefersSpecificityThenCount() {
        Map<String, Integer> votes = new HashMap<>();
        votes.put("1.21", 50);
        votes.put("1.21.1", 10);
        assertEquals("1.21.1", ModrinthLookupService.pickBestMinecraftVote(votes));
    }

    @Test
    void compareMcTaggedVersionsRejectsParentLineDowngrade() {
        assertTrue(ModrinthLookupService.compareMcTaggedVersions("1.21.1-1.3.2", "1.21-1.2.4") > 0);
        assertTrue(ModrinthLookupService.compareMcTaggedVersions("1.21-1.2.4", "1.21.1-1.3.2") < 0);
        assertTrue(ModrinthLookupService.compareMcTaggedVersions("1.21.1-1.3.2", "1.21.1-1.3.1") > 0);
    }

    @Test
    void enrichCompatibleIgnoresOlderParentMcRelease(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("farmersdelight.jar");
        Files.write(jar, "fd-installed".getBytes(StandardCharsets.UTF_8));
        String installedHash = ModrinthLookupService.sha512Hex(jar);

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                // Wrong-line "newest" for game_versions=["1.21"] — older than installed 1.21.1-1.3.2
                return "[{\"id\":\"ovSzG9pc\",\"version_number\":\"1.21-1.2.4\","
                        + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"oldparent\"}}]}]";
            }
        });

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("farmersdelight", new ModrinthLookupService.SideInfo(
                "R2OftAxM", "farmers-delight", "optional", "required", "Farmer's Delight", false,
                "GbNuOZ4S", "1.21.1-1.3.2", false, null, null, null));
        ModrinthLookupService.enrichCompatibleUpdates(
                byId, Map.of("farmersdelight", installedHash), Set.of("farmersdelight"),
                "neoforge", "1.21", 10);
        ModrinthLookupService.SideInfo updated = byId.get("farmersdelight");
        assertFalse(updated.outdated());
        assertNull(updated.compatibleVersionId());
    }

    @Test
    void neoForgeVersionToMinecraftMapsMajorMinor() {
        assertEquals("1.21.1", ModrinthLookupService.neoForgeVersionToMinecraft("21.1.233"));
        assertEquals("1.20.1", ModrinthLookupService.neoForgeVersionToMinecraft("20.1.0"));
        assertNull(ModrinthLookupService.neoForgeVersionToMinecraft(""));
    }

    @Test
    void preferMatchingGameVersionKeepsExactThenParent() {
        JsonArray versions = JsonParser.parseString("""
                [
                  {"id":"other","game_versions":["1.20.1"]},
                  {"id":"parent","game_versions":["1.21"]},
                  {"id":"exact","game_versions":["1.21.1"]}
                ]
                """).getAsJsonArray();
        JsonArray preferred = ModrinthLookupService.preferMatchingGameVersion(versions, "1.21.1");
        assertEquals(1, preferred.size());
        assertEquals("exact", preferred.get(0).getAsJsonObject().get("id").getAsString());

        JsonArray parentOnly = JsonParser.parseString("""
                [
                  {"id":"other","game_versions":["1.20.1"]},
                  {"id":"parent","game_versions":["1.21"]}
                ]
                """).getAsJsonArray();
        JsonArray parentHit = ModrinthLookupService.preferMatchingGameVersion(parentOnly, "1.21.1");
        assertEquals(1, parentHit.size());
        assertEquals("parent", parentHit.get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void parseVersionDependenciesReadsTypes() {
        com.google.gson.JsonObject version = com.google.gson.JsonParser.parseString("""
                {
                  "dependencies": [
                    {"project_id":"a","dependency_type":"required"},
                    {"project_id":"b","dependency_type":"incompatible"},
                    {"project_id":"c","dependency_type":"optional"},
                    {"version_id":"v1","dependency_type":"embedded"}
                  ]
                }
                """).getAsJsonObject();
        var deps = ModrinthLookupService.parseVersionDependencies(version);
        assertEquals(4, deps.size());
        assertEquals("required", deps.get(0).dependencyType());
        assertEquals("incompatible", deps.get(1).dependencyType());
    }

    @Test
    void persistAfterCompatEnrichPreservesFetchedAtAndDeps(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("create.jar");
        Files.write(jar, "create-payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");

        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hash + "\":{\"project_id\":\"proj\",\"id\":\"oldver\",\"version_number\":\"6.0.0\"}}";
            }

            @Override
            public String getJson(String url) {
                if (url.contains("/version_files") || url.contains("version_files")) {
                    return "{}";
                }
                if (url.contains("/projects")) {
                    return "[{\"id\":\"proj\",\"slug\":\"create\",\"client_side\":\"optional\","
                            + "\"server_side\":\"required\",\"title\":\"Create\"}]";
                }
                // project versions / version detail
                return "[{\"id\":\"newver\",\"version_number\":\"6.0.1\","
                        + "\"dependencies\":[{\"project_id\":\"flywheelproj\",\"dependency_type\":\"required\"}],"
                        + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"deadbeef\"}}]}]";
            }
        });

        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> byHash = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("create", jar)),
                cache,
                config);
        assertNotNull(byHash.get(hash));
        assertNotNull(byHash.get(hash).fetchedAt());
        Instant stamped = byHash.get(hash).fetchedAt();

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", byHash.get(hash));
        ModrinthLookupService.enrichCompatibleUpdates(
                byId, Map.of("create", hash), Set.of("create"), "neoforge", "1.21.1", 10);
        ModrinthLookupService.SideInfo enriched = byId.get("create");
        assertTrue(enriched.outdated());
        assertEquals(1, enriched.compatibleDependencies().size());
        assertEquals(stamped, enriched.fetchedAt());

        byHash.put(hash, enriched);
        ModrinthLookupService.persistCache(cache, byHash);

        ModrinthLookupService.resetForTests();
        Map<String, ModrinthLookupService.SideInfo> reloaded =
                ModrinthLookupService.lookupCacheOnly(
                        List.of(new ModrinthLookupService.Candidate("create", jar)), cache);
        ModrinthLookupService.SideInfo again = reloaded.get(hash);
        assertNotNull(again, "cache entry must survive reload after compat enrich");
        assertFalse(again.fetchedAtOrEpoch().equals(java.time.Instant.EPOCH));
        assertEquals(stamped, again.fetchedAt());
        assertEquals(1, again.compatibleDependencies().size());
        assertEquals("flywheelproj", again.compatibleDependencies().get(0).projectId());
        assertTrue(ModrinthLookupService.isFresh(again, java.time.Instant.now()));
    }

    @Test
    void isFreshRespectsHitAndMissTtl() {
        java.time.Instant now = java.time.Instant.parse("2026-07-21T12:00:00Z");
        ModrinthLookupService.SideInfo freshHit = new ModrinthLookupService.SideInfo(
                "p", "s", "required", "required", "T", false)
                .withFetchedAt(now.minusSeconds(3600));
        assertTrue(ModrinthLookupService.isFresh(freshHit, now));

        ModrinthLookupService.SideInfo staleHit = new ModrinthLookupService.SideInfo(
                "p", "s", "required", "required", "T", false)
                .withFetchedAt(java.time.Instant.EPOCH);
        assertFalse(ModrinthLookupService.isFresh(staleHit, now));

        ModrinthLookupService.SideInfo freshMiss = ModrinthLookupService.SideInfo.missInfo()
                .withFetchedAt(now.minusSeconds(3600));
        assertTrue(ModrinthLookupService.isFresh(freshMiss, now));

        ModrinthLookupService.SideInfo staleMiss = ModrinthLookupService.SideInfo.missInfo()
                .withFetchedAt(now.minusSeconds(8L * 24 * 3600));
        assertFalse(ModrinthLookupService.isFresh(staleMiss, now));
    }

    @Test
    void normalizeLoaderKeepsPlainForgeAndDisplayNames() {
        assertEquals("forge", ModrinthLookupService.normalizeLoader("forge"));
        assertEquals("forge", ModrinthLookupService.normalizeLoader("Forge"));
        assertEquals("neoforge", ModrinthLookupService.normalizeLoader("neoforge"));
        assertEquals("neoforge", ModrinthLookupService.normalizeLoader("NeoForge"));
        assertEquals("fabric", ModrinthLookupService.normalizeLoader("fabric"));
        assertEquals("Forge", ModrinthLookupService.loaderDisplayName("forge"));
        assertEquals("Fabric", ModrinthLookupService.loaderDisplayName("fabric"));
        assertEquals("NeoForge", ModrinthLookupService.loaderDisplayName("neoforge"));
    }

    @Test
    void applyIdentityUsesLoaderDisplayName() {
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "testmod");
        mods.add(mod);
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("testmod", new ModrinthLookupService.SideInfo(
                "abc", "testmod", "required", "unsupported", "Test Mod", false,
                "ver1", "1.0.0", true, "ver2", "1.1.0",
                "https://modrinth.com/mod/testmod/version/ver2"));
        ModrinthLookupService.applyIdentityToMods(mods, byId, "fabric");
        assertEquals("Fabric build 1.1.0 available",
                mods.get(0).getAsJsonObject().get("modrinth_update_label").getAsString());
    }

    @Test
    void alphaBeforeRelease() {
        ModrinthLookupService.SideInfo installed = new ModrinthLookupService.SideInfo(
                "p1", "somemod", "optional", "required", "Some Mod", false,
                "inst", "6.0.1", false, null, null, null);
        JsonObject alpha = new JsonObject();
        alpha.addProperty("id", "alphaid");
        alpha.addProperty("version_number", "6.0.1-alpha.3");
        assertFalse(ModrinthLookupService.isNewerThanInstalled(installed, alpha),
                "6.0.1-alpha.3 is older than the installed 6.0.1, not an update");
        assertTrue(ModrinthLookupService.compareMcTaggedVersions("6.0.1-alpha.3", "6.0.1") < 0);
        // guard: a real newer release is still an update
        JsonObject newer = new JsonObject();
        newer.addProperty("id", "newid");
        newer.addProperty("version_number", "6.0.2");
        assertTrue(ModrinthLookupService.isNewerThanInstalled(installed, newer));
    }

    @Test
    void differentMcLine() {
        // guard (today's line gate): another Minecraft line is never an in-place update
        assertEquals(0, ModrinthLookupService.compareMcTaggedVersions("1.21.1-1.3.2", "1.20.1-1.3.2"));
        assertEquals(0, ModrinthLookupService.compareMcTaggedVersions("1.20.1-2.0.0", "1.21.1-1.3.2"));
        ModrinthLookupService.SideInfo installed = new ModrinthLookupService.SideInfo(
                "p1", "somemod", "optional", "required", "Some Mod", false,
                "inst", "1.20.1-1.3.2", false, null, null, null);
        JsonObject otherLine = new JsonObject();
        otherLine.addProperty("id", "otherline");
        otherLine.addProperty("version_number", "1.21.1-1.4.0");
        assertFalse(ModrinthLookupService.isNewerThanInstalled(installed, otherLine));
    }

    /** The scan's stage lines come from rulebook text keys, not Java literals. */
    @Test
    void scanStageWordsComeFromTextKeys(@TempDir Path dir) throws Exception {
        Map<String, String> text = new HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.mods.scan.")) {
                text.put(id, "S:" + id);
            }
        }
        RulebookText.install(new Rulebook("t", "1", List.of(), Map.of(), Map.of(), text, Set.of()));
        Path jar = dir.resolve("mod.jar");
        Files.write(jar, "payload".getBytes(StandardCharsets.UTF_8));
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                return "[]";
            }
        });
        List<String> said = new java.util.ArrayList<>();
        dev.mcstatus.watchtower.core.collect.ModrinthScanProgress rec =
                new dev.mcstatus.watchtower.core.collect.ModrinthScanProgress() {
                    @Override
                    public void stage(String id, String label) {
                        said.add(label);
                    }

                    @Override
                    public void detail(String message) {
                        said.add(message);
                    }
                };
        ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("mod", jar)),
                dir.resolve("cache.json"),
                ReportConfig.builder().modrinthLookup(true).build(), rec);
        assertTrue(said.contains("S:text.mods.scan.stage_hash"), said.toString());
        assertTrue(said.contains("S:text.mods.scan.stage_cache"), said.toString());
        assertTrue(said.contains("S:text.mods.scan.detail_need_lookup"), said.toString());
    }

    // ---- A6: where the dependency list came from ----

    private static String depStateAfterEnrich(Path dir, String listDependencies, String versionDetail)
            throws Exception {
        Path jar = dir.resolve("create.jar");
        Files.write(jar, "create-installed".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) throws java.io.IOException {
                if (url.contains("/v2/version/")) {
                    if (versionDetail == null) {
                        throw new java.io.IOException("connection reset");
                    }
                    return versionDetail;
                }
                return "[{\"id\":\"newver\",\"version_number\":\"6.0.1\"," + listDependencies
                        + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"deadbeef\"}}]}]";
            }
        });
        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("create", new ModrinthLookupService.SideInfo(
                "proj", "create", "optional", "required", "Create", false,
                "old", "6.0.0", false, null, null, null));
        ModrinthLookupService.enrichCompatibleUpdates(
                byId, Map.of("create", hash), Set.of("create"), "neoforge", "1.21.1", 10);
        return byId.get("create").dependencyState();
    }

    @Test
    void dependencyStateListedWhenReleaseNamesDependencies(@TempDir Path dir) throws Exception {
        assertEquals("listed", depStateAfterEnrich(dir,
                "\"dependencies\":[{\"project_id\":\"fw\",\"dependency_type\":\"required\"}],", "{}"));
    }

    @Test
    void dependencyStateNoneListedWhenReleaseListsNone(@TempDir Path dir) throws Exception {
        assertEquals("none_listed", depStateAfterEnrich(dir, "\"dependencies\":[],", "{\"dependencies\":[]}"));
    }

    @Test
    void dependencyStateFetchFailedWhenTheDetailCallFails(@TempDir Path dir) throws Exception {
        assertEquals("fetch_failed", depStateAfterEnrich(dir, "", null));
    }

    @Test
    void dependencyStateUnreadableWhenEntriesCannotBeParsed(@TempDir Path dir) throws Exception {
        assertEquals("unreadable", depStateAfterEnrich(dir,
                "\"dependencies\":[{\"dependency_type\":\"required\"},{\"nonsense\":true}],", "{}"));
    }

    @Test
    void dependencyStateSurvivesCacheReloadAndOldCacheHasNone(@TempDir Path dir) throws Exception {
        ModrinthLookupService.SideInfo withState = new ModrinthLookupService.SideInfo(
                "p", "s", "required", "required", "T", false)
                .withDependencyState("none_listed").withFetchedAt(Instant.now());
        ModrinthLookupService.SideInfo withoutState = new ModrinthLookupService.SideInfo(
                "p2", "s2", "required", "required", "T2", false).withFetchedAt(Instant.now());
        Path cache = dir.resolve("cache.json");
        ModrinthLookupService.persistCache(cache, Map.of("a", withState, "b", withoutState));
        ModrinthLookupService.resetForTests();
        Path jarA = dir.resolve("a.jar");
        Files.write(jarA, "a".getBytes(StandardCharsets.UTF_8));
        // Reload through the cache file: the stored word comes back, an entry without one stays null.
        com.google.gson.JsonObject root = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        assertEquals("none_listed", root.getAsJsonObject("entries").getAsJsonObject("a").get("dependency_state").getAsString());
        assertFalse(root.getAsJsonObject("entries").getAsJsonObject("b").has("dependency_state"));
    }

    @Test
    void bodyWithNoLineEndIsCutWithoutSplittingACharacter() {
        // An emoji (two chars) straddling the limit: the cut must not keep only its first half.
        String raw = "a".repeat(ModrinthLookupService.BODY_MAX_CHARS - 1) + "\uD83D\uDE00" + "b".repeat(50);
        String cut = ModrinthLookupService.truncateBody(raw);
        assertEquals(ModrinthLookupService.BODY_MAX_CHARS - 1, cut.length());
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)));
    }

    // Beta.5 task 1.1: the cache remembers which WatchTower jar wrote it, and a new jar re-asks Modrinth once.
    private static Path stampedCache(Path dir, String writtenBy) {
        ModrinthLookupService.SideInfo info = new ModrinthLookupService.SideInfo(
                "p", "s", "required", "required", "T", false).withFetchedAt(Instant.now());
        Path cache = dir.resolve("modrinth-cache.json");
        ModrinthLookupService.persistCache(cache, new HashMap<>(Map.of("h1", info)), writtenBy);
        return cache;
    }

    @Test
    void cacheFromAnOlderJarCountsAsStale(@TempDir Path dir) {
        Path cache = stampedCache(dir, "1.0.0-beta.4");
        assertTrue(ModrinthLookupService.loadCache(cache, "1.0.0-beta.5").isEmpty());
    }

    @Test
    void cacheFromTheSameJarIsKept(@TempDir Path dir) {
        Path cache = stampedCache(dir, "1.0.0-beta.5");
        assertEquals(1, ModrinthLookupService.loadCache(cache, "1.0.0-beta.5").size());
    }

    @Test
    void unknownOrDevBuildOfTheSameVersionKeepsTheCache(@TempDir Path dir) {
        Path cache = stampedCache(dir, "1.0.0-beta.5");
        assertEquals(1, ModrinthLookupService.loadCache(cache, null).size());
        assertEquals(1, ModrinthLookupService.loadCache(cache, "").size());
        assertEquals(1, ModrinthLookupService.loadCache(cache, "1.0.0-beta.5+dev.abc123").size());
    }

    @Test
    void devBuildStampsTheVersionBeforeThePlus(@TempDir Path dir) throws Exception {
        Path cache = stampedCache(dir, "1.0.0-beta.5+dev.abc123");
        JsonObject root = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        assertEquals("1.0.0-beta.5", root.get("jar_version").getAsString());
        // A second dev build of the same version must not re-ask.
        assertEquals(1, ModrinthLookupService.loadCache(cache, "1.0.0-beta.5+dev.def456").size());
    }

    @Test
    void savingWithAnUnknownVersionKeepsTheStoredStamp(@TempDir Path dir) throws Exception {
        Path cache = stampedCache(dir, "1.0.0-beta.5");
        ModrinthLookupService.persistCache(cache, ModrinthLookupService.loadCache(cache, null), null);
        JsonObject root = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        assertEquals("1.0.0-beta.5", root.get("jar_version").getAsString());
    }

    @Test
    void cacheWithNoStampIsStaleForAKnownVersionOnly(@TempDir Path dir) {
        // Caches written before beta.5 carry no stamp; the first known jar re-asks once.
        Path cache = stampedCache(dir, null);
        assertEquals(1, ModrinthLookupService.loadCache(cache, null).size());
        assertTrue(ModrinthLookupService.loadCache(cache, "1.0.0-beta.5").isEmpty());
    }

    // ---- beta.6 A1: second try by mod id when Modrinth does not know the jar ----

    private record IdFallbackRun(Map<String, ModrinthLookupService.SideInfo> result, List<String> gets,
            Path cache, String hash) {
    }

    private static IdFallbackRun runIdFallback(Path dir, String projectsAnswer, String mc) throws Exception {
        Path jar = dir.resolve("cbb.jar");
        Files.write(jar, "rebuilt-jar".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");
        List<String> gets = new java.util.ArrayList<>();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                gets.add(java.net.URLDecoder.decode(url, StandardCharsets.UTF_8));
                return projectsAnswer;
            }
        });
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("createbuzzybees", jar)), cache, config,
                dev.mcstatus.watchtower.core.collect.ModrinthScanProgress.NOOP, null,
                new ModrinthLookupService.MatchContext("neoforge", mc,
                        Map.of("createbuzzybees", "Create Buzzy Bees")));
        return new IdFallbackRun(out, gets, cache, hash);
    }

    private static String buzzyProject(String loaders, String gameVersions) {
        return "[{\"id\":\"eYbO4GyQ\",\"slug\":\"create-buzzy-bees\",\"title\":\"Create: Buzzy Bees\","
                + "\"client_side\":\"required\",\"server_side\":\"required\","
                + "\"loaders\":" + loaders + ",\"game_versions\":" + gameVersions + "}]";
    }

    @Test
    void hashMissFoundByModIdOrNameIsAnIdMatchWithTheProjectFields(@TempDir Path dir) throws Exception {
        IdFallbackRun run = runIdFallback(dir, buzzyProject("[\"forge\",\"neoforge\"]", "[\"1.20.1\",\"1.21.1\"]"),
                "1.21.1");
        assertEquals(1, run.gets().size());
        assertTrue(run.gets().get(0).endsWith("ids=[\"createbuzzybees\",\"create-buzzy-bees\"]"), run.gets().get(0));
        ModrinthLookupService.SideInfo info = run.result().get(run.hash());
        assertNotNull(info);
        assertFalse(info.miss());
        assertEquals("eYbO4GyQ", info.projectId());
        assertEquals("create-buzzy-bees", info.slug());
        assertEquals("id", info.matchKind());
        assertNull(info.versionId(), "Modrinth does not know which build this jar is");

        // Cached like a hit, still an id match after a reload.
        ModrinthLookupService.SideInfo cached = ModrinthLookupService.loadCache(run.cache(), null).get(run.hash());
        assertEquals("id", cached.matchKind());

        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "createbuzzybees");
        mods.add(mod);
        ModrinthLookupService.applyIdentityToMods(mods, Map.of("createbuzzybees", cached));
        JsonObject row = mods.get(0).getAsJsonObject();
        assertEquals("eYbO4GyQ", row.get("modrinth_project_id").getAsString());
        assertEquals("create-buzzy-bees", row.get("modrinth_slug").getAsString());
        assertEquals("https://modrinth.com/mod/create-buzzy-bees", row.get("modrinth_url").getAsString());
        assertEquals("id", row.get("modrinth_match").getAsString());
        assertFalse(row.has("modrinth_outdated"), "no update claim for a jar Modrinth does not know");
    }

    @Test
    void hashHitIsAFileMatch(@TempDir Path dir) throws Exception {
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "testmod");
        mods.add(mod);
        ModrinthLookupService.applyIdentityToMods(mods, Map.of("testmod",
                new ModrinthLookupService.SideInfo("abc", "testmod", "required", "required", "Test", false)));
        assertEquals("file", mods.get(0).getAsJsonObject().get("modrinth_match").getAsString());
    }

    @Test
    void idFallbackRefusesAProjectForAnotherLoader(@TempDir Path dir) throws Exception {
        IdFallbackRun run = runIdFallback(dir, buzzyProject("[\"fabric\"]", "[\"1.21.1\"]"), "1.21.1");
        assertTrue(run.result().get(run.hash()).miss());
    }

    @Test
    void idFallbackRefusesAProjectForAnotherMinecraftVersion(@TempDir Path dir) throws Exception {
        IdFallbackRun run = runIdFallback(dir, buzzyProject("[\"neoforge\"]", "[\"1.20.1\"]"), "1.21.1");
        assertTrue(run.result().get(run.hash()).miss());
    }

    @Test
    void idFallbackRefusesAProjectWhoseSlugIsNotACandidate(@TempDir Path dir) throws Exception {
        String other = "[{\"id\":\"zzz\",\"slug\":\"core\",\"loaders\":[\"neoforge\"],\"game_versions\":[\"1.21.1\"]}]";
        IdFallbackRun run = runIdFallback(dir, other, "1.21.1");
        assertTrue(run.result().get(run.hash()).miss());
    }

    @Test
    void idFallbackNeedsAKnownMinecraftVersion(@TempDir Path dir) throws Exception {
        IdFallbackRun run = runIdFallback(dir, buzzyProject("[\"neoforge\"]", "[\"1.21.1\"]"), null);
        assertTrue(run.gets().isEmpty());
        assertTrue(run.result().get(run.hash()).miss());
    }

    @Test
    void aFailedIdFallbackKeepsAndCachesTheHashHits(@TempDir Path dir) throws Exception {
        Path hitJar = dir.resolve("hit.jar");
        Files.write(hitJar, "hit-jar".getBytes(StandardCharsets.UTF_8));
        Path missJar = dir.resolve("miss.jar");
        Files.write(missJar, "miss-jar".getBytes(StandardCharsets.UTF_8));
        String hitHash = ModrinthLookupService.sha512Hex(hitJar);
        String missHash = ModrinthLookupService.sha512Hex(missJar);
        Path cache = dir.resolve("modrinth-cache.json");
        List<String> gets = new java.util.ArrayList<>();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{\"" + hitHash + "\":{\"project_id\":\"abc\",\"id\":\"ver1\",\"version_number\":\"1.0\"}}";
            }

            @Override
            public String getJson(String url) throws java.io.IOException {
                gets.add(url);
                if (gets.size() == 1) {
                    return "[{\"id\":\"abc\",\"slug\":\"hitmod\",\"client_side\":\"required\","
                            + "\"server_side\":\"required\",\"title\":\"Hit Mod\"}]";
                }
                throw new java.io.IOException("connection reset");
            }
        });
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("hitmod", hitJar),
                        new ModrinthLookupService.Candidate("missmod", missJar)), cache, config,
                dev.mcstatus.watchtower.core.collect.ModrinthScanProgress.NOOP, null,
                new ModrinthLookupService.MatchContext("neoforge", "1.21.1", Map.of()));
        assertEquals(2, gets.size(), "the id fallback was asked and failed: " + gets);
        assertEquals("hitmod", out.get(hitHash).slug());
        assertFalse(out.containsKey(missHash), "the miss is not settled");
        Map<String, ModrinthLookupService.SideInfo> cached = ModrinthLookupService.loadCache(cache, null);
        assertEquals("hitmod", cached.get(hitHash).slug());
        assertFalse(cached.containsKey(missHash), "no miss cached, so the next scan asks again");
    }

    @Test
    void anUnansweredIdFallbackCachesNothing(@TempDir Path dir) throws Exception {
        IdFallbackRun run = runIdFallback(dir, "", "1.21.1");
        assertFalse(run.result().containsKey(run.hash()));
        assertFalse(ModrinthLookupService.loadCache(run.cache(), null).containsKey(run.hash()));
    }

    @Test
    void candidateSlugsAreTheIdTheIdWithDashesAndTheNameAsASlug() {
        assertEquals(List.of("create_bb", "create-bb"),
                List.copyOf(ModrinthLookupService.candidateSlugs("create_bb")));
        assertEquals(List.of("create-blocks-bogies"),
                List.copyOf(ModrinthLookupService.candidateSlugs("Create: Blocks & Bogies")));
    }

    @Test
    void anEmptyVersionFilesAnswerCachesNoMissForThatChunk(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("mod.jar");
        Files.write(jar, "blank-answer".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "";
            }

            @Override
            public String getJson(String url) {
                return "[]";
            }
        });
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                List.of(new ModrinthLookupService.Candidate("mod", jar)), cache, config);
        assertFalse(out.containsKey(hash), "no answer is not a miss");
        assertFalse(ModrinthLookupService.loadCache(cache, null).containsKey(hash),
                "nothing cached, so the next scan asks again");
    }

    // ---- Owed beta.7-13 checks & Stage 2.2 ----

    @Test
    void byModIndexIsSavedAndPreservedAcrossSaveCache(@TempDir Path dir) throws Exception {
        Path cache = dir.resolve("modrinth-cache.json");
        ModrinthLookupService.SideInfo info = new ModrinthLookupService.SideInfo(
                "p1", "testmod", "optional", "required", "Test Mod", false)
                .withFetchedAt(Instant.now());
        ModrinthLookupService.persistCache(cache, new HashMap<>(Map.of("h1", info)));
        ModrinthLookupService.saveModIndex(cache, Map.of("TestMod", "h1"));

        JsonObject before = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        assertEquals("h1", before.getAsJsonObject("by_mod").get("testmod").getAsString());

        ModrinthLookupService.persistCache(cache, new HashMap<>(Map.of("h1", info)));
        JsonObject after = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        assertTrue(after.has("by_mod"));
        assertEquals("h1", after.getAsJsonObject("by_mod").get("testmod").getAsString());
    }

    @Test
    void cachedTextWhyValuesCoverAllMissingAndFoundCases(@TempDir Path dir) throws Exception {
        ReportConfig off = ReportConfig.builder().modrinthLookup(false).build();
        ReportConfig on = ReportConfig.builder().modrinthLookup(true).build();

        assertEquals("lookup_off", ModrinthLookupService.cachedText("testmod", off, dir.toString()).why());
        assertEquals("no_scan", ModrinthLookupService.cachedText("testmod", on, dir.toString()).why());

        serverWithCachedBody(dir, null);
        Path cache = dev.mcstatus.watchtower.core.WatchtowerFiles.modrinthCache(dir);
        Path jar = dir.resolve("mods").resolve("textmod-1.0.jar");
        String hash = ModrinthLookupService.sha512Hex(jar);
        ModrinthLookupService.saveModIndex(cache, Map.of("textmod", hash));

        ModrinthLookupService.CachedText noText = ModrinthLookupService.cachedText("textmod", on, dir.toString());
        assertEquals("no_text", noText.why());
        assertEquals("https://modrinth.com/mod/textmod", noText.url());

        assertEquals("not_in_scan", ModrinthLookupService.cachedText("othermod", on, dir.toString()).why());

        serverWithCachedBody(dir, "Hello page");
        ModrinthLookupService.saveModIndex(cache, Map.of("textmod", hash));
        ModrinthLookupService.CachedText found = ModrinthLookupService.cachedText("textmod", on, dir.toString());
        assertNull(found.why());
        assertEquals("Hello page", found.body());
        assertEquals("https://modrinth.com/mod/textmod", found.url());
    }

    @Test
    void nameSearchMatchesExactFilenameAndCapsAtTwenty(@TempDir Path dir) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        List<ModrinthLookupService.Candidate> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < 22; i++) {
            String id = "mod" + i;
            Path jar = mods.resolve(id + "-1.0.jar");
            Files.writeString(jar, "payload-" + i, StandardCharsets.UTF_8);
            candidates.add(new ModrinthLookupService.Candidate(id, jar));
        }

        java.util.concurrent.atomic.AtomicInteger searchCalls = new java.util.concurrent.atomic.AtomicInteger();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                if (url.contains("/v2/search?")) {
                    int n = searchCalls.incrementAndGet();
                    if (n == 1) {
                        return "{\"hits\":[{\"project_id\":\"proj0\"}]}";
                    }
                    return "{\"hits\":[]}";
                }
                if (url.contains("/v2/project/proj0/version?")) {
                    return "[{\"id\":\"ver0\",\"version_number\":\"1.0\",\"files\":[{\"filename\":\"mod0-1.0.jar\"}]}]";
                }
                if (url.endsWith("/v2/project/proj0")) {
                    return "{\"id\":\"proj0\",\"slug\":\"mod0\",\"client_side\":\"optional\","
                            + "\"server_side\":\"required\",\"title\":\"Mod 0\"}";
                }
                return "[]";
            }
        });

        Path cache = dir.resolve("modrinth-cache.json");
        Map<String, ModrinthLookupService.SideInfo> out = ModrinthLookupService.lookup(
                candidates,
                cache,
                ReportConfig.builder().modrinthLookup(true).build(),
                dev.mcstatus.watchtower.core.collect.ModrinthScanProgress.NOOP,
                null,
                new ModrinthLookupService.MatchContext("neoforge", "1.21.1", Map.of()));

        assertEquals(20, searchCalls.get(), "name search is capped at 20 misses per scan");
        String hash0 = ModrinthLookupService.sha512Hex(mods.resolve("mod0-1.0.jar"));
        ModrinthLookupService.SideInfo info0 = out.get(hash0);
        assertNotNull(info0);
        assertEquals("name", info0.matchKind());
        assertEquals("proj0", info0.projectId());
        assertEquals("ver0", info0.versionId());
    }

    @Test
    void resolveDependencyTitlesFetchesExactVersionNumbersAndPersistsInCache(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("consumer.jar");
        Files.write(jar, "consumer-jar".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = dir.resolve("modrinth-cache.json");

        List<String> gets = new java.util.ArrayList<>();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) {
                String decoded = java.net.URLDecoder.decode(url, StandardCharsets.UTF_8);
                gets.add(decoded);
                if (decoded.contains("/v2/versions?ids=")) {
                    return "[{\"id\":\"depVer2\",\"project_id\":\"projLib\",\"version_number\":\"2.4.0\"}]";
                }
                if (decoded.contains("/v2/projects?ids=")) {
                    return "[{\"id\":\"projLib\",\"slug\":\"cool-lib\",\"title\":\"Cool Library\"}]";
                }
                if (decoded.contains("/v2/project/projCons/version?")) {
                    return "[{\"id\":\"consVer2\",\"version_number\":\"2.0.0\","
                            + "\"dependencies\":[{\"version_id\":\"depVer2\",\"dependency_type\":\"required\"}],"
                            + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"newhash\"}}]}]";
                }
                return "[]";
            }
        });

        Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
        byId.put("consumer", new ModrinthLookupService.SideInfo(
                "projCons", "consumer", "optional", "required", "Consumer", false,
                "consVer1", "1.0.0", false, null, null, null));

        ModrinthLookupService.enrichCompatibleUpdates(
                byId, Map.of("consumer", hash), Set.of(), "neoforge", "1.21.1", 50);

        assertTrue(gets.stream().anyMatch(u -> u.contains("/v2/versions?ids=[\"depVer2\"]")), gets.toString());
        ModrinthLookupService.SideInfo updated = byId.get("consumer");
        assertEquals(1, updated.compatibleDependencies().size());
        ModrinthLookupService.VersionDependency dep = updated.compatibleDependencies().get(0);
        assertEquals("depVer2", dep.versionId());
        assertEquals("projLib", dep.projectId());
        assertEquals("2.4.0", dep.versionNumber());
        assertEquals("Cool Library", dep.title());
        assertEquals("cool-lib", dep.slug());

        ModrinthLookupService.persistCache(cache, Map.of(hash, updated));
        ModrinthLookupService.SideInfo reloaded = ModrinthLookupService.loadCache(cache, null).get(hash);
        assertNotNull(reloaded);
        assertEquals("2.4.0", reloaded.compatibleDependencies().get(0).versionNumber());
        assertEquals("projLib", reloaded.compatibleDependencies().get(0).projectId());
    }

    @Test
    void resolveDependencyVersionsRespectsOutboundGateWhenOffline(@TempDir Path dir) {
        dev.mcstatus.watchtower.core.net.Internet.useConf(
                () -> dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("MODRINTH_LOOKUP=false"));
        try {
            Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
            byId.put("consumer", new ModrinthLookupService.SideInfo(
                    "projCons", "consumer", "optional", "required", "Consumer", false,
                    "consVer1", "1.0.0", true, "consVer2", "2.0.0", null)
                    .withDependencies(List.of(new ModrinthLookupService.VersionDependency(
                            "projLib", "depVer2", "required"))));

            // Must not throw or touch the network when MODRINTH_LOOKUP=false
            ModrinthLookupService.enrichCompatibleUpdates(
                    byId, Map.of("consumer", "h1"), Set.of(), "neoforge", "1.21.1", 50);
            assertNull(byId.get("consumer").compatibleDependencies().get(0).versionNumber());
            assertEquals(1, ModrinthLookupService.httpClientCreationsForTests());
        } finally {
            dev.mcstatus.watchtower.core.net.Internet.reset();
        }
    }
}
