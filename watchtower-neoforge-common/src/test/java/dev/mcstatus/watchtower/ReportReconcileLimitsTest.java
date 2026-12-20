package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RC A6 L343. The report reconcile merges a report into the ops cache with the limits the server runs on, so a
 * limit set in watchtower.conf reaches it. The CLI and the mod call it the same way: both pass their live
 * resolver, neither uses the overload that reads the built-in book alone.
 */
class ReportReconcileLimitsTest {

    private static final Pattern CALL = Pattern.compile("OpsCacheWriter\\.reconcileFromFacts\\(");

    @Test
    void theCliReconcilePassesItsLiveLimits() throws IOException {
        String call = onlyCall("watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DrCliMain.java");
        assertTrue(call.endsWith(",runtime.findings().limitResolver())"), call);
    }

    @Test
    void theModReconcilePassesItsLiveLimits() throws IOException {
        String call = onlyCall(
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/InitialDiscoveryRunner.java");
        assertTrue(call.endsWith(",RulebookRuntime.limits())"), call);
    }

    /** The one reconcile call in the file, whitespace removed, from the method name to its closing bracket. */
    private static String onlyCall(String rel) throws IOException {
        String text = Files.readString(root().resolve(rel), StandardCharsets.UTF_8).replaceAll("\\s+", "");
        Matcher m = CALL.matcher(text);
        int count = 0;
        String call = null;
        while (m.find()) {
            count++;
            int depth = 0;
            int i = m.end() - 1;
            for (; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '(') {
                    depth++;
                } else if (c == ')' && --depth == 0) {
                    break;
                }
            }
            call = text.substring(m.start(), i + 1);
        }
        assertEquals(1, count, rel + " should call OpsCacheWriter.reconcileFromFacts once");
        return call;
    }

    private static Path root() {
        for (String candidate : new String[] {"..", "."}) {
            Path p = Path.of(candidate).toAbsolutePath().normalize();
            if (Files.isDirectory(p.resolve("watchtower-core/src/main/java"))) {
                return p;
            }
        }
        throw new AssertionError("repo root not found from " + Path.of("").toAbsolutePath());
    }
}
