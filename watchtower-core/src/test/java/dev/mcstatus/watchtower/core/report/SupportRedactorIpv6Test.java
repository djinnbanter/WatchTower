package dev.mcstatus.watchtower.core.report;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R38 Task 4. Named apart because the package-private class {@code SupportRedactorTest} already lives inside
 * {@code SupportBundleBuilderTest.java}, and a second top-level class of that name will not compile.
 */
class SupportRedactorIpv6Test {

    @Test
    void methodRefUnchanged() {
        for (String text : new String[] {
                "x String::valueOf y", "call Cafe::add now", "call Foo2::bar now", "a::b", "::",
                "list.forEach(Foo::bar)", "at Foo$Bar.lambda$run$0(Foo.java:12) via Baz::run"}) {
            assertEquals(text, SupportRedactor.redactLine(text), text);
        }
    }

    @Test
    void compressedStillRedacted() {
        assertEquals("peer [IP_REDACTED] ok", SupportRedactor.redactLine("peer 2001:db8::1 ok"));
        assertEquals("peer [IP_REDACTED] ok", SupportRedactor.redactLine("peer fe80::1 ok"));
        assertEquals("peer [IP_REDACTED]", SupportRedactor.redactLine("peer fe80::1ff:fe23:4567:890a"));
        assertEquals("[IP_REDACTED]", SupportRedactor.redactLine("2001:db8::"));
    }

    @Test
    void gluedLabelIpv6IsRedactedAndTheLabelStays() {
        // RC A8 (tidy-up L319): a word and ":" glued to the address used to hide it from the redactor.
        assertEquals("IP:[IP_REDACTED]", SupportRedactor.redactLine("IP:2001:db8::1"));
        assertEquals("peer addr:[IP_REDACTED] ok", SupportRedactor.redactLine("peer addr:fe80::1 ok"));
        assertEquals("[IP:[IP_REDACTED]]", SupportRedactor.redactLine("[IP:2001:db8::1]"));
        assertEquals("from ip:[IP_REDACTED]", SupportRedactor.redactLine("from ip:2001:0db8:0000:0000:0000:ff00:0042:8329"));
        assertEquals("remote=host:[IP_REDACTED]", SupportRedactor.redactLine("remote=host:::1"));
    }

    @Test
    void gluedLabelLeavesJavaPathsAlone() {
        for (String text : new String[] {
                "label:Cafe::add", "x:Foo::bar", "Thread:main::run", "key:a::b", "at:String::valueOf",
                "java.lang:type=Memory", "time:12:30:45"}) {
            assertEquals(text, SupportRedactor.redactLine(text), text);
        }
    }

    @Test
    void loopbackStillRedacted() {
        assertEquals("peer [IP_REDACTED] connected", SupportRedactor.redactLine("peer ::1 connected"));
    }

    @Test
    void corpusLeavesJavaAlone() throws IOException {
        Pattern pair = Pattern.compile("[A-Za-z_]\\w*::[A-Za-z_]\\w*");
        Path root = Path.of("../samples");
        assertTrue(Files.isDirectory(root), "samples folder not found from " + Path.of("").toAbsolutePath());
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(p -> p.toString().endsWith(".log") || p.toString().endsWith(".txt")).toList();
        }
        int checked = 0;
        List<String> bad = new ArrayList<>();
        for (Path file : files) {
            for (String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                if (!line.contains("::")) {
                    continue;
                }
                checked++;
                String out = SupportRedactor.redactLine(line);
                if (out.equals(line)) {
                    continue;
                }
                int pre = 0;
                while (pre < line.length() && pre < out.length() && line.charAt(pre) == out.charAt(pre)) {
                    pre++;
                }
                int suf = 0;
                while (suf < line.length() - pre && suf < out.length() - pre
                        && line.charAt(line.length() - 1 - suf) == out.charAt(out.length() - 1 - suf)) {
                    suf++;
                }
                String removed = line.substring(pre, line.length() - suf);
                if (!removed.chars().anyMatch(Character::isDigit)) {
                    bad.add(file.getFileName() + " removed text without a digit [" + removed + "]: " + line);
                }
                Matcher m = pair.matcher(line);
                while (m.find()) {
                    if (!out.contains(m.group())) {
                        bad.add(file.getFileName() + " lost " + m.group() + ": " + line);
                    }
                }
            }
        }
        assertFalse(files.isEmpty());
        assertTrue(checked > 0);
        assertTrue(bad.isEmpty(), "checked " + checked + " lines; " + bad);
    }
}
