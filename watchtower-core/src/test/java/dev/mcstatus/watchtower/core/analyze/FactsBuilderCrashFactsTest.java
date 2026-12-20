package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.FmlIssueParser;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator.EvalContext;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class FactsBuilderCrashFactsTest {

    private static final Path INTEL = Path.of("..", "samples", "fixtures", "crash-intelligence");

    private static JsonObject mod(String id, String version) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("version", version);
        return o;
    }

    private static EvalContext contextFor(String text) {
        JsonObject crash = new JsonObject();
        CrashReportParser.parse(text, List.of()).applyTo(crash);
        crash.addProperty("text", text);
        JsonObject row = new JsonObject();
        row.addProperty("summary", "row summary");
        row.addProperty("description", "row description");
        JsonArray mods = new JsonArray();
        mods.add(mod("Create", "0.5.1"));
        mods.add(mod("kubejs", "7.2.0"));
        return EvalContext.of(crash, row, mods, FmlIssueParser.parse(text),
                "latest line", "stderr line", "pre crash line");
    }

    @Test
    void crashFactsMatchEvaluatorText() throws Exception {
        int checked = 0;
        try (Stream<Path> files = Files.list(INTEL)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".txt") || f.toString().endsWith(".log")).toList()) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                EvalContext ctx = contextFor(text);
                Facts f = FactsBuilder.crashFacts(ctx);
                assertEquals(CrashRuleEvaluator.crashReportText(ctx), f.get("crash.text.report").orElseThrow(), p.toString());
                assertEquals(CrashRuleEvaluator.stackText(ctx), f.get("crash.text.stack").orElseThrow(), p.toString());
                assertEquals(ctx.crash().has("description") ? ctx.crash().get("description").getAsString() : "",
                        f.get("crash.text.description").orElseThrow(), p.toString());
                checked++;
            }
        }
        assertTrue(checked >= 5, "expected the crash-intelligence inputs, found " + checked);
    }

    @Test
    void logExcerptsAndModsAreFilled() {
        EvalContext ctx = contextFor("Description: x\njava.lang.NullPointerException\n");
        Facts f = FactsBuilder.crashFacts(ctx);
        assertEquals("latest line", f.get("log.latest_excerpt").orElseThrow());
        assertEquals("stderr line", f.get("log.stderr_excerpt").orElseThrow());
        assertEquals("pre crash line", f.get("log.pre_crash_excerpt").orElseThrow());
        assertEquals(List.of("create", "kubejs"), f.get("mods.installed_ids").orElseThrow());
        assertEquals(List.of("create=0.5.1", "kubejs=7.2.0"), f.get("mods.installed_versions").orElseThrow());
    }

    @Test
    void fmlIssueListsFollowTheEvaluatorFields() {
        JsonArray issues = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("mod_id", "alloyed");
        a.addProperty("message", "Missing dependency");
        a.addProperty("file", "alloyed.jar");
        JsonObject b = new JsonObject();
        b.addProperty("raw", "raw only line");
        issues.add(a);
        issues.add(b);
        EvalContext ctx = EvalContext.of(new JsonObject(), null, null, issues, null, null, null);
        Facts f = FactsBuilder.crashFacts(ctx);
        assertEquals(List.of("alloyed"), f.get("fml.issue_mod_ids").orElseThrow());
        assertEquals(List.of("Missing dependency", "raw only line"), f.get("fml.issue_messages").orElseThrow());
        assertEquals(List.of("alloyed.jar"), f.get("fml.issue_files").orElseThrow());
    }

    @Test
    void oddJsonShapesNeverThrow() {
        JsonObject issue = new JsonObject();
        JsonObject nested = new JsonObject();
        nested.addProperty("a", "b");
        issue.add("message", nested);
        issue.addProperty("mod_id", "alloyed");
        JsonArray issues = new JsonArray();
        issues.add(issue);
        JsonObject m = new JsonObject();
        m.addProperty("id", "create");
        JsonArray arr = new JsonArray();
        arr.add("1");
        arr.add("2");
        m.add("version", arr);
        JsonArray mods = new JsonArray();
        mods.add(m);
        EvalContext ctx = EvalContext.of(new JsonObject(), null, mods, issues, null, null, null);
        Facts f = FactsBuilder.crashFacts(ctx);
        assertEquals(List.of("alloyed"), f.get("fml.issue_mod_ids").orElseThrow());
        assertEquals(List.of(nested.toString()), f.get("fml.issue_messages").orElseThrow());
        assertEquals(List.of("create=" + arr), f.get("mods.installed_versions").orElseThrow());
    }

    @Test
    void emptyContextStillBuilds() {
        Facts f = FactsBuilder.crashFacts(EvalContext.of(null, null, null, null, null, null, null));
        assertEquals(List.of(), f.get("mods.installed_ids").orElseThrow());
        assertEquals(List.of(), f.get("fml.issue_messages").orElseThrow());
        assertEquals("", f.get("log.latest_excerpt").orElseThrow());
        assertFalse(f.get("server.loader").isPresent());
    }

    @Test
    void serverFactsComeFromTheScope() {
        EvalContext ctx = EvalContext.of(new JsonObject(), null, null, null, null, null, null);
        Facts f = FactsBuilder.crashFacts(ctx, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertEquals("1.21.1", f.get("server.minecraft_version").orElseThrow());
        assertEquals("neoforge", f.get("server.loader").orElseThrow());
        assertEquals("21.1.233", f.get("server.loader_version").orElseThrow());
        assertEquals("2.0.0", f.get("server.watchtower_version").orElseThrow());
        assertEquals("1.21.1", f.scope().minecraftVersion());
    }

    @Test
    void everyCrashFactIsNamedInTheList() {
        // The ticking facts are set only when the report has a ticking section, so this report has a player one.
        EvalContext ctx = contextFor("Description: x\njava.lang.NullPointerException\n\n-- Entity being ticked --\nDetails:\n"
                + "\tEntity Type: minecraft:player (x)\n\tEntity Name: Hana_Sky\n\tEntity's Exact location: 1.0, 2.0, 3.0\n");
        Facts f = FactsBuilder.crashFacts(ctx, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        for (String name : dev.mcstatus.watchtower.core.rulebook.FactCatalogue.builtin().names()) {
            if (f.get(name).isPresent()) {
                assertTrue(FactsBuilder.CRASH_FACT_NAMES.contains(name), name + " is set but not in CRASH_FACT_NAMES");
            }
        }
        for (String name : FactsBuilder.CRASH_FACT_NAMES) {
            assertTrue(f.get(name).isPresent(), name + " is listed but crashFacts does not set it");
        }
    }

    @Test
    void kindFactsSplitTheSixFieldsAndJoinThemLowerCase() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "Java.Lang.Boom");
        crash.addProperty("mod_file", "Mod.Jar");
        crash.addProperty("summary", "Sum");
        crash.addProperty("description", "Loading NBT Data");
        crash.addProperty("failure_message", "Fail");
        crash.addProperty("root_exception", "Root.Cause");
        Facts f = FactsBuilder.crashFacts(EvalContext.of(crash, null, null, null, null, null, null));
        assertEquals("Java.Lang.Boom", f.get("crash.exception").orElseThrow());
        assertEquals("Mod.Jar", f.get("crash.mod_file").orElseThrow());
        assertEquals("Sum", f.get("crash.summary").orElseThrow());
        assertEquals("Fail", f.get("crash.failure_message").orElseThrow());
        assertEquals("Root.Cause", f.get("crash.root_exception").orElseThrow());
        assertEquals("java.lang.boom mod.jar sum loading nbt data fail root.cause",
                f.get("crash.text.combined").orElseThrow());
        Facts empty = FactsBuilder.crashFacts(EvalContext.of(new JsonObject(), null, null, null, null, null, null));
        assertEquals("     ", empty.get("crash.text.combined").orElseThrow());
        assertEquals("", empty.get("crash.exception").orElseThrow());
    }

    /** The catalogue-only rules (external kill, watchdog follow-up) read facts the crash path fills, not planned ones. */
    @Test
    void theFactsTheCatalogueRulesReadAreFilled() {
        JsonObject watchdog = new JsonObject();
        watchdog.addProperty("description", "Watching Server");
        watchdog.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected a stall");
        JsonObject row = new JsonObject();
        row.addProperty("incident_id", "inc-crash-a.txt");
        Facts w = FactsBuilder.crashFacts(EvalContext.of(watchdog, row, null, null, null, null, null));
        assertEquals(true, w.get("crash.is_watchdog").orElseThrow());
        assertEquals("inc-crash-a.txt", w.get("crash.group.incident_id").orElseThrow());
        assertEquals("", w.get("crash.failure_kind").orElseThrow());

        JsonObject killed = new JsonObject();
        killed.addProperty("failure_kind", "external_kill");
        Facts k = FactsBuilder.crashFacts(EvalContext.of(killed, null, null, null, null, null, null));
        assertEquals("external_kill", k.get("crash.failure_kind").orElseThrow());
        assertEquals(false, k.get("crash.is_watchdog").orElseThrow());
        assertEquals("", k.get("crash.group.incident_id").orElseThrow());

        JsonObject old = new JsonObject();
        old.addProperty("failure_kind", "oom");
        Facts o = FactsBuilder.crashFacts(EvalContext.of(old, null, null, null, null, null, null));
        assertEquals("host_resource", o.get("crash.failure_kind").orElseThrow(), "an old kind is read mapped");
    }
}
