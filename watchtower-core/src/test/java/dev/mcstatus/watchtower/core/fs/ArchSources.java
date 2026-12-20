package dev.mcstatus.watchtower.core.fs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** R50 T4f: shared source walk for the two arch tests. Scans main code of core, common, cli and both mods. */
final class ArchSources {

    /** Module main source roots, relative to the repo root. */
    static final List<String> ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java",
            "mods/neoforge-1.21/src/main/java",
            "mods/neoforge-1.20/src/main/java");

    /**
     * One Java source: module-relative path (module folder, then path under its source root), blanked code, and the
     * raw text (for checks that need string literals, such as a {@code RandomAccessFile} mode).
     */
    record Source(String rel, String code, String raw) {
    }

    private ArchSources() {
    }

    /** The repo root, found by walking up from the working folder to {@code settings.gradle}. */
    static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("settings.gradle"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new AssertionError("no settings.gradle above " + Path.of("").toAbsolutePath());
    }

    static List<Source> all() throws IOException {
        Path repo = repoRoot();
        List<Source> out = new ArrayList<>();
        for (String root : ROOTS) {
            Path base = repo.resolve(root);
            assertTrue(Files.isDirectory(base), "source root missing: " + root + "; update ROOTS");
            List<Path> sources;
            try (Stream<Path> walk = Files.walk(base)) {
                sources = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            }
            String module = root.replace("/src/main/java", "");
            for (Path src : sources) {
                String rel = module + "/" + base.relativize(src).toString().replace('\\', '/');
                String raw = Files.readString(src, StandardCharsets.UTF_8);
                out.add(new Source(rel, codeOnly(raw), raw));
            }
        }
        assertTrue(out.size() > 500, "scanned " + out.size() + " source files; are the roots right?");
        return out;
    }

    static int lineOf(String code, int at) {
        int line = 1;
        for (int i = 0; i < at && i < code.length(); i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** Text of the call whose {@code (} is at {@code open}, up to the matching {@code )}. */
    static String callText(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return code.substring(open, i + 1);
            }
        }
        return code.substring(open);
    }

    /** The source with comments and string and char literals blanked; line breaks kept so line numbers hold. */
    static String codeOnly(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 2;
            } else if (c == '"' && src.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !src.startsWith("\"\"\"", i)) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 3;
                out.append("\"\"");
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < n && src.charAt(i) != c && src.charAt(i) != '\n') {
                    if (src.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i++;
                out.append(c).append(c);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
