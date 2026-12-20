package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.rulebook.VersionCompare.Result;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionCompareTest {

    private static final String[] FILES = {"pairs.tsv", "all-pairs.tsv", "pairs-26x.tsv"};

    static Path versionsDir() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && cur != null; i++) {
            Path c = cur.resolve("samples/rulebook-conformance/versions");
            if (Files.isRegularFile(c.resolve("pairs.tsv"))) {
                return c;
            }
            cur = cur.getParent();
        }
        throw new IllegalStateException("samples/rulebook-conformance/versions not found from "
                + Path.of("").toAbsolutePath());
    }

    private static Result parseExpected(String word) {
        return switch (word) {
            case "less" -> Result.LESS;
            case "equal" -> Result.EQUAL;
            case "greater" -> Result.GREATER;
            case "incomparable" -> Result.INCOMPARABLE;
            default -> throw new IllegalArgumentException("bad expected word: " + word);
        };
    }

    private static List<String[]> rows(String file) throws IOException {
        List<String[]> out = new ArrayList<>();
        for (String l : Files.readAllLines(versionsDir().resolve(file), StandardCharsets.UTF_8)) {
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            String[] p = l.split("\t", -1);
            assertEquals(3, p.length, file + ": bad row " + l);
            out.add(p);
        }
        return out;
    }

    @TestFactory
    Stream<DynamicTest> tableRows() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String f : FILES) {
            for (String[] p : rows(f)) {
                Result expected = parseExpected(p[2]);
                tests.add(DynamicTest.dynamicTest(f + ": " + p[0] + " vs " + p[1],
                        () -> assertEquals(expected, VersionCompare.compare(p[0], p[1]))));
            }
        }
        return tests.stream();
    }

    @Test
    void tablesHoldAtLeast2247Cases() throws IOException {
        int n = 0;
        for (String f : FILES) {
            n += rows(f).size();
        }
        assertTrue(n >= 2247, "cases: " + n);
        assertEquals(65, rows("pairs.tsv").size());
        assertEquals(2182, rows("all-pairs.tsv").size());
    }

    @Test
    void leadingVIsIgnored() {
        assertEquals(Result.EQUAL, VersionCompare.compare("v1.2.0", "1.2.0"));
        assertEquals(Result.EQUAL, VersionCompare.compare("  V1.2.0 ", "1.2.0"));
    }

    @Test
    void preReleaseLadder() {
        assertEquals(Result.LESS, VersionCompare.compare("1.0.0-beta", "1.0.0-rc.1"));
        assertEquals(Result.LESS, VersionCompare.compare("1.0.0-rc.1", "1.0.0"));
        assertEquals(Result.EQUAL, VersionCompare.compare("1.0.0", "1.0.0+build"));
        assertEquals(Result.GREATER, VersionCompare.compare("1.0.0+build", "1.0.0-rc.1"));
    }

    @Test
    void differentMcLinesAreIncomparable() {
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare("0.5.1+mc1.21.1", "0.5.1+mc1.20.1"));
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare("26.1", "1.21.1"));
        assertEquals(Result.GREATER, VersionCompare.compare("26.1.2", "26.1"));
    }

    @Test
    void truncatedCrashReportStringIsIncomparable() {
        String cut = "1.21.1-NeoForge-5.1.";
        assertEquals(20, cut.length());
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare(cut, "1.21.1-NeoForge-5.1.6"));
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare("1.21.1-NeoForge-5.1.6", cut));
    }

    @Test
    void neverThrows() {
        String[] odd = {null, "", " ", "\t", "v", "+", "-", ".", "mc", "99999999999999999999999.1",
                "1." + "9".repeat(40), "\u0000", "1.0.0-" + "a".repeat(5000), "((((", "😀", "1+".repeat(300)};
        for (String a : odd) {
            for (String b : odd) {
                assertEquals(Result.INCOMPARABLE, VersionCompare.compare(a, b), a + " / " + b);
            }
            Result r = VersionCompare.compare(a, "1.0.0");
            assertEquals(Result.INCOMPARABLE, r);
            VersionCompare.compare("1.0.0", a);
        }
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare(null, null));
        assertEquals(Result.INCOMPARABLE, VersionCompare.compare("", ""));
    }

    @Test
    void sourceStaysPure() throws IOException {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/core/rulebook/VersionCompare.java");
        if (!Files.isRegularFile(src)) {
            return;
        }
        String text = Files.readString(src, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        for (String bad : new String[] {"java.nio.file", "java.net", "net.minecraft", "net.neoforged"}) {
            assertTrue(!text.contains("import " + bad), bad);
        }
    }
}
