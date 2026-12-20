package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T6: classes on the scan path run a regex per log line, per crash line or per sample. A pattern there is
 * compiled once, in a {@code static final} field or a {@code static} block, never inside a method body. The list is
 * by simple file name, so a move into another package keeps the check.
 */
class HotRegexArchTest {

    /** Hot classes from the T1 inventory (docs/dev/core-packages.md, ledger R53). */
    static final Set<String> HOT = Set.of(
            "LogScanner", "LogLagLines", "LogPatterns", "SilentFailSignatures", "StartupPhaseMarkers",
            "JoinRejectionSignatures", "ChunkyLogSupport", "PregenLogSupport",
            "HostEventScanner", "StartupProfileScanner", "ModLogAnalyzer", "FmlIssueParser", "RconTpsParser",
            "CollectSupport", "OpsLogTailScanner", "PreCrashContextBuilder", "CrashClassifier",
            "TechModLogClassifier", "PlayerTokens", "DrCrashLoopAnalyzer");

    /**
     * Compiles that depend on runtime text and cannot be a constant. Each runs once per load, per instance or per
     * crash, never per log line. Key: simple file name; value: text that must appear in the compile's own statement.
     */
    private static final Map<String, String> RUNTIME_PATTERNS = Map.of(
            "LogLagLines", "p[2]",                          // an owner-written regex entry, parsed once per limits load
            "PlayerTokens", "flags",                         // built once per instance from the player names
            "CrashClassifier", "Pattern.quote(req.group");  // one crash's own mod name

    private static final Pattern COMPILE = Pattern.compile("\\bPattern\\s*\\.\\s*compile\\s*\\(");
    private static final Pattern STATIC = Pattern.compile("\\bstatic\\b");
    private static final Pattern FINAL = Pattern.compile("\\bfinal\\b");
    private static final Pattern ENDS_STATIC = Pattern.compile("\\bstatic\\s*$");

    static List<String> scan(String rel, String code) {
        List<String> hits = new ArrayList<>();
        String file = rel.substring(rel.lastIndexOf('/') + 1);
        if (!file.endsWith(".java") || !HOT.contains(file.substring(0, file.length() - 5))) {
            return hits;
        }
        Matcher m = COMPILE.matcher(code);
        while (m.find()) {
            if (!compiledOnce(code, m.start()) && !runtime(file, code, m.start())) {
                hits.add(rel + ":" + ArchSources.lineOf(code, m.start()) + " Pattern.compile in a method body");
            }
        }
        return hits;
    }

    private static boolean runtime(String file, String code, int at) {
        String marker = RUNTIME_PATTERNS.get(file.substring(0, file.length() - 5));
        if (marker == null) {
            return false;
        }
        int end = code.indexOf(';', at);
        return end > 0 && code.substring(at, end).contains(marker);
    }

    /** True when the compile sits in a {@code static final} field initializer or a {@code static} block. */
    private static boolean compiledOnce(String code, int at) {
        int start = -1;
        for (int i = at - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ';' || c == '{' || c == '}') {
                start = i;
                break;
            }
        }
        String statement = code.substring(start + 1, at);
        if (STATIC.matcher(statement).find() && FINAL.matcher(statement).find()) {
            return true;
        }
        return start >= 0 && code.charAt(start) == '{' && ENDS_STATIC.matcher(code.substring(0, start)).find();
    }

    @Test
    void hotClassesCompileOncePerClass() throws IOException {
        List<String> found = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (ArchSources.Source s : ArchSources.all()) {
            String file = s.rel().substring(s.rel().lastIndexOf('/') + 1);
            if (HOT.contains(file.replace(".java", ""))) {
                seen.add(file);
            }
            found.addAll(scan(s.rel(), s.code()));
        }
        assertEquals(HOT.size(), seen.size(), "every hot class must exist (renamed? update HOT): " + seen);
        assertTrue(found.isEmpty(), "hoist to a static final Pattern:\n  " + String.join("\n  ", found));
    }

    @Test
    void scanBites() {
        String f = "watchtower-core/dev/x/LogScanner.java";
        assertEquals(1, scan(f, "class A { void m(String s) { Pattern p = Pattern.compile(s); } }").size());
        assertEquals(0, scan(f, "class A { private static final Pattern P = Pattern.compile(\"a\"); }").size());
        assertEquals(0, scan(f, "class A { static final List<Pattern> L = List.of(\n Pattern.compile(\"a\"),\n"
                + " Pattern.compile(\"b\")); }").size());
        assertEquals(0, scan(f, "class A { static { P = Pattern.compile(\"a\"); } }").size());
        assertEquals(0, scan("watchtower-core/dev/x/LogLagLines.java",
                "class A { void m(String[] p) { Pattern.compile(p[2], 2); } }").size());
        assertEquals(1, scan("watchtower-core/dev/x/LogLagLines.java",
                "class A { void m(String[] p) { Pattern.compile(p[1], 2); } }").size());
        assertEquals(0, scan("watchtower-core/dev/x/Other.java",
                "class A { void m(String s) { Pattern.compile(s); } }").size());
    }
}
