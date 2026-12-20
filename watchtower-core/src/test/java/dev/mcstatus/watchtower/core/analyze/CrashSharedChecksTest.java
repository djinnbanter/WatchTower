package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** R10 Task 5: one out-of-memory check, one FML banner gate, one mod-load check. */
class CrashSharedChecksTest {

    private static final Path MAIN = pick(
            Path.of("src", "main", "java", "dev", "mcstatus", "watchtower", "core"),
            Path.of("watchtower-core", "src", "main", "java", "dev", "mcstatus", "watchtower", "core"));

    private static Path pick(Path... options) {
        for (Path p : options) {
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        return options[0];
    }

    private static String source(String rel) throws Exception {
        return Files.readString(MAIN.resolve(rel));
    }

    private static JsonArray crashRows(String summary) {
        JsonObject row = new JsonObject();
        row.addProperty("summary", summary);
        JsonArray rows = new JsonArray();
        rows.add(row);
        return rows;
    }

    // ---- spec 3.6: one OOM check ----

    @Test
    void nativeThreadIsNative() {
        String t = "unable to create new native thread";
        assertTrue(CrashClassifier.isOom(t));
        assertEquals("native", CrashClassifier.resolveOomKind(t, t));
        assertEquals("native", FactsBuilder.oomKindFromCrashes(crashRows("Unable to create new native thread")));
    }

    @Test
    void directBufferWithoutMemoryWordIsNotHeap() {
        assertFalse(CrashClassifier.isOom("direct buffer pool is busy"));
        assertNull(FactsBuilder.oomKindFromCrashes(crashRows("Direct buffer pool is busy")),
                "'direct buffer' alone must not open a memory issue");
        assertEquals("native", FactsBuilder.oomKindFromCrashes(crashRows("OutOfMemoryError: Direct buffer memory")));
    }

    @Test
    void gcOverheadLimitIsOom() {
        assertTrue(CrashClassifier.isOom("gc overhead limit exceeded"));
        assertEquals("heap", FactsBuilder.oomKindFromCrashes(crashRows("GC overhead limit exceeded")));
    }

    @Test
    void nativeAllocationIsOom() {
        String t = "native memory allocation (mmap) failed to map 4096 bytes";
        assertTrue(CrashClassifier.isOom(t));
        assertEquals("native", CrashClassifier.resolveOomKind(t, t));
        assertEquals("native", FactsBuilder.oomKindFromCrashes(crashRows("Native memory allocation (mmap) failed")));
    }

    @Test
    void insufficientMemoryIsOom() {
        String t = "there is insufficient memory for the java runtime environment to continue";
        assertTrue(CrashClassifier.isOom(t));
        assertEquals("native", FactsBuilder.oomKindFromCrashes(crashRows(t)));
    }

    @Test
    void metaspaceKind() {
        String t = "java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(t, t));
        assertEquals("metaspace", FactsBuilder.oomKindFromCrashes(crashRows(t)));
    }

    @Test
    void compressedClassSpaceIsMetaspace() {
        String t = "java.lang.OutOfMemoryError: Compressed class space";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(t, t));
    }

    /** Review focus 3: Metaspace inside another exception still gives metaspace. */
    @Test
    void metaspaceAsCause() {
        String t = "java.util.concurrent.CompletionException: java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(t, t));
    }

    /** Start flags and GC log lines name Metaspace; only an error line does. */
    @Test
    void metaspaceFlagsAndGcLinesWithHeapErrorAreHeap() {
        String t = "-XX:MaxMetaspaceSize=256m\nMetaspace used 12000K, committed 13000K\n"
                + "java.lang.OutOfMemoryError: Java heap space";
        assertEquals("heap", CrashClassifier.resolveOomKind(t, t));
        assertEquals("heap", FactsBuilder.oomKindFromCrashes(crashRows(t)));
    }

    /** A heap error and a Metaspace error in one report: Metaspace is the cause, so it wins. */
    @Test
    void metaspaceWinsOverHeap() {
        String t = "java.lang.OutOfMemoryError: Java heap space\nCaused by: java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(t, t));
    }

    /** Same for native: a Metaspace error outranks a native phrase in the same report. */
    @Test
    void metaspaceWinsOverNative() {
        String t = "java.lang.OutOfMemoryError: Direct buffer memory\nCaused by: java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(t, t));
    }

    @Test
    void metaspaceInCausedByAndSuppressed() {
        String caused = "java.lang.RuntimeException: boom\nCaused by: java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(caused, caused));
        String suppressed = "java.lang.RuntimeException: boom\n\tSuppressed: java.lang.OutOfMemoryError: Metaspace";
        assertEquals("metaspace", CrashClassifier.resolveOomKind(suppressed, suppressed));
    }

    @Test
    void heapStaysHeap() {
        String t = "java.lang.OutOfMemoryError: Java heap space";
        assertEquals("heap", CrashClassifier.resolveOomKind(t, t));
    }

    /** Re-check note: the classifier already routed native-only text through isNativeOom; the shared check changes nothing there. */
    @Test
    void classifierAnswerForNativeOnlyTextIsUnchanged() {
        for (String text : new String[] {
                "Native memory allocation (mmap) failed to map 4096 bytes",
                "There is insufficient memory for the Java Runtime Environment to continue."}) {
            JsonObject crash = new JsonObject();
            crash.addProperty("summary", text);
            crash.addProperty("description", text);
            CrashClassifier.Classification c = CrashClassifier.classify(crash);
            assertEquals("host_resource", c.category(), text);
            assertEquals(CrashClassifier.FK_HOST_RESOURCE, c.failureKind(), text);
            assertEquals("native", c.details().get("oom_kind").getAsString(), text);
        }
    }

    @Test
    void narratorSaysNativeForNativeOnlyText() {
        JsonObject crash = new JsonObject();
        crash.addProperty("summary", "Native memory allocation (mmap) failed to map 4096 bytes");
        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("Out of native memory", n.likelyCause());
    }

    @Test
    void narratorHasNoOwnChecks() throws Exception {
        String src = source("analyze/CrashNarrator.java");
        assertFalse(src.contains("private static boolean isOom"));
        assertFalse(src.contains("private static boolean isModLoad"));
    }

    @Test
    void factsBuilderHasNoOwnOomList() throws Exception {
        String src = source("analyze/FactsBuilder.java");
        assertFalse(src.contains("blob.contains(\"gc overhead\")"));
        assertFalse(src.contains("blob.contains(\"outofmemory\")"));
    }

    // ---- spec 3.7: one FML banner gate ----

    @Test
    void crashOptionalDepsIsParsed() {
        JsonObject row = new JsonObject();
        row.addProperty("description", "[main/WARN] [neoforge/]: Unsupported installed optional dependencies:\n"
                + "\tMod ID: 'optionalmod', Requested by: 'hostmod', Actual version: '[MISSING]'\n");
        JsonArray crashes = new JsonArray();
        crashes.add(row);
        JsonObject optional = new JsonObject();
        FactsBuilder.mergeFmlIssues(optional, crashes);
        assertTrue(optional.has("fml_issues"), "banner in crash text must add an fml_issues row");
        assertFalse(optional.getAsJsonArray("fml_issues").isEmpty());
    }

    @Test
    void crashWithoutBannerStaysEmpty() {
        JsonObject row = new JsonObject();
        row.addProperty("description", "java.lang.NullPointerException: boom\n\tat examplemod.Thing.run(Thing.java:10)");
        JsonArray crashes = new JsonArray();
        crashes.add(row);
        JsonObject optional = new JsonObject();
        FactsBuilder.mergeFmlIssues(optional, crashes);
        assertFalse(optional.has("fml_issues"));
        assertFalse(optional.has("known_pattern_hits"));
    }

    // ---- spec 3.8: one mod-load check ----

    @Test
    void modLoadOneCheck() throws Exception {
        assertFalse(source("analyze/CrashNarrator.java").contains("modloadingcrash"));
        assertTrue(CrashClassifier.isModLoad("fmlmodloading", null, null));
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "FMLModLoading went wrong");
        assertEquals("Mod failed to load", CrashNarrator.narrate(crash, new JsonArray()).likelyCause());
    }

    @Test
    void narratorUsesTheClassifierModLoadCheck() throws Exception {
        assertTrue(source("analyze/CrashNarrator.java").contains("CrashClassifier.isModLoad("));
    }

    @Test
    void startupStillUsesPhraseOnly() throws Exception {
        String src = source("collect/log/StartupProfileScanner.java");
        assertTrue(src.contains("hasModLoadPhrase("));
        assertFalse(src.contains("isModLoad("));
    }

    // ---- one fixture, both sides (DR: tools/test-crash-shared-checks.mjs) ----

    private static JsonObject sharedFixture() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            Path p = dir.resolve("samples/rulebook-conformance/crash-shared-checks.json");
            if (Files.exists(p)) {
                return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }
        fail("crash-shared-checks.json not found");
        return null;
    }

    private static String strOrNull(JsonObject o, String k) {
        return o.get(k).isJsonNull() ? null : o.get(k).getAsString();
    }

    @Test
    void javaMatchesTheSharedFixture() throws Exception {
        JsonObject fx = sharedFixture();
        for (JsonElement e : fx.getAsJsonArray("oom")) {
            JsonObject c = e.getAsJsonObject();
            assertEquals(c.get("expect").getAsBoolean(), CrashClassifier.isOom(c.get("text").getAsString()), c.toString());
        }
        for (JsonElement e : fx.getAsJsonArray("nativeOom")) {
            JsonObject c = e.getAsJsonObject();
            String t = c.get("text").getAsString();
            assertEquals(c.get("expect").getAsBoolean(), CrashClassifier.isNativeOom(t, t), c.toString());
        }
        for (JsonElement e : fx.getAsJsonArray("modLoad")) {
            JsonObject c = e.getAsJsonObject();
            assertEquals(c.get("expect").getAsBoolean(),
                    CrashClassifier.isModLoad(c.get("combined").getAsString(), strOrNull(c, "failure"), strOrNull(c, "exception")),
                    c.toString());
        }
    }

    @Test
    void narratorMatchesTheSharedFixture() throws Exception {
        for (JsonElement e : sharedFixture().getAsJsonArray("narrator")) {
            JsonObject c = e.getAsJsonObject();
            CrashNarrator.Narrative n = CrashNarrator.narrate(c.getAsJsonObject("row").deepCopy(), new JsonArray());
            assertEquals(c.get("expectCause").getAsString(), n.likelyCause(), c.get("name").getAsString());
        }
    }
}
