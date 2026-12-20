package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** Ruling D9: bundles carry {@code "format": 1}; no format reads as 1; a higher format is refused. */
class BundleFormatTest {

    private static final String RULE = "{ \"file\": \"rules/issue/lag/mspt-high.yaml\", \"rule\": {"
            + " \"id\": \"issue.lag.mspt-high\", \"shows_on\": \"issues\","
            + " \"applies_to\": { \"minecraft\": [\"all versions\"], \"loader\": [\"all loaders\"] },"
            + " \"priority\": 50, \"when\": { \"fact\": \"mc.tps.overworld.mspt\", \"above\": 50 },"
            + " \"result\": { \"severity\": \"warning\" }, \"text\": { \"summary\": \"x\" } } }";

    private static String bundle(String formatField) {
        return "{ \"id\": \"b\", \"version\": \"1\"" + formatField + ", \"rules\": [" + RULE + "] }";
    }

    private static LoadResult load(String json) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return RulebookLoader.loadBundle(new ByteArrayInputStream(bo.toByteArray()), Source.OFFICIAL);
    }

    private static List<Diagnostic> errors(LoadResult r) {
        return r.diagnostics().stream().filter(d -> d.level() == Level.ERROR).toList();
    }

    @Test
    void writerWritesFormatOne() {
        JsonObject json = RulebookBundleWriter.json(
                new RulebookBundleWriter.Header("b", "1", null, null, null, null, null, null), List.of());
        assertTrue(json.has("format"), json.toString());
        assertEquals(1, json.get("format").getAsInt());
    }

    @Test
    void missingFormatReadsAsOne() throws IOException {
        LoadResult r = load(bundle(""));
        assertEquals(List.of(), errors(r));
        assertEquals(1, r.book().rules().size());
    }

    @Test
    void formatOneLoads() throws IOException {
        LoadResult r = load(bundle(", \"format\": 1"));
        assertEquals(List.of(), errors(r));
        assertEquals(1, r.book().rules().size());
    }

    @Test
    void refusesNewerFormat() throws IOException {
        LoadResult r = load(bundle(", \"format\": 2"));
        List<Diagnostic> errors = errors(r);
        assertEquals(1, errors.size(), r.diagnostics().toString());
        assertEquals("This rulebook needs a newer WatchTower.", errors.get(0).message());
        assertEquals(0, r.book().rules().size());
    }

    @Test
    void aBadFormatValueSaysSoInsteadOfNewer() throws IOException {
        for (String bad : new String[] {", \"format\": 0", ", \"format\": \"1\"", ", \"format\": 1.5", ", \"format\": -1",
                ", \"format\": true"}) {
            LoadResult r = load(bundle(bad));
            List<Diagnostic> errors = errors(r);
            assertEquals(1, errors.size(), bad + " " + r.diagnostics());
            assertEquals("'format' in the bundle must be a whole number, 1 or more.", errors.get(0).message(), bad);
            assertEquals(0, r.book().rules().size(), bad);
        }
    }

    @Test
    void aWholeNumberWrittenWithADecimalPointIsStillNewerNotBad() throws IOException {
        LoadResult r = load(bundle(", \"format\": 2.0"));
        assertEquals("This rulebook needs a newer WatchTower.", errors(r).get(0).message());
    }
}
