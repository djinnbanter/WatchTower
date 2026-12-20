package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Pins the parsed stack_frames and the crash group fingerprint for two real-shaped crash files, so a change
 * to the framework list or the frame reader shows up as a plain diff. Values in
 * {@code crash-frames/golden.json} were checked by hand: no library is named as the culprit.
 */
class CrashFramesGoldenTest {

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();

    @Test
    void framesAndFingerprintMatchGolden() throws Exception {
        JsonObject actual = new JsonObject();
        for (String name : List.of("create-npe.txt", "fml-alloyed-load.txt", "lambda-frames.txt")) {
            Path file = fixture(name);
            String text = Files.readString(file, StandardCharsets.UTF_8);
            CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
            JsonObject row = new JsonObject();
            parsed.applyTo(row);
            CrashClassifier.Classification c = CrashClassifier.classify(row);
            row.addProperty("failure_kind", c.failureKind());
            if (c.primaryModId() != null) {
                row.addProperty("primary_mod_id", c.primaryModId());
            }
            if (c.stallModId() != null) {
                row.addProperty("stall_mod_id", c.stallModId());
            }
            JsonObject one = new JsonObject();
            one.add("stack_frames", row.get("stack_frames"));
            one.addProperty("fingerprint", CrashFingerprintGrouper.fingerprintOf(row));
            actual.add(name, one);
        }
        JsonObject golden;
        try (InputStream in = getClass().getResourceAsStream("/crash-frames/golden.json")) {
            assertNotNull(in, "missing crash-frames/golden.json; actual was:\n" + PRETTY.toJson(actual));
            golden = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        assertEquals(PRETTY.toJson(golden), PRETTY.toJson(actual));
    }

    private static Path fixture(String name) {
        Path own = Path.of("src/test/resources/crash-frames").resolve(name).toAbsolutePath();
        if (Files.isRegularFile(own)) {
            return own;
        }
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p : new Path[] {
                cwd.resolve("samples/fixtures/crash-intelligence").resolve(name),
                cwd.resolve("../samples/fixtures/crash-intelligence").resolve(name),
                cwd.resolve("../../samples/fixtures/crash-intelligence").resolve(name)}) {
            if (Files.isRegularFile(p)) {
                return p.normalize();
            }
        }
        throw new IllegalStateException("missing fixture " + name);
    }
}
