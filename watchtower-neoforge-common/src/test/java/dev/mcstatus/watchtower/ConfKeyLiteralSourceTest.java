package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A watchtower.conf key name is spelled once, in {@link ConfKeys}. Any other main source in common or cli that
 * writes a key name as a whole string literal fails here.
 */
class ConfKeyLiteralSourceTest {

    /**
     * Allowed literals, each with the reason. Format {@code File.java|KEY}. Keep this short: a new entry needs a
     * reason that is not "it was easier".
     */
    private static final Set<String> ALLOWED = Set.of(
            // Empty on purpose: the scan found no offender in common or cli. DR_VIEWER_URL and HostAllowFilter.REFUSAL_BODY
            // are not names ConfKeys owns, so they never match. Add an entry only with a reason.
    );

    private static final Pattern STRING_LITERAL = Pattern.compile("\"((?:[^\"\\\n]|\\.)*)\"");

    @Test
    void noKeyLiteralsOutsideConfKeys() throws IOException {
        Set<String> names = new HashSet<>();
        for (ConfKey k : ConfKeys.ALL) {
            if (!k.pattern()) {
                names.add(k.name());
            }
        }
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        List<Path> files = new ArrayList<>();
        for (Path root : List.of(Path.of("src/main/java"), Path.of("../watchtower-cli/src/main/java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
            }
        }
        // R41: core ReportConfig names conf keys through ConfKeys too. SERVER_DIR, STATE_FILE and the other names
        // the builders inject at run time are not conf keys, so they are not in ConfKeys and never match here.
        Path reportConfig = Path.of("../watchtower-core/src/main/java/dev/mcstatus/watchtower/core/report/engine/ReportConfig.java");
        assertTrue(Files.isRegularFile(reportConfig), "core ReportConfig.java not found at " + reportConfig.toAbsolutePath());
        files.add(reportConfig);
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.equals("ConfKeys.java")) {
                continue;
            }
            scanned++;
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.stripLeading().startsWith("//") || line.stripLeading().startsWith("*")
                        || line.stripLeading().startsWith("/*")) {
                    continue;
                }
                Matcher m = STRING_LITERAL.matcher(line);
                while (m.find()) {
                    String lit = m.group(1);
                    if (names.contains(lit) && !ALLOWED.contains(name + "|" + lit)) {
                        offenders.add(name + ":" + (i + 1) + " \"" + lit + "\"");
                    }
                }
            }
        }
        assertTrue(scanned > 50, "source scan found too few files: " + scanned);
        assertTrue(offenders.isEmpty(), "conf key literals outside ConfKeys (" + offenders.size() + "): " + offenders);
    }
}
