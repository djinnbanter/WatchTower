package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookSourcesTest {

    @TempDir
    Path server;

    private static final String ID = "issue.lag.mspt-high";

    private static String rule(String id, int priority, String fact) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: %d
                when: { fact: %s, above: 50 }
                result: { severity: warning }
                text: { summary: Tick lag detected }
                """.formatted(id, priority, fact);
    }

    private static String rule(String id) {
        return rule(id, 50, "mc.tps.overworld.mspt");
    }

    private static String path(String id) {
        return "rules/" + id.replace('.', '/') + ".yaml";
    }

    private static byte[] bundleBytes(String version, Map<String, String> yamlById) {
        List<RulebookBundleWriter.RuleFile> files = new ArrayList<>();
        yamlById.forEach((id, yaml) -> files.add(new RulebookBundleWriter.RuleFile(path(id), yaml)));
        return RulebookBundleWriter.write(new RulebookBundleWriter.Header("test", version, Map.of(), Map.of(),
                Map.of()), files);
    }

    private static InputStream bundle(String version, Map<String, String> yamlById) {
        return new ByteArrayInputStream(bundleBytes(version, yamlById));
    }

    private void write(String rel, String text) throws IOException {
        Path p = server.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    private void writeOfficial(String version, Map<String, String> yamlById) throws IOException {
        Path p = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(p.getParent());
        Files.write(p, bundleBytes(version, yamlById));
    }

    private static Rulebook empty() {
        return new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
    }

    private static List<String> ids(Rulebook book) {
        return book.rules().stream().map(Rule::id).toList();
    }

    private static RuleListing row(List<RuleListing> rows, String id) {
        return rows.stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(
                () -> new AssertionError("no row for " + id + " in " + rows));
    }

    private static Rulebook merged(LoadedSources s, Switches sw) {
        return RulebookSources.merge(s.builtin().book(), s.official().book(), sw);
    }

    @Test
    void rebuildReadsOfficialPart() throws Exception {
        String other = "issue.lag.other";
        writeOfficial("2", Map.of(ID, rule(ID)));
        StateStore state = new InMemoryStateStore();
        Rulebook all = RulebookSources.rebuild(server, bundle("1", Map.of(other, rule(other))), state,
                RebuildInputs.defaults());
        assertEquals(Source.OFFICIAL, all.rules().stream().filter(r -> r.id().equals(ID)).findFirst()
                .orElseThrow().source());
        assertEquals("1+2", all.version());

        Rulebook noOfficial = RulebookSources.rebuild(server, bundle("1", Map.of(other, rule(other))), state,
                new RebuildInputs(false, Map.of()));
        assertTrue(noOfficial.rules().stream().noneMatch(r -> r.source() == Source.OFFICIAL));
        assertFalse(ids(noOfficial).contains(ID));
        assertEquals("1", noOfficial.version());

        Rulebook threeArg = RulebookSources.rebuild(server, bundle("1", Map.of(other, rule(other))), state);
        assertEquals(ids(all), ids(threeArg));
        assertEquals(all.version(), threeArg.version());
    }

    @Test
    void rebuildAppliesSavedSwitches() throws Exception {
        StateStore state = new InMemoryStateStore();
        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(Map.of(ID, false)).toJson());
        state.write(doc);
        Rulebook book = RulebookSources.rebuild(server, bundle("1", Map.of(ID, rule(ID))), state);
        assertFalse(ids(book).contains(ID));
    }

    @Test
    void mergeOrderOfficialBeatsBuiltin() throws Exception {
        writeOfficial("2", Map.of(ID, rule(ID)));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        Rulebook all = merged(s, Switches.none());
        assertEquals(1, all.rules().size());
        assertEquals(Source.OFFICIAL, all.rules().get(0).source());
        Rulebook onlyBuiltin = RulebookSources.merge(s.builtin().book(), empty(), Switches.none());
        assertEquals(Source.BUILTIN, onlyBuiltin.rules().get(0).source());
        assertEquals("1+2", all.version());
        assertEquals("1", onlyBuiltin.version());
    }

    @Test
    void mergedVersionWithoutOfficial() throws Exception {
        LoadedSources none = RulebookSources.load(server, bundle("2026.12.16", Map.of(ID, rule(ID))));
        assertEquals("2026.12.16", RulebookSources.mergedVersion(none));
        writeOfficial("2026.12.20", Map.of(ID, rule(ID)));
        LoadedSources both = RulebookSources.load(server, bundle("2026.12.16", Map.of(ID, rule(ID))));
        assertEquals("2026.12.16+2026.12.20", RulebookSources.mergedVersion(both));
    }

    @Test
    void switchedOffRemovesRule() {
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        Switches off = new Switches(Map.of(ID, false));
        assertTrue(off.isOff(ID));
        assertFalse(Switches.none().isOff(ID));
        assertTrue(ids(merged(s, Switches.none())).contains(ID));
        assertFalse(ids(merged(s, off)).contains(ID));
        assertTrue(row(RulebookSources.listing(s, Switches.none()), ID).on());
        assertFalse(row(RulebookSources.listing(s, off), ID).on());
    }

    @Test
    void switchesRoundTripThroughJson() {
        JsonObject o = new JsonObject();
        o.addProperty("a.b.c", false);
        o.addProperty("d.e.f", true);
        o.addProperty("junk", "yes");
        Switches sw = Switches.fromJson(o);
        assertTrue(sw.isOff("a.b.c"));
        assertFalse(sw.isOff("d.e.f"));
        assertFalse(sw.isOff("junk"));
        JsonObject back = sw.toJson();
        assertFalse(back.get("a.b.c").getAsBoolean());
        assertTrue(back.get("d.e.f").getAsBoolean());
        assertEquals(Switches.none(), Switches.fromJson(null));
    }

    @Test
    void renameMapSeesEveryRuleEvenOneThatIsSwitchedOff() throws Exception {
        String yaml = rule("issue.lag.new-name") + "replaces: issue.lag.old-name" + (char) 10;
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of("issue.lag.new-name", yaml)));
        Switches off = new Switches(Map.of("issue.lag.new-name", false));
        assertFalse(ids(merged(s, off)).contains("issue.lag.new-name"), "the switch drops it from the live book");
        assertEquals(Map.of("issue.lag.old-name", "issue.lag.new-name"), RulebookSources.replacesOf(s));
    }

    @Test
    void officialRuleOnPlannedFactIsWaitingForData() throws Exception {
        String mine = "issue.lag.mine";
        writeOfficial("2", Map.of(mine, rule(mine, 50, "mc.tps.overworld.mspt")));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        List<RuleListing> rows = RulebookSources.listing(s, Switches.none());
        assertTrue(row(rows, mine).waitingForData(), "reads a fact WatchTower does not collect yet");
        assertTrue(row(rows, mine).on(), "it stays on");
        assertFalse(row(rows, mine).needsNewer());
        assertFalse(row(rows, ID).waitingForData(), "a built-in rule is checked at publish, never waiting");
    }

    @Test
    void ruleForAnotherVersionIsNotWaitingForData() throws Exception {
        String mine = "issue.lag.old-only";
        writeOfficial("2", Map.of(ID, rule(ID), mine, """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["1.12.x"], loader: ["all loaders"] }
                priority: 50
                when: { fact: server.loader, equals: forge }
                result: { severity: warning }
                text: { summary: Old pack }
                """.formatted(mine)));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        RuleListing r = row(RulebookSources.listing(s, Switches.none()), mine);
        assertFalse(r.waitingForData(), "a scope skip is not a problem and not waiting");
        assertEquals("", r.note());
    }

    @Test
    void officialUnknownFactIsNeedsNewer() throws Exception {
        String id = "issue.lag.future";
        writeOfficial("2", Map.of(ID, rule(ID), id, rule(id, 50, "fact.not.real")));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        assertFalse(ids(s.official().book()).contains(id));
        RuleListing r = row(RulebookSources.listing(s, Switches.none()), id);
        assertTrue(r.needsNewer());
        assertFalse(r.on());
        assertEquals(Source.OFFICIAL, r.source());
    }

    @Test
    void missingOfficialIsEmpty() {
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        assertTrue(s.official().book().rules().isEmpty());
        assertEquals(List.of(), s.official().diagnostics());
    }

    @Test
    void officialReadFromCurrent() throws Exception {
        writeOfficial("2", Map.of(ID, rule(ID)));
        Path old = server.resolve("watchtower/rulebook/official/rulebook.json.gz");
        Files.createDirectories(old.getParent());
        Files.write(old, bundleBytes("9", Map.of("issue.lag.other", rule("issue.lag.other"))));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of()));
        assertEquals(List.of(ID), ids(s.official().book()));
    }

    @Test
    void replacedByNamesTheWinningSource() throws Exception {
        writeOfficial("2", Map.of(ID, rule(ID)));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID),
                "issue.lag.other", rule("issue.lag.other"))));
        List<RuleListing> rows = RulebookSources.listing(s, Switches.none());
        assertEquals("official", row(rows, ID).replacedBy());
        assertNull(row(rows, "issue.lag.other").replacedBy());
        assertEquals("1", row(rows, "issue.lag.other").version());
        assertEquals("issues", row(rows, ID).showsOn());
    }

    @Test
    void mergedOrderIsPriorityThenId() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("issue.lag.b", rule("issue.lag.b", 200, "mc.tps.overworld.mspt"));
        m.put("issue.lag.a", rule("issue.lag.a", 200, "mc.tps.overworld.mspt"));
        m.put("issue.lag.c", rule("issue.lag.c", 900, "mc.tps.overworld.mspt"));
        LoadedSources s = RulebookSources.load(server, bundle("1", m));
        assertEquals(List.of("issue.lag.c", "issue.lag.a", "issue.lag.b"), ids(merged(s, Switches.none())));
    }

    @Test
    void skippedOfficialUpdateIsNotedOnTheBuiltinRow() throws Exception {
        writeOfficial("2", Map.of(ID, rule(ID, 50, "fact.not.real")));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        RuleListing r = row(RulebookSources.listing(s, Switches.none()), ID);
        assertEquals(Source.BUILTIN, r.source());
        assertTrue(r.on());
        assertFalse(r.needsNewer());
        assertEquals("A newer official copy needs a newer WatchTower.", r.note());
    }

    @Test
    void corruptOfficialFileKeepsBuiltinsWithOneError() throws Exception {
        Path p = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[] {1, 2, 3, 4, 5});
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        assertTrue(s.official().book().rules().isEmpty());
        assertEquals(1, s.official().diagnostics().stream().filter(d -> d.level() == Level.ERROR).count(),
                s.official().diagnostics().toString());
        assertEquals(List.of(ID), ids(merged(s, Switches.none())));
    }

    @Test
    void fiveArgMergeAcceptsConf() {
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(ID, rule(ID))));
        Rulebook b = RulebookSources.merge(s.builtin().book(), empty(), Switches.none(),
                Map.of("some.group", "off"));
        assertEquals(List.of(ID), ids(b));
    }

    @Test
    void listingCarriesTitle() throws Exception {
        String titled = "issue.lag.titled";
        String bare = "issue.lag.bare";
        String builtinRule = rule(titled).replace("text: { summary: Tick lag detected }",
                "text: { title: Tick lag, summary: Tick lag detected }");
        writeOfficial("2", Map.of("issue.lag.mine", rule("issue.lag.mine").replace(
                "text: { summary: Tick lag detected }", "text: { title: My own name, summary: Mine }")));
        LoadedSources s = RulebookSources.load(server, bundle("1", Map.of(titled, builtinRule, bare, rule(bare))));
        List<RuleListing> rows = RulebookSources.listing(s, Switches.none());
        assertEquals("Tick lag", row(rows, titled).title(), "a built-in rule shows its text.title");
        assertEquals("", row(rows, bare).title(), "a rule with no title shows an empty one");
        assertEquals("My own name", row(rows, "issue.lag.mine").title(), "an official rule shows its text.title");
    }
}
