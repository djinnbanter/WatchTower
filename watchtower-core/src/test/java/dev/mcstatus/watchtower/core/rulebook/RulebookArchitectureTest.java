package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The rulebook package must stay free of Minecraft, NeoForge and network code, and of disk access outside two files. */
class RulebookArchitectureTest {

    /** The only files that may use java.nio.file. R5 puts the file swap in core.update, not here. */
    static final Set<String> DISK_ALLOWED = Set.of("RulebookLoader.java", "RulebookSources.java");

    private static final List<String> BANNED_EVERYWHERE = List.of("net.minecraft", "net.neoforged", "java.net");
    private static final String DISK = "java.nio.file";
    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]+)", Pattern.MULTILINE);

    /** Violations in one source text. File is the bare file name. */
    static List<String> scan(String fileName, String source) {
        List<String> found = new ArrayList<>();
        Matcher m = IMPORT.matcher(source);
        while (m.find()) {
            String imported = m.group(1);
            for (String banned : BANNED_EVERYWHERE) {
                if (startsWithPackage(imported, banned)) {
                    found.add(fileName + " imports " + imported);
                }
            }
            if (startsWithPackage(imported, DISK) && !DISK_ALLOWED.contains(fileName)) {
                found.add(fileName + " imports " + imported + " but only " + DISK_ALLOWED + " may use disk");
            }
        }
        // A full name written in code with no import is the same breach.
        for (String line : source.split("\\R")) {
            String t = line.strip();
            if (t.startsWith("import ") || t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")) {
                continue;
            }
            for (String banned : BANNED_EVERYWHERE) {
                if (Pattern.compile("(?<![\\w.])" + Pattern.quote(banned) + "\\.").matcher(t).find()) {
                    found.add(fileName + " uses " + banned + " in code: " + t);
                }
            }
            if (!DISK_ALLOWED.contains(fileName)
                    && Pattern.compile("(?<![\\w.])" + Pattern.quote(DISK) + "\\.").matcher(t).find()) {
                found.add(fileName + " uses " + DISK + " in code: " + t);
            }
        }
        return found;
    }

    private static boolean startsWithPackage(String name, String pkg) {
        return name.equals(pkg) || name.startsWith(pkg + ".");
    }

    static Path sourceDir() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path c = p.resolve("src/main/java/dev/mcstatus/watchtower/core/rulebook");
            if (Files.isDirectory(c)) {
                return c;
            }
            c = p.resolve("watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook");
            if (Files.isDirectory(c)) {
                return c;
            }
        }
        fail("rulebook source folder not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    @Test
    void scanBitesOnForbiddenImports() {
        assertEquals(1, scan("Bad.java", "package x;\nimport java.net.URL;\nclass Bad {}\n").size());
        assertEquals(1, scan("Bad.java", "import net.minecraft.world.level.Level;\n").size());
        assertEquals(1, scan("Bad.java", "import net.neoforged.fml.ModList;\n").size());
        assertEquals(1, scan("Bad.java", "import static java.net.http.HttpClient.newHttpClient;\n").size());
        assertEquals(1, scan("Other.java", "import java.nio.file.Files;\n").size());
    }

    @Test
    void scanBitesOnFullNamesWithoutImport() {
        assertEquals(1, scan("Bad.java", "class B { Object o = new java.net.URL(\"x\"); }").size());
        assertEquals(1, scan("Bad.java", "class B { void f(Object p) { java.nio.file.Files.list(p); } }").size());
        assertEquals(List.of(), scan("RulebookLoader.java", "class B { void f(Object p) { java.nio.file.Files.list(p); } }"));
    }

    @Test
    void scanAllowsTheTwoDiskFilesAndOrdinaryImports() {
        assertEquals(List.of(), scan("RulebookLoader.java", "import java.nio.file.Files;\n"));
        assertEquals(List.of(), scan("RulebookSources.java", "import java.nio.file.Path;\n"));
        assertEquals(List.of(), scan("Ok.java", "import java.util.List;\nimport java.nio.charset.StandardCharsets;\n"));
        // java.network.x is not java.net
        assertEquals(List.of(), scan("Ok.java", "import java.networkish.Thing;\n"));
    }

    @Test
    void exceptionListIsExactlyTwoFiles() {
        assertEquals(Set.of("RulebookLoader.java", "RulebookSources.java"), DISK_ALLOWED);
    }

    @Test
    void noRulebookClassBreaksTheRules() throws IOException {
        Path dir = sourceDir();
        List<String> violations = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(x -> x.getFileName().toString().endsWith(".java")).sorted().toList()) {
                scanned++;
                violations.addAll(scan(f.getFileName().toString(), Files.readString(f, StandardCharsets.UTF_8)));
            }
        }
        assertTrue(scanned > 0, "scanned no files in " + dir);
        assertEquals(List.of(), violations);
    }
}
