package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every manifest case through today's code and compares with the frozen answer.
 * The rulebook port must keep all of these equal. {@code recorded_at_commit} is ignored.
 */
class RulebookGoldenTest {

    private static TimeZone oldZone;
    private static Locale oldLocale;

    @BeforeAll
    static void pinEnvironment() {
        oldZone = TimeZone.getDefault();
        oldLocale = Locale.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        Locale.setDefault(Locale.US);
    }

    @AfterAll
    static void restoreEnvironment() {
        TimeZone.setDefault(oldZone);
        Locale.setDefault(oldLocale);
    }

    @TestFactory
    Stream<DynamicTest> everyManifestCaseMatchesItsFrozenAnswer() throws Exception {
        Path fixtures = RulebookGoldenRecorder.fixturesRoot();
        Path expectedDir = RulebookGoldenRecorder.expectedDir();
        List<RulebookGoldenRecorder.GoldenCase> cases = RulebookGoldenRecorder.loadManifest(fixtures);
        return cases.stream().map(c -> DynamicTest.dynamicTest(c.id(), () -> check(fixtures, expectedDir, c)));
    }

    private static void check(Path fixtures, Path expectedDir, RulebookGoldenRecorder.GoldenCase c) throws Exception {
        Path file = expectedDir.resolve(c.id() + ".json");
        assertTrue(Files.isRegularFile(file), "missing expected file for case " + c.id() + ": " + file);
        JsonObject expected = JsonParser.parseString(
                Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        expected.remove("recorded_at_commit");

        JsonObject answer = RulebookGoldenRecorder.produce(fixtures, c);
        JsonObject actual = RulebookGoldenRecorder.envelope(c, answer, RulebookGoldenRecorder.stagingOf(fixtures, c));
        actual.remove("recorded_at_commit");

        String expectedText = GoldenNormaliser.normalise(expected, c.masks());
        String actualText = GoldenNormaliser.normalise(actual, c.masks());
        JsonElement e = JsonParser.parseString(expectedText);
        JsonElement a = JsonParser.parseString(actualText);
        if (!GoldenNormaliser.sameWithin(e, a, 1e-9)) {
            assertEquals(expectedText, actualText, "case " + c.id() + " no longer matches its golden answer");
        }
    }
}
