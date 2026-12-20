package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.RuleKind;
import dev.mcstatus.watchtower.core.findings.SeverityCeiling;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Runs every case in {@code samples/rulebook-conformance/cases}. The same case files are meant for the
 * other engine implementations (the recovery tool), so a case spells out its rule, its facts and the
 * exact canonical JSON the runner must produce.
 */
class RulebookConformanceTest {

    /** The case folder, found by walking up from the working directory. */
    static Path casesDir() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path c = p.resolve("samples").resolve("rulebook-conformance").resolve("cases");
            if (Files.isDirectory(c)) {
                return c;
            }
        }
        fail("samples/rulebook-conformance/cases was not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    static List<Path> caseFiles() throws IOException {
        try (Stream<Path> s = Files.list(casesDir())) {
            return s.filter(f -> f.getFileName().toString().endsWith(".json")).sorted().toList();
        }
    }

    static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    /** What a case run produced. */
    record Outcome(String json, boolean partial, List<String> skipped) {}

    /** Loads the case's {@code rule_yaml} from a folder. */
    static LoadResult loadYaml(JsonObject c, Path tmp) throws IOException {
        String file = c.getAsJsonObject("bundle").getAsJsonArray("rules").get(0).getAsJsonObject()
                .get("file").getAsString();
        Path f = tmp.resolve(file);
        Files.createDirectories(f.getParent());
        Files.writeString(f, c.get("rule_yaml").getAsString(), StandardCharsets.UTF_8);
        return RulebookLoader.loadFolder(tmp, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
    }

    /** The loaded rules together with the case's own limits and lists. */
    static Rulebook bookOf(JsonObject c, LoadResult loaded) {
        JsonObject book = c.has("book") ? c.getAsJsonObject("book") : new JsonObject();
        Map<String, Object> limits = new LinkedHashMap<>();
        if (book.has("limits")) {
            book.getAsJsonObject("limits").entrySet().forEach(e -> {
                double d = e.getValue().getAsDouble();
                limits.put(e.getKey(), d == Math.rint(d) ? (Object) (long) d : (Object) d);
            });
        }
        Map<String, List<String>> lists = new LinkedHashMap<>();
        if (book.has("lists")) {
            book.getAsJsonObject("lists").entrySet().forEach(e -> {
                List<String> l = new ArrayList<>();
                e.getValue().getAsJsonArray().forEach(x -> l.add(x.getAsString()));
                lists.put(e.getKey(), l);
            });
        }
        Map<String, LimitDef> defs = defsOf(c, limits);
        return new Rulebook("conformance", "1", loaded.book().rules(), limits, lists, Map.of(),
                loaded.book().factsRead(), "", "", defs, null, null, null);
    }

    /** Limit metadata from the optional bundle.limitMeta: {name: {conf, min, max, display}}. */
    static Map<String, LimitDef> defsOf(JsonObject c, Map<String, Object> limits) {
        Map<String, LimitDef> defs = new LinkedHashMap<>();
        JsonObject meta = c.has("bundle") && c.getAsJsonObject("bundle").has("limitMeta")
                ? c.getAsJsonObject("bundle").getAsJsonObject("limitMeta") : new JsonObject();
        limits.forEach((k, v) -> {
            JsonObject m = meta.has(k) ? meta.getAsJsonObject(k) : null;
            double value = ((Number) v).doubleValue();
            defs.put(k, m == null ? LimitDef.plain(value) : new LimitDef(value,
                    m.has("conf") ? m.get("conf").getAsString() : null,
                    m.has("display") && m.get("display").getAsBoolean(),
                    m.has("min") ? m.get("min").getAsDouble() : null,
                    m.has("max") ? m.get("max").getAsDouble() : null));
        });
        return defs;
    }

    /** The case's optional {@code conf} field (key to string) as the conf map the resolver reads. */
    static Map<String, String> confOf(JsonObject c) {
        StringBuilder text = new StringBuilder();
        if (c.has("conf")) {
            c.getAsJsonObject("conf").entrySet()
                    .forEach(e -> text.append(e.getKey()).append('=').append(e.getValue().getAsString()).append((char) 10));
        }
        return dev.mcstatus.watchtower.core.config.WatchtowerConf.parse(text.toString()).present();
    }

    static LongSupplier clockOf(JsonObject c) {
        if (!c.has("clock")) {
            return () -> 0L;
        }
        long step = c.getAsJsonObject("clock").get("stepNanos").getAsLong();
        AtomicLong now = new AtomicLong();
        return () -> now.getAndAdd(step);
    }

    static RunLimits limitsOf(JsonObject c) {
        JsonObject l = c.getAsJsonObject("limits");
        return new RunLimits(Duration.ofMillis(l.get("perRegexMs").getAsLong()),
                Duration.ofMillis(l.get("perScanMs").getAsLong()), l.get("maxInputBytes").getAsInt());
    }

    static Facts factsOf(JsonObject c) {
        return RuleTestHook.factsFrom(c.getAsJsonObject("facts"), c.getAsJsonObject("scope"));
    }

    static Outcome execute(JsonObject c, LoadResult loaded) {
        Rulebook book = bookOf(c, loaded);
        RunResult r = RuleRunner.run(book, factsOf(c), limitsOf(c), new LimitResolver(book, confOf(c)), clockOf(c));
        List<String> skipped = new ArrayList<>();
        loaded.diagnostics().forEach(d -> skipped.add(d.message()));
        r.skipped().forEach(d -> skipped.add(d.message()));
        return new Outcome(Finding.canonicalJson(capIfAsked(c, r.findings())), r.partial(), skipped);
    }

    /** Optional case field "cap": apply the severity ceiling, as Findings does, before comparing. */
    static List<Finding> capIfAsked(JsonObject c, List<Finding> found) {
        if (!c.has("cap") || !c.get("cap").getAsBoolean()) {
            return found;
        }
        List<Finding> capped = new ArrayList<>();
        for (Finding f : found) {
            RuleKind kind = null;
            for (RuleKind k : RuleKind.values()) {
                if (k.showsOn().equals(f.showsOn())) {
                    kind = k;
                }
            }
            capped.addAll(kind == null ? List.of(f) : SeverityCeiling.cap(kind, List.of(f)));
        }
        return capped;
    }

    /** Null when the outcome is what the case expects, else a description of the difference. */
    static String compare(String name, JsonObject c, Outcome o) {
        String expected = c.get("expected").getAsString();
        if (!expected.equals(o.json())) {
            return name + ": expected " + expected + " but got " + o.json();
        }
        if (c.get("expected_partial").getAsBoolean() != o.partial()) {
            return name + ": partial was " + o.partial();
        }
        List<String> want = new ArrayList<>();
        for (JsonElement e : c.getAsJsonArray("expected_skipped")) {
            want.add(e.getAsString());
        }
        if (want.size() != o.skipped().size()) {
            return name + ": expected " + want.size() + " skipped but got " + o.skipped();
        }
        for (int i = 0; i < want.size(); i++) {
            if (!o.skipped().get(i).startsWith(want.get(i))) {
                return name + ": skipped[" + i + "] was '" + o.skipped().get(i) + "', wanted '" + want.get(i) + "'";
            }
        }
        // Optional case field "expected_ceiling": the per-kind ceiling table must match, key by key.
        if (c.has("expected_ceiling")) {
            JsonObject ceil = c.getAsJsonObject("expected_ceiling");
            for (RuleKind k : RuleKind.values()) {
                if (!ceil.has(k.showsOn())) {
                    return name + ": ceiling table has " + k.showsOn() + ", the case does not";
                }
                JsonElement w = ceil.get(k.showsOn());
                String wanted = w.isJsonNull() ? null : w.getAsString();
                if (!java.util.Objects.equals(wanted, SeverityCeiling.forKind(k))) {
                    return name + ": ceiling for " + k.showsOn() + " was " + SeverityCeiling.forKind(k)
                            + ", wanted " + wanted;
                }
            }
        }
        return null;
    }

    @Test
    void casesFolderIsNotEmpty() throws Exception {
        assertFalse(caseFiles().isEmpty(), "no conformance cases found in " + casesDir());
    }

    @Test
    void everyCaseGivesItsExpectedOutput() throws Exception {
        List<Path> files = caseFiles();
        assertFalse(files.isEmpty(), "no conformance cases found in " + casesDir());
        List<String> failures = new ArrayList<>();
        for (Path file : files) {
            JsonObject c = read(file);
            Path tmp = Files.createTempDirectory("wt-conf");
            try {
                String problem = compare(c.get("name").getAsString(), c, execute(c, loadYaml(c, tmp)));
                if (problem != null) {
                    failures.add(problem);
                }
            } catch (RuntimeException e) {
                failures.add(file.getFileName() + ": threw " + e);
            }
        }
        assertEquals(List.of(), failures);
    }

    /** Prints one SHA-256 over every case output; tools/test-rulebook-conformance.mjs prints the same line. */
    @Test
    void printsConformanceDigest() throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        for (Path file : caseFiles()) {
            JsonObject c = read(file);
            Path tmp = Files.createTempDirectory("wt-conf");
            Outcome o = execute(c, loadYaml(c, tmp));
            md.update((c.get("name").getAsString() + "\n" + o.json() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) {
            hex.append(String.format("%02x", b));
        }
        System.out.println("CONFORMANCE-DIGEST " + hex);
        // Same value tools/test-rulebook-conformance.mjs prints for the 70 cases; a new case changes both together.
        assertEquals("6218aefe4683ea42240a2f07d3a6037326e431b2931f3f5dfdd29136f89f0cb8", hex.toString());
    }
}
