package dev.mcstatus.watchtower.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The config package sits under the report package, so it must not import back from it. This locks the current state
 * (it passed the first time it ran). It may import the JDK, gson and tomlj, which ModConfigService and
 * TomlFormModel already use.
 */
class ConfigPackageDependencyTest {

    private static final List<String> BANNED = List.of(
            "dev.mcstatus.watchtower.core.report",
            "dev.mcstatus.watchtower.core.analyze",
            "dev.mcstatus.watchtower.core.collect",
            "dev.mcstatus.watchtower.core.ops");
    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]+)", Pattern.MULTILINE);

    static List<String> scan(String fileName, String source) {
        List<String> found = new ArrayList<>();
        Matcher m = IMPORT.matcher(source);
        while (m.find()) {
            String imported = m.group(1);
            for (String banned : BANNED) {
                if (imported.equals(banned) || imported.startsWith(banned + ".")) {
                    found.add(fileName + " imports " + imported);
                }
            }
        }
        for (String line : source.split("\\R")) {
            String t = line.strip();
            if (t.startsWith("import ") || t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")) {
                continue;
            }
            for (String banned : BANNED) {
                if (Pattern.compile("(?<![\\w.])" + Pattern.quote(banned) + "\\.").matcher(t).find()) {
                    found.add(fileName + " uses " + banned + " in code: " + t);
                }
            }
        }
        return found;
    }

    @Test
    void scanCatchesAnImportAndAFullName() {
        assertEquals(1, scan("X.java", "import dev.mcstatus.watchtower.core.report.engine.ReportConfig;\nclass X {}").size());
        assertEquals(1, scan("X.java", "class X { dev.mcstatus.watchtower.core.ops.Foo f; }").size());
        assertTrue(scan("X.java", "import java.util.Map;\nclass X {}").isEmpty());
    }

    @Test
    void configImportsNothingFromReport() throws IOException {
        Path dir = Path.of("src/main/java/dev/mcstatus/watchtower/core/config");
        assertTrue(Files.isDirectory(dir), "run from watchtower-core: " + dir.toAbsolutePath());
        List<String> found = new ArrayList<>();
        int files = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(f -> f.toString().endsWith(".java")).toList()) {
                files++;
                found.addAll(scan(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8)));
            }
        }
        assertTrue(files >= 6, "found too few files: " + files);
        assertTrue(found.isEmpty(), "core.config depends on report-side packages: " + found);
    }
}
