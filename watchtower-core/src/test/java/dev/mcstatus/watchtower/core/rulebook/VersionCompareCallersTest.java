package dev.mcstatus.watchtower.core.rulebook;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T2: the six version comparators from the T1 inventory (section 6). Each one must hand its
 * ordering to {@code VersionCompare} (R13 D12, D13). Today none does.
 *
 * <p>Row 31 {@code ModIssueAdvisor.compareVersions}, row 32 {@code crashClassifier.js compareVersions},
 * row 33 {@code ModVersionRange.ComparableVersion}, row 34 {@code ModrinthLookupService.compareDotted}
 * (used by {@code compareMcTaggedVersions}), row 35 {@code ReleaseVersionChecker.compareWatchtowerVersions},
 * row 36 the Desk {@code cmpVersion}.
 */
class VersionCompareCallersTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String MOD_ISSUE_ADVISOR = CORE + "analyze/ModIssueAdvisor.java";
    private static final String MOD_VERSION_RANGE = CORE + "collect/ModVersionRange.java";
    private static final String MODRINTH = CORE + "collect/mods/ModrinthLookupService.java";
    private static final String RELEASE_CHECKER = CORE + "update/ReleaseVersionChecker.java";
    private static final String DR_CLASSIFIER = "web/dr-viewer/analyze/crashClassifier.js";
    private static final String DESK_FIX_PLAN = "web/dashboard-archive-2026-12/src/features/crashes/fix-plan.ts";
    /** The crash fix plan moved to the server (R64): this is where the in_range verdict is read now. */
    private static final String SERVER_FIX_PLAN = CORE + "analyze/CrashFixPlan.java";

    /** A real call into the shared comparator, not a mention of its name. */
    private static final Pattern DELEGATES = Pattern.compile("\\bVersionCompare\\s*\\.\\s*compare\\s*\\(");

    private static final Set<String> JAVA_COMPARATORS = Set.of(
            "compareVersions", "compareWatchtowerVersions", "compareNumericVersions",
            "compareMcTaggedVersions", "compareDotted");

    /** Rows 31 to 35: the Java comparators and the JS twin. Fixed in T15. */
    @Test
    void noOtherComparatorJavaAndDr() throws IOException {
        List<String> notDelegating = new ArrayList<>();
        Path root = root();

        requireDelegation(notDelegating, body(read(root, MOD_ISSUE_ADVISOR), "int\\s+compareVersions\\s*\\("),
                "row 31 ModIssueAdvisor.compareVersions");
        requireDelegation(notDelegating, body(read(root, DR_CLASSIFIER), "function\\s+compareVersions\\s*\\("),
                "row 32 crashClassifier.js compareVersions");
        requireDelegation(notDelegating, body(read(root, MOD_VERSION_RANGE), "class\\s+ComparableVersion\\b"),
                "row 33 ModVersionRange.ComparableVersion");
        requireDelegation(notDelegating, body(read(root, MODRINTH), "int\\s+compareDotted\\s*\\("),
                "row 34 ModrinthLookupService.compareDotted");
        requireDelegation(notDelegating, body(read(root, RELEASE_CHECKER), "int\\s+compareWatchtowerVersions\\s*\\("),
                "row 35 ReleaseVersionChecker.compareWatchtowerVersions");

        assertEquals(List.of(), notDelegating, "comparators that still order versions themselves");
    }

    /** Rows 31 to 35 plus a scan for a seventh anywhere in main Java, dr-viewer and the Desk. */
    @Test
    void noOtherComparator() throws IOException {
        noOtherComparatorJavaAndDr();
        deskComparatorDelegates();
        assertEquals(List.of(), unlistedComparators(root()), "a version comparator the inventory does not list");
    }

    /**
     * Row 36, the Desk comparator. Q6 (a): the server sends the in-range answer, so the Desk has no comparator
     * at all (a delegation is impossible from TypeScript). Fixed in T16. Since R64 the fix plan is built by
     * {@code CrashFixPlan} on the server, which reads the verdict and orders no versions itself; the Desk file
     * only reads {@code fix_plan}.
     */
    @Test
    void deskComparatorDelegates() throws IOException {
        // The Desk fix-plan file only exists in the archived dashboard (v3 has none: the plan is server-made).
        // The public export has no archive, so the Desk half is checked only where the archive is present.
        if (Files.isRegularFile(root().resolve(DESK_FIX_PLAN))) {
            String desk = read(root(), DESK_FIX_PLAN);
            assertEquals(List.of(), List.of("cmpVersion", "versionParts", "versionSatisfiesRange").stream()
                    .filter(desk::contains).toList(), "row 36: the Desk still orders versions itself");
            assertTrue(!Pattern.compile("split\\(/\\[\\^0-9\\]").matcher(desk).find()
                    && !desk.contains("parseInt("), "row 36: the Desk still parses version digits");
        }
        String server = read(root(), SERVER_FIX_PLAN);
        assertTrue(server.contains("in_range"), "row 36: the server plan must read the in_range verdict");
        assertEquals(List.of(), List.of("cmpVersion", "versionParts", "versionSatisfiesRange", "VersionCompare").stream()
                .filter(server::contains).toList(), "row 36: the server plan must not order versions itself");
        assertTrue(!server.contains("parseInt(") && !Pattern.compile("split\\(\"\\[\\^0-9\\]").matcher(server).find(),
                "row 36: the server plan must not parse version digits");
    }

    private static void requireDelegation(List<String> out, String body, String label) {
        if (body.isEmpty()) {
            out.add(label + ": not found");
        } else if (!DELEGATES.matcher(body).find()) {
            out.add(label + " does not call VersionCompare");
        }
    }

    private static List<String> unlistedComparators(Path root) throws IOException {
        Pattern javaDecl = Pattern.compile(
                "(?:int|boolean|long)\\s+(\\w*(?:[Cc]ompare|[Cc]mp)\\w*[Vv]ersion\\w*)\\s*\\(");
        Pattern javaComparable = Pattern.compile("class\\s+(\\w*[Vv]ersion\\w*)\\s+implements\\s+Comparable");
        Pattern scriptDecl = Pattern.compile(
                "(?:function\\s+|(?:const|let|var)\\s+)(\\w*(?:[Cc]ompare|[Cc]mp)\\w*[Vv]ersion\\w*)\\s*(?:\\(|=)");
        // A numeric split of a version string, used to order it: the shape of every comparator to date.
        Pattern javaSplit = Pattern.compile("split\\(\"\\[\\^0-9\\]\\+?\"\\)[\\s\\S]{0,400}?compare");
        Pattern scriptSplit = Pattern.compile("split\\(/\\[\\^0-9\\]\\+?/\\)");
        Set<String> found = new TreeSet<>();
        for (String module : List.of("watchtower-core", "watchtower-neoforge-common", "watchtower-cli")) {
            Path main = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                continue;
            }
            for (Path p : files(main, ".java")) {
                String name = p.getFileName().toString();
                if (name.equals("VersionCompare.java")) {
                    continue;
                }
                String text = Files.readString(p);
                Matcher m = javaDecl.matcher(text);
                while (m.find()) {
                    if (!JAVA_COMPARATORS.contains(m.group(1))) {
                        found.add(name + "#" + m.group(1));
                    }
                }
                m = javaComparable.matcher(text);
                while (m.find()) {
                    // ModVersionRange.ComparableVersion is row 33; its body is checked for delegation above.
                    if (!(name.equals("ModVersionRange.java") && m.group(1).equals("ComparableVersion"))) {
                        found.add(name + "#" + m.group(1));
                    }
                }
                // Named comparators are stripped first (checked by body above); any other split-then-compare is new.
                if (javaSplit.matcher(stripListed(text)).find()) {
                    found.add(name + "#numeric-split");
                }
            }
        }
        for (String dir : List.of("web/dr-viewer/analyze", "web/dashboard-v3/src")) {
            Path base = root.resolve(dir);
            if (!Files.isDirectory(base)) {
                continue;
            }
            for (Path p : files(base, ".js", ".ts", ".tsx", ".mjs")) {
                String name = p.getFileName().toString();
                if (name.equalsIgnoreCase("versionCompare.js") || name.contains(".test.")) {
                    continue;
                }
                String text = Files.readString(p);
                Matcher m = scriptDecl.matcher(text);
                while (m.find()) {
                    String fn = m.group(1);
                    // The Desk has no listed comparator any more (Q6 a): any Desk match is a failure. Only the dr-viewer copy is listed.
                    boolean listed = dir.equals("web/dr-viewer/analyze") && name.equals("crashClassifier.js")
                            && fn.equals("compareVersions");
                    if (!listed) {
                        found.add(name + "#" + fn);
                    }
                }
                if (scriptSplit.matcher(text).find()) {
                    found.add(name + "#numeric-split");
                }
            }
        }
        return new ArrayList<>(found);
    }

    /** Drops the bodies of the named Java comparators, which are checked for delegation on their own. */
    private static String stripListed(String text) {
        String out = text;
        for (String name : JAVA_COMPARATORS) {
            while (true) {
                String b = body(out, "(?:int|boolean|long)\\s+" + name + "\\s*\\(");
                if (b.isEmpty()) {
                    break;
                }
                out = out.replace(b, "");
            }
        }
        return out;
    }

    private static List<Path> files(Path base, String... suffixes) throws IOException {
        try (Stream<Path> walk = Files.walk(base)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> !p.toString().replace('\\', '/').contains("/node_modules/"))
                    .filter(p -> {
                        for (String s : suffixes) {
                            if (p.toString().endsWith(s)) {
                                return true;
                            }
                        }
                        return false;
                    })
                    .toList();
        }
    }

    /** From the first match of {@code header} to its matching close brace; empty when absent. */
    private static String body(String src, String header) {
        Matcher m = Pattern.compile(header).matcher(src);
        if (!m.find()) {
            return "";
        }
        int open = src.indexOf('{', m.end());
        if (open < 0) {
            return "";
        }
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return src.substring(m.start(), i + 1);
            }
        }
        return "";
    }

    private static String read(Path root, String rel) throws IOException {
        Path file = root.resolve(rel);
        assertTrue(Files.isRegularFile(file), "missing source: " + rel);
        return Files.readString(file);
    }

    private static Path root() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("watchtower-core")) ? here : here.getParent();
    }
}
