package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R13 T2 (D14, Q3): the Minecraft version Modrinth is asked for is the exact version the report names. */
class ModrinthMinecraftVersionTest {

    private static JsonObject facts(String mc) {
        return JsonParser.parseString("""
                {"meta":{"minecraft_version":"%s"},"optional":{"mods":[
                  {"id":"a","version":"1.21.1-1.3.2","jar_file":"a-1.21.1-1.3.2.jar"},
                  {"id":"b","version":"1.21.1-2.0.0","jar_file":"b-1.21.1-2.0.0.jar"}]}}
                """.formatted(mc)).getAsJsonObject();
    }

    /** Guard: no version in the facts, so the live snapshot decides. */
    @Test
    void snapshotUsedWhenFactsHaveNoVersion(@TempDir Path dir) throws Exception {
        Path wt = dir.resolve("watchtower");
        Files.createDirectories(wt);
        Files.writeString(wt.resolve("snapshot.json"),
                "{\"source\":\"watchtower\",\"minecraft_version\":\"1.21.1\"}");
        JsonObject noVersion = JsonParser.parseString("{\"meta\":{},\"optional\":{\"mods\":[]}}").getAsJsonObject();
        assertEquals("1.21.1", ModrinthLookupService.resolveMinecraftVersion(noVersion, dir.toString()));
    }

    @Test
    void releaseCandidateStaysWhole(@TempDir Path dir) {
        assertEquals("1.21.1-rc1",
                ModrinthLookupService.resolveMinecraftVersion(facts("1.21.1-rc1"), dir.toString()));
    }

    @Test
    void snapshotWeekIsNotAJarGuess(@TempDir Path dir) {
        assertEquals("25w14a",
                ModrinthLookupService.resolveMinecraftVersion(facts("25w14a"), dir.toString()));
    }

    private static com.google.gson.JsonArray modsWithMinecraft(String version) {
        return JsonParser.parseString("[{\"id\":\"minecraft\",\"version\":\"" + version + "\"}]").getAsJsonArray();
    }

    /** The scan job has no meta version before the first report, so it reads the `minecraft` mod row. */
    @Test
    void modsListKeepsReleaseCandidateWhole() {
        assertEquals("1.21.1-rc1", ModrinthLookupService.minecraftVersionFromMods(modsWithMinecraft("1.21.1-rc1")));
        assertEquals("1.21-pre2", ModrinthLookupService.minecraftVersionFromMods(modsWithMinecraft("1.21-pre2")));
    }

    @Test
    void modsListKeepsSnapshotWhole() {
        assertEquals("25w14a", ModrinthLookupService.minecraftVersionFromMods(modsWithMinecraft("25w14a")));
    }

    @Test
    void modsListPlainReleaseUnchanged() {
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromMods(modsWithMinecraft("1.21.1")));
        assertEquals("1.21.1", ModrinthLookupService.minecraftVersionFromMods(modsWithMinecraft("1.21.1-build.5")));
    }

    /** Q3 (a): a release-candidate server never gets a file built for the release line. */
    @Test
    void releaseCandidateGetsNoParentLine() {
        com.google.gson.JsonArray versions = JsonParser.parseString("""
                [{"id":"line","game_versions":["1.21"]},{"id":"other","game_versions":["1.20.1"]}]
                """).getAsJsonArray();
        assertEquals(0, ModrinthLookupService.preferMatchingGameVersion(versions, "1.21.1-rc1").size());
        assertEquals(0, ModrinthLookupService.preferMatchingGameVersion(versions, "25w14a").size());
    }

    /** Product rule: Modrinth is lookup only. The transport sees metadata URLs, never a jar file. */
    @Test
    void noJarDownloaded(@TempDir Path dir) throws Exception {
        java.util.List<String> urls = new java.util.ArrayList<>();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                urls.add(url);
                return "{}";
            }

            @Override
            public String getJson(String url) {
                urls.add(url);
                return "[{\"id\":\"v2\",\"version_number\":\"1.21.1-rc1-9.9.9\","
                        + "\"game_versions\":[\"1.21.1-rc1\"],\"files\":[{\"primary\":true,"
                        + "\"url\":\"https://cdn.modrinth.com/data/p/versions/v2/a-9.9.9.jar\","
                        + "\"filename\":\"a-9.9.9.jar\",\"hashes\":{\"sha512\":\"new\"}}]}]";
            }
        });
        Path jar = dir.resolve("a.jar");
        Files.writeString(jar, "installed");
        java.util.Map<String, ModrinthLookupService.SideInfo> byId = new java.util.HashMap<>();
        byId.put("a", new ModrinthLookupService.SideInfo(
                "P1", "a", "optional", "required", "A", false,
                "v1", "1.21.1-rc1-1.0.0", false, null, null, null));
        ModrinthLookupService.enrichCompatibleUpdates(byId,
                java.util.Map.of("a", ModrinthLookupService.sha512Hex(jar)), java.util.Set.of("a"),
                "neoforge", "1.21.1-rc1", 10);
        org.junit.jupiter.api.Assertions.assertFalse(urls.isEmpty());
        for (String url : urls) {
            org.junit.jupiter.api.Assertions.assertTrue(url.startsWith("https://api.modrinth.com/v2/"), url);
            org.junit.jupiter.api.Assertions.assertFalse(url.contains("cdn.modrinth.com") || url.endsWith(".jar"), url);
        }
        assertEquals(true, urls.stream().anyMatch(u -> u.contains("game_versions")
                && java.net.URLDecoder.decode(u, java.nio.charset.StandardCharsets.UTF_8)
                .contains("[\"1.21.1-rc1\"]")));
        ModrinthLookupService.resetForTests();
    }
}
