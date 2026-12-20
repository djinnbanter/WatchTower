package dev.mcstatus.watchtower.core.collect.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KernelOomProbeTailTest {

    @TempDir
    Path temp;

    private Path numbered(String name, int lines, String firstLine) throws Exception {
        StringBuilder sb = new StringBuilder();
        if (firstLine != null) {
            sb.append(firstLine).append('\n');
        }
        for (int i = 0; i < lines; i++) {
            sb.append("kernel: line-").append(String.format("%08d", i)).append(" padding padding padding padding\n");
        }
        Path p = temp.resolve(name);
        Files.writeString(p, sb.toString(), StandardCharsets.UTF_8);
        return p;
    }

    @Test
    void bigFileReadsOnlyLast256KiB() throws Exception {
        Path p = numbered("kern.log", 90_000, "MARKER-FIRST-LINE");
        assertTrue(Files.size(p) > 3L * 1024 * 1024);
        List<String> lines = KernelOomProbe.readTail(p, 1_000_000);
        assertFalse(lines.contains("MARKER-FIRST-LINE"));
        assertTrue(lines.get(lines.size() - 1).contains("line-00089999"));
        long total = lines.stream().mapToLong(l -> l.getBytes(StandardCharsets.UTF_8).length + 1L).sum();
        assertTrue(total <= KernelOomProbe.TAIL_BYTES, "read " + total + " bytes");
    }

    @Test
    void smallFileReadWhole() throws Exception {
        Path p = numbered("small.log", 150, "FIRST");
        List<String> lines = KernelOomProbe.readTail(p, 500);
        assertEquals(151, lines.size());
        assertEquals("FIRST", lines.get(0));
    }

    @Test
    void partialFirstLineDropped() throws Exception {
        Path p = numbered("kern2.log", 90_000, null);
        List<String> lines = KernelOomProbe.readTail(p, 1_000_000);
        assertTrue(lines.get(0).startsWith("kernel: line-"), lines.get(0));
        assertTrue(lines.get(0).endsWith("padding"));
    }

    @Test
    void seekOnLineStartKeepsFirstLine() throws Exception {
        int n = 5000;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            String head = "k" + String.format("%08d", i);
            sb.append(head).append("x".repeat(63 - head.length())).append((char) 10);
        }
        Path p = temp.resolve("aligned.log");
        Files.writeString(p, sb.toString(), StandardCharsets.UTF_8);
        assertEquals(64L * n, Files.size(p));
        List<String> lines = KernelOomProbe.readTail(p, 1_000_000);
        assertEquals(KernelOomProbe.TAIL_BYTES / 64, lines.size());
        assertTrue(lines.get(0).startsWith("k" + String.format("%08d", n - KernelOomProbe.TAIL_BYTES / 64)), lines.get(0));
    }
}
