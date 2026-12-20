package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T8: insight and correlation cards carry their rulebook id, never the old snake id. The old names that are also
 * JSON keys ({@code sticky_lag}, {@code busy_hours}, {@code quiet_hours}) stay legal as keys, so they are only
 * banned as a card id (the first argument of {@code insight(...)} or {@code correlationCallout(...)}).
 */
class InsightIdRenameTest {

    /** Old ids that were never a JSON key: banned as any quoted literal in main sources. */
    private static final List<String> CARD_ONLY = List.of(
            "outlier_idle", "player_correlation", "outliers_up", "mspt_trend", "idle_lag_pattern",
            "sticky_sessions", "busy_hour_mspt", "disk_io_lag_align");

    /** Old ids that double as JSON keys: banned only where a card is built. */
    private static final List<String> ALSO_KEYS = List.of("sticky_lag", "busy_hours", "quiet_hours");

    private static final Pattern CARD_CALL = Pattern.compile("(?:insight|correlationCallout)[(]\\s*\"([^\"]+)\"");

    @Test
    void noOldInsightIdInMain() throws IOException {
        List<String> hits = new ArrayList<>();
        for (Path root : roots()) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                    String src = Files.readString(p, StandardCharsets.UTF_8);
                    for (String id : CARD_ONLY) {
                        if (src.contains("\"" + id + "\"")) {
                            hits.add(p.getFileName() + " names \"" + id + "\"");
                        }
                    }
                    Matcher m = CARD_CALL.matcher(src);
                    while (m.find()) {
                        if (ALSO_KEYS.contains(m.group(1))) {
                            hits.add(p.getFileName() + " builds a card with old id \"" + m.group(1) + "\"");
                        }
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), hits.toString());
    }

    private static List<Path> roots() {
        String core = "src/main/java";
        Path a = Path.of(core);
        Path b = Path.of("..", "watchtower-neoforge-common", "src", "main", "java");
        if (!Files.isDirectory(a)) {
            a = Path.of("watchtower-core", core);
            b = Path.of("watchtower-neoforge-common", "src", "main", "java");
        }
        assertTrue(Files.isDirectory(a), a.toAbsolutePath().toString());
        assertTrue(Files.isDirectory(b), b.toAbsolutePath().toString());
        return List.of(a, b);
    }
}
