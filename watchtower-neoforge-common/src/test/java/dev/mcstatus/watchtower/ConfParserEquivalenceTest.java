package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The old reader (a frozen copy of the removed WatchtowerConfWriter.readMap, kept below as {@code oldReadMap}) against the new one
 * ({@link WatchtowerConf#present()}) on every real watchtower.conf in the repository, then on synthetic cases for
 * each parse rule the sprint changes on purpose (ledger ruling D3).
 */
class ConfParserEquivalenceTest {

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("mods/neoforge-1.21"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("repo root not found from " + Path.of("").toAbsolutePath());
        }
        return p;
    }

    /** The confs git tracks. A clean checkout has exactly these, so they are named by path and must all exist. */
    private static final List<String> TRACKED = List.of(
            "mods/neoforge-1.21/bundle/watchtower.conf",
            "tools/watchtower.conf.example");

    /**
     * The tracked confs by exact path, then every gitignored conf that happens to be present: tools/watchtower.conf and
     * mods/neoforge-1.21/run/** (the maintainer's test servers; absent in a clean checkout).
     */
    private static List<Path> corpus() throws IOException {
        Path root = repoRoot();
        List<Path> files = new ArrayList<>();
        for (String rel : TRACKED) {
            Path p = root.resolve(rel);
            if (rel.startsWith("tools/") && !Files.isRegularFile(p)) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "tools/ is not in this tree");
            }
            assertTrue(Files.isRegularFile(p), "tracked conf missing: " + rel);
            files.add(p);
        }
        int tracked = files.size();
        Path local = root.resolve("tools/watchtower.conf");
        if (Files.isRegularFile(local)) {
            files.add(local);
        }
        Path run = root.resolve("mods/neoforge-1.21/run");
        if (Files.isDirectory(run)) {
            try (Stream<Path> s = Files.walk(run)) {
                s.filter(p -> p.getFileName().toString().equals("watchtower.conf") && Files.isRegularFile(p))
                        .sorted().forEach(files::add);
            }
        }
        System.out.println("ConfParserEquivalenceTest corpus: " + files.size() + " files (" + tracked
                + " tracked, " + (files.size() - tracked) + " gitignored)");
        return files;
    }

    @Test
    void everyRealConfSame() throws IOException {
        List<Path> files = corpus();
        assertTrue(files.size() >= TRACKED.size(), "the tracked confs must always be in the corpus");
        for (int i = 0; i < TRACKED.size(); i++) {
            assertTrue(files.get(i).toString().replace('\\', '/').endsWith(TRACKED.get(i)), "tracked conf " + i);
        }
        for (Path f : files) {
            Map<String, String> old = oldReadMap(f);
            Map<String, String> now = WatchtowerConf.read(f).present();
            assertEquals(old, now, "old readMap and new present() differ on " + f);
            assertFalse(old.isEmpty(), f + " read as empty");
            assertTrue(WatchtowerConf.read(f).ignoredLines().stream().noneMatch(l -> l.matches("^[A-Z_][A-Z0-9_]*=.*")),
                    f + " has a KEY=VALUE line the new parser dropped");
        }
    }

    @Test
    void realConfsHaveNoLineTheNewRulesTreatDifferently() throws IOException {
        for (Path f : corpus()) {
            String text = Files.readString(f, StandardCharsets.UTF_8);
            assertFalse(text.startsWith("\uFEFF"), f + " has a BOM");
            for (String line : text.split("\r\n|\n|\r")) {
                String s = line.strip();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                assertTrue(s.matches("^[A-Z][A-Z0-9_]*=.*"), f + ": " + s);
                String value = s.substring(s.indexOf('=') + 1).strip();
                assertFalse(value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'")), f + " has a quoted value: " + s);
            }
        }
    }

    /** Frozen copy of the reader that WatchtowerConfWriter.readMap was before R41. It is the oracle for this test. */
    private static Map<String, String> oldReadMap(Path conf) throws IOException {
        Map<String, String> map = new java.util.HashMap<>();
        if (!Files.isRegularFile(conf)) {
            return map;
        }
        java.util.regex.Pattern keyValue = java.util.regex.Pattern.compile("^([A-Z_][A-Z0-9_]*)=(.*)$");
        for (String line : Files.readAllLines(conf, StandardCharsets.UTF_8)) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            java.util.regex.Matcher m = keyValue.matcher(line);
            if (m.matches()) {
                map.put(m.group(1), m.group(2).strip());
            }
        }
        return map;
    }

    private static Map<String, String> oldRead(Path dir, String text) throws IOException {
        Path f = dir.resolve("old.conf");
        Files.writeString(f, text, StandardCharsets.UTF_8);
        return oldReadMap(f);
    }

    @Test
    void ordinaryHandEditedConfReadsTheSame(@TempDir Path dir) throws IOException {
        String text = "# comment\r\n\r\nLOOKBACK_HOURS=12\r\nJAVA_PATTERN=forge|fabric#x\r\n  INDENTED=1  \r\nEMPTY=\r\nURL=http://h/a=b\r\n";
        assertEquals(oldRead(dir, text), WatchtowerConf.parse(text).present());
    }

    // ---- The five parse-rule changes of ruling D3 (old -> new) ----

    @Test
    void d3QuotedValueLosesItsQuotes(@TempDir Path dir) throws IOException {
        String text = "DASHBOARD_ALLOWED_HOSTS=\"a.example,b.example\"\n";
        assertEquals("\"a.example,b.example\"", oldRead(dir, text).get("DASHBOARD_ALLOWED_HOSTS"));
        assertEquals("a.example,b.example", WatchtowerConf.parse(text).present().get("DASHBOARD_ALLOWED_HOSTS"));
    }

    @Test
    void d3SpacedEqualsIsNowRead(@TempDir Path dir) throws IOException {
        String text = "LOOKBACK_HOURS = 12\n";
        assertFalse(oldRead(dir, text).containsKey("LOOKBACK_HOURS"));
        assertEquals("12", WatchtowerConf.parse(text).present().get("LOOKBACK_HOURS"));
    }

    @Test
    void d3BomOnFirstLineIsNowStripped(@TempDir Path dir) throws IOException {
        String text = "\uFEFFLOOKBACK_HOURS=12\nMARK=a\n";
        assertFalse(oldRead(dir, text).containsKey("LOOKBACK_HOURS"));
        assertEquals("12", WatchtowerConf.parse(text).present().get("LOOKBACK_HOURS"));
        assertEquals(oldRead(dir, text).get("MARK"), WatchtowerConf.parse(text).present().get("MARK"));
    }

    @Test
    void d3LeadingUnderscoreKeyIsNowDropped(@TempDir Path dir) throws IOException {
        String text = "_FOO=1\nFOO=2\n";
        assertEquals("1", oldRead(dir, text).get("_FOO"));
        assertFalse(WatchtowerConf.parse(text).present().containsKey("_FOO"));
        assertEquals("2", WatchtowerConf.parse(text).present().get("FOO"));
    }

    @Test
    void d3RepeatedKeyAlreadyLastWinsInReadMapAndNowEverywhere(@TempDir Path dir) throws IOException {
        // readMap was always last-wins; only IntelligencePackUpdate.readUrl took the first line.
        String text = "INTEL_PACK_URL=http://a\nINTEL_PACK_URL=http://b\n";
        assertEquals("http://b", oldRead(dir, text).get("INTEL_PACK_URL"));
        assertEquals("http://b", WatchtowerConf.parse(text).present().get("INTEL_PACK_URL"));
    }

    @Test
    void badUtf8UsedToThrowAndNowReads(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("bad.conf");
        Files.write(f, new byte[]{'A', '=', '1', '\n', 'B', '=', (byte) 0xC3, (byte) 0x28, '\n', 'C', '=', '3', '\n'});
        boolean threw = false;
        try {
            oldReadMap(f);
        } catch (IOException e) {
            threw = true;
        }
        assertTrue(threw, "readMap throws on bad UTF-8 (documents the old behaviour)");
        Map<String, String> now = WatchtowerConf.read(f).present();
        assertEquals("1", now.get("A"));
        assertEquals("3", now.get("C"));
    }
}
