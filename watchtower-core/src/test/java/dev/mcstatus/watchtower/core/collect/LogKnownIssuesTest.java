package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * LL2 #24: the rulebook list of known log-line problems. The list-matching cases live in
 * samples/rulebook-conformance/log-known-issues.json and are shared with the DR viewer (logKnownIssues.test.mjs);
 * the tests that need Java (a swapped book, the grade) stay here.
 */
class LogKnownIssuesTest {

    static List<LogKnownIssues.Hit> run(LogKnownIssues list, List<String> lines) {
        LogKnownIssues.Scan scan = list.newScan();
        List<LogKnownIssues.Hit> hits = new ArrayList<>();
        for (String l : lines) {
            hits.addAll(scan.line(l));
        }
        hits.addAll(scan.finish());
        return hits;
    }

    private static JsonArray sharedCases() throws Exception {
        Path p = Path.of("").toAbsolutePath();
        while (p != null) {
            Path f = p.resolve("samples").resolve("rulebook-conformance").resolve("log-known-issues.json");
            if (Files.isRegularFile(f)) {
                return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonArray("cases");
            }
            p = p.getParent();
        }
        throw new AssertionError("log-known-issues.json was not found");
    }

    private static List<String> strings(JsonElement arr) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : arr.getAsJsonArray()) {
            out.add(e.getAsString());
        }
        return out;
    }

    private static LogKnownIssues listOf(JsonObject c) {
        JsonElement list = c.get("list");
        return list.isJsonPrimitive() ? LogKnownIssues.builtin() : LogKnownIssues.of(strings(list));
    }

    /** A line is a string, or {fill, text} where {i} counts 1..fill. */
    private static List<String> linesOf(JsonArray lines) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : lines) {
            if (e.isJsonPrimitive()) {
                out.add(e.getAsString());
            } else {
                JsonObject o = e.getAsJsonObject();
                for (int i = 1; i <= o.get("fill").getAsInt(); i++) {
                    out.add(o.get("text").getAsString().replace("{i}", Integer.toString(i)));
                }
            }
        }
        return out;
    }

    private static void check(JsonObject c) {
        String type = c.get("type").getAsString();
        if ("problems".equals(type)) {
            List<String> items = c.get("items").isJsonNull() ? null : strings(c.get("items"));
            assertEquals(c.get("expect").getAsInt(), LogKnownIssues.problems(items).size(),
                    LogKnownIssues.problems(items).toString());
        } else if ("client_noise".equals(type)) {
            dev.mcstatus.watchtower.core.collect.ModLogAnalyzer analyzer = new dev.mcstatus.watchtower.core.collect.ModLogAnalyzer();
            for (String l : linesOf(c.getAsJsonArray("lines"))) {
                analyzer.processLine(l);
            }
            int total = 0;
            String sample = null;
            for (JsonElement r : analyzer.toJsonArray()) {
                if ("client_noise".equals(r.getAsJsonObject().get("mod_id").getAsString())) {
                    total = r.getAsJsonObject().get("total").getAsInt();
                    sample = r.getAsJsonObject().get("sample_line").getAsString();
                }
            }
            assertEquals(c.get("expectTotal").getAsInt(), total);
            if (c.has("expectSample")) {
                assertEquals(c.get("expectSample").getAsString(), sample);
            }
        } else if ("takes".equals(type)) {
            assertEquals(c.get("expect").getAsBoolean(), listOf(c).takesLine(c.get("line").getAsString()));
        } else {
            List<LogKnownIssues.Hit> hits = run(listOf(c), linesOf(c.getAsJsonArray("lines")));
            JsonArray expect = c.getAsJsonArray("expect");
            assertEquals(expect.size(), hits.size(), hits.toString());
            for (int i = 0; i < expect.size(); i++) {
                JsonObject e = expect.get(i).getAsJsonObject();
                LogKnownIssues.Hit h = hits.get(i);
                assertEquals(e.get("id").getAsString(), h.id());
                assertEquals(e.get("severity").getAsString(), h.severity());
                assertEquals(e.get("mod").isJsonNull() ? null : e.get("mod").getAsString(), h.mod());
                if (e.has("group")) {
                    assertEquals(e.get("group").getAsBoolean(), h.group());
                }
            }
        }
    }

    @TestFactory
    Stream<DynamicTest> sharedCaseTests() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonElement el : sharedCases()) {
            JsonObject c = el.getAsJsonObject();
            tests.add(DynamicTest.dynamicTest(c.get("id").getAsString(), () -> check(c)));
        }
        return tests.stream();
    }

    // ---- Batch B (B11): rows that false-hit, proved on a real line and a near-miss ------------------------------

    private static String row(String list, String prefix) {
        return RulebookService.builtinBook().lists().get(list).stream().filter(i -> i.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError(list + " has no row " + prefix));
    }

    private static boolean finds(String pattern, String line) {
        return java.util.regex.Pattern.compile(pattern).matcher(line).find();
    }

    @Test
    void fatalLineNeedsAModNameBeforeRequires() {
        String pattern = row("list.log.fatal_lines", "regex \\bMod").substring("regex ".length());
        assertTrue(finds(pattern, "Mod examplemod requires neoforge 21.1.200 or above"));
        assertFalse(finds(pattern, "This option requires Java 21 or above"));
    }

    @Test
    void registryMissingShapeIgnoresUrls() {
        String pattern = row("list.log.mod_errors", "registry_missing regex-exact").substring(
                "registry_missing regex-exact ".length());
        java.util.regex.Matcher real = java.util.regex.Pattern.compile(pattern).matcher(
                "Unknown registry key examplemod:iron_gear in data file");
        assertTrue(real.find());
        assertEquals("examplemod", real.group(1));
        assertFalse(finds(pattern, "See https://example.com/x for details"));
    }

    @Test
    void techModRowsNeedTheirOwnLogger() {
        String kube = row("list.log.tech_mod_errors", "kubejs_script").substring("kubejs_script ".length())
                .replace(" error,exception", "");
        assertTrue(finds(kube, "[12:00:01] [Server thread/ERROR] [KubeJS Server/]: Error occurred while handling event"));
        assertFalse(finds(kube, "[12:00:01] [Server thread/INFO] [KubeJS Server/]: Loaded 5/5 KubeJS server scripts with 0 errors"));
        String ae2 = row("list.log.tech_mod_errors", "ae2_grid").substring("ae2_grid ".length())
                .replace(" error,failed,overload", "");
        assertTrue(finds(ae2, "[12:00:01] [Server thread/ERROR] [appeng.me.service.GridService]: grid overload"));
        assertFalse(finds(ae2, "[12:00:01] [Netty/ERROR]: Failed to rename network packet"));
    }

    @Test
    void crafttweakerNeedsAnErrorLevel() {
        // synthetic: no real CraftTweaker 1.21 log line was found
        String pattern = row("list.log.silent_fails", "crafttweaker").substring("crafttweaker warning 1 2 ".length());
        assertTrue(finds(pattern, "[12:00:00] [Server thread/ERROR] [CraftTweaker]: Error in scripts/recipes.zs line 12"));
        assertFalse(finds(pattern, "[12:00:00] [Server thread/INFO] [CraftTweaker]: Loading scripts ... no error"));
    }

    @Test
    void commandsLoggerIsAClassNameNotATail() {
        assertTrue(RulebookService.builtinBook().lists().get("list.log.vanilla_loggers").contains("name commands"));
        assertFalse(RulebookService.builtinBook().lists().get("list.log.vanilla_loggers").contains("tail commands"));
        // The engine, not just the list: the plain Commands class is vanilla, a mod class of that name is not.
        dev.mcstatus.watchtower.core.analyze.ModErrorPatterns p = dev.mcstatus.watchtower.core.analyze.ModErrorPatterns.builtin();
        assertTrue(p.isVanillaName("commands"), "[Commands] is the game's own logger");
        assertFalse(p.isVanillaTail("commands"), "[com.mymod.Commands] is not");
        // 'tail main' is kept on purpose: [minecraft/Main] and [net.minecraft.server.Main] are the game's launcher class.
        assertTrue(p.isVanillaTail("main"), "[minecraft/Main] stays vanilla");
    }

    @Test
    void ae2GridPlaceThreeNeedsAGridWordNotAnyNetworkWord() {
        String p3 = row("list.log.mod_errors", "ae2_grid regex \\b(?:grid").substring("ae2_grid regex ".length());
        assertTrue(finds(p3, "[ERROR]: appeng channel limit reached"));
        assertTrue(finds(p3, "[ERROR]: appeng grid node lost"));
        assertTrue(finds(p3, "[ERROR]: appeng overloaded controller"));
        assertFalse(finds(p3, "[ERROR]: appeng failed to send network packet"), "network alone no longer counts");
    }

    @Test
    void builtinListHasNoProblems() {
        assertEquals(List.of(), LogKnownIssues.problems(RulebookService.builtinBook().lists().get(LogKnownIssues.LIST)));
    }

    // LL3 task 4: the info plugin notice is an issue row of severity info; a lone info row leaves the grade healthy.
    @Test
    void infoPluginNoticeDoesNotChangeGrade() {
        com.google.gson.JsonArray rows = new com.google.gson.JsonArray();
        com.google.gson.JsonObject info = new com.google.gson.JsonObject();
        info.addProperty("severity", "info");
        rows.add(info);
        var none = dev.mcstatus.watchtower.core.status.StatusRows.of(new com.google.gson.JsonArray(), 0, false);
        var withInfo = dev.mcstatus.watchtower.core.status.StatusRows.of(rows, 0, false);
        assertEquals(none.grade(), withInfo.grade());
        assertEquals("healthy", withInfo.grade());
    }

    @Test
    void groupFlagParsedAndOptional() {
        LogKnownIssues list = LogKnownIssues.of(List.of(
                "grouped info group line=alpha (\\S+)", "plain info line=beta (\\S+)"));
        assertTrue(run(list, List.of("alpha x1")).get(0).group());
        assertFalse(run(list, List.of("beta x1")).get(0).group());
        assertEquals(List.of(), LogKnownIssues.problems(List.of("grouped info group line=alpha")));
    }

    // LL3 task 9 (M2): runtime callers read the live book, so a swapped list reaches them. builtin() stays the jar's list.
    @Test
    void activeListsFollowBookSwap() {
        var base = RulebookService.builtinBook();
        java.util.Map<String, List<String>> lists = new java.util.HashMap<>(base.lists());
        List<String> items = new ArrayList<>(lists.get(LogKnownIssues.LIST));
        items.add("swap-extra info line=zzswapzz");
        lists.put(LogKnownIssues.LIST, items);
        var next = new dev.mcstatus.watchtower.core.rulebook.Rulebook(base.id(), base.version(), base.rules(),
                base.limits(), lists, base.text(), base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        var service = new RulebookService(next);
        dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(service);
        try {
            assertTrue(LogKnownIssues.active().takesLine("zzswapzz here"));
            assertFalse(LogKnownIssues.builtin().takesLine("zzswapzz here"));
            service.swap(base);
            assertFalse(LogKnownIssues.active().takesLine("zzswapzz here"), "active follows the next swap");
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(null);
        }
        assertFalse(LogKnownIssues.active().takesLine("zzswapzz here"));
    }

    // T9b E: a book that leaves the known-issues list out falls back to the built-in list, like the fatal-crash and
    // mod-list checks, so a pack missing a list never turns the checks off.
    @Test
    void activeFallsBackToTheBuiltInListWhenTheBookHasNoList() {
        var base = RulebookService.builtinBook();
        java.util.Map<String, List<String>> lists = new java.util.HashMap<>(base.lists());
        lists.remove(LogKnownIssues.LIST);
        var next = new dev.mcstatus.watchtower.core.rulebook.Rulebook(base.id(), base.version(), base.rules(),
                base.limits(), lists, base.text(), base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(new RulebookService(next));
        try {
            assertSame(LogKnownIssues.builtin(), LogKnownIssues.active());
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(null);
        }
    }

    // LL5 Patch 13: five grouped runtime errors of Minecraft 1.21, and a grouped row with no mod counts every line.

    private static List<JsonObject> rowsOf(String... lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(java.util.Set.of());
        List<JsonObject> rows = new ArrayList<>();
        LogKnownIssues.Rows out = new LogKnownIssues.Rows(rows, new java.util.HashSet<>());
        for (String l : lines) {
            out.add(scan.line(l), null);
        }
        out.add(scan.finish(), null);
        return rows;
    }

    private static JsonObject only(List<JsonObject> rows, String kind) {
        List<JsonObject> hit = rows.stream().filter(r -> kind.equals(r.get("kind").getAsString())).toList();
        assertEquals(1, hit.size(), rows.toString());
        return hit.get(0);
    }

    private static final String ERR = "[01Dec2026 10:00:00.000] [Server thread/ERROR] [net.minecraft.server.Foo/]: ";

    @Test
    void itemStackCountRangeIsAGroupedWarning() {
        JsonObject row = only(rowsOf(ERR + "Failed to save block entity",
                "java.lang.IllegalStateException: Value must be within range [1;99]: 0; Item must not be minecraft:air"),
                "known.mc-itemstack-count-range");
        assertEquals("warning", row.get("severity").getAsString());
        assertFalse(rowsOf(ERR + "Value must be within range [1;99]: 5").stream()
                .anyMatch(r -> r.get("kind").getAsString().equals("known.mc-itemstack-count-range")));
    }

    @Test
    void unregisteredMobEffectIsCritical() {
        JsonObject row = only(rowsOf(ERR + "Failed to save player data", "java.lang.IllegalStateException: Unregistered holder in"
                + " ResourceKey[minecraft:root / minecraft:mob_effect]: Direct{com.example.Effect@1}"), "known.mc-unregistered-mob-effect");
        assertEquals("critical", row.get("severity").getAsString());
    }

    @Test
    void payloadEncodeFailureIsADisconnectNotACrash() {
        JsonObject row = only(rowsOf(ERR + "Error sending packet", "io.netty.handler.codec.EncoderException: Failed to encode"
                + " packet 'clientbound/minecraft:custom_payload' (examplemod:sync)"), "known.netty-payload-disconnect");
        assertEquals("info", row.get("severity").getAsString());
    }

    @Test
    void sableUnknownPacketsAreAGroupedWarning() {
        String[] rec = {ERR + "Exception caught in connection", "Caused by: java.io.IOException: Received an invalid packet ID: 254",
                "\tat TRANSFORMER/sable@1.0.4/dev.ryanhcode.sable.network.udp.SableUDPPacketDecoder.decode(SableUDPPacketDecoder.java:36)"};
        JsonObject row = only(rowsOf(rec), "known.sable-udp-flood");
        assertEquals("warning", row.get("severity").getAsString());
        assertFalse(rowsOf(ERR + "Exception caught", "Caused by: java.io.IOException: Received an invalid packet ID: 254",
                "\tat com.example.Other.decode(Other.java:1)").stream()
                .anyMatch(r -> r.get("kind").getAsString().equals("known.sable-udp-flood")));
    }

    @Test
    void farSetBlockCountsEveryLine() {
        String[] lines = new String[600];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = "[01Dec2026 10:00:" + String.format("%02d", i % 60) + ".000] [Worker-Main-1/ERROR] [net.minecraft.Util/]: Detected"
                    + " setBlock in a far chunk [" + i + ", -3], pos: BlockPos{x=" + i + ", y=-54, z=-48}, status: minecraft:features";
        }
        JsonObject row = only(rowsOf(lines), "known.worldgen-far-setblock");
        assertEquals(600, row.get("count").getAsInt());
        assertEquals("info", row.get("severity").getAsString());
    }

    /** LL5 Patch 14: both plugin sentences name the plugin, in group 1 or group 2 of the item. */
    @Test
    void pluginErrorNamesThePluginFromEitherSentence() {
        List<JsonObject> rows = rowsOf(
                "[10:00:00] [Server thread/ERROR]: Plugin GSit v1.10.0 has failed to register events for class dev.geco.gsit.Events",
                "[10:00:01] [Server thread/ERROR]: Error occurred while enabling CustomPlugins v2.1 (Is it up to date?)");
        JsonObject row = only(rows, "known.plugin-error");
        assertEquals(2, row.get("count").getAsInt(), row.toString());
        assertEquals(List.of("gsit", "customplugins"), strings(row.get("examples")));
    }
}
