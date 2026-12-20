package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every production place that runs rules builds its run with the live clock pair (spec section 5.7): the
 * scan budget on {@code System.nanoTime} and the regex searches on {@link RegexClock#live()}. A source pin,
 * so a later edit cannot slip a site back to wall time for the regex searches.
 */
class LiveClockSitesTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";
    private static final String CLI = "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/";

    /** The ten rows of spec section 5.7, with the call each one must make. */
    private static final Map<String, String> SITES = new LinkedHashMap<>();

    static {
        SITES.put(CORE + "ops/write/IssueWriters.java", "Findings.live(");
        SITES.put(CORE + "report/engine/ReportEngine.java", "Findings.live(");
        SITES.put(CORE + "rulebook/RulebookService.java", "RegexClock.live()");
        SITES.put(CORE + "rules/CrashRuleRegistry.java", "Findings.live(");
        SITES.put(CORE + "findings/AdviceRules.java", "RegexClock.live()");
        SITES.put(COMMON + "OpsScanService.java", "Findings.live(");
        SITES.put(COMMON + "RuleCards.java", "Findings.live(");
        SITES.put(CLI + "CliRuntime.java", "Findings.live(");
        SITES.put(CORE + "rulebook/RuleTestHook.java", "RegexClock.live()");
        SITES.put(CORE + "tools/RulebookCheck.java", "RegexClock.live()");
    }

    /** A one-clock entry: {@code new Findings(...)}, also when written with the package name. */
    private static final Pattern NEW_FINDINGS = Pattern.compile("new\\s+(?:[\\w.]+\\.)?Findings\\s*\\(");
    /** A wall clock handed over with no live regex clock next to it. */
    private static final Pattern LONE_WALL = Pattern.compile("System::nanoTime(?!\\s*,\\s*RegexClock\\.live\\(\\))");
    /** A one-clock pair over the wall clock. */
    private static final Pattern SINGLE_WALL = Pattern.compile("RegexClock\\.single\\(\\s*System::nanoTime");

    @Test
    void everyProductionRunUsesTheLivePair() throws IOException {
        Path root = repoRoot();
        List<String> bad = new ArrayList<>();
        for (Map.Entry<String, String> site : SITES.entrySet()) {
            Path file = root.resolve(site.getKey());
            assertTrue(Files.isRegularFile(file), "spec 5.7 row is missing: " + site.getKey());
            String src = Files.readString(file, StandardCharsets.UTF_8);
            List<String> why = new ArrayList<>();
            if (NEW_FINDINGS.matcher(src).find()) {
                why.add("builds new Findings(...) with one clock");
            }
            Matcher wall = LONE_WALL.matcher(src);
            if (wall.find()) {
                why.add("passes System::nanoTime without RegexClock.live() (line " + lineOf(src, wall.start()) + ")");
            }
            if (SINGLE_WALL.matcher(src).find()) {
                why.add("builds RegexClock.single(System::nanoTime)");
            }
            if (!src.contains(site.getValue())) {
                why.add("does not call " + site.getValue());
            }
            if (!why.isEmpty()) {
                bad.add(site.getKey() + ": " + String.join("; ", why));
            }
        }
        assertEquals(List.of(), bad, "every production rule run uses the live clock pair");
    }

    /**
     * The files that define the one-clock forms, or hold a one-clock test seam, may build a single pair. No other
     * production file may.
     */
    private static final Set<String> SINGLE_PAIR_OWNERS = Set.of("Findings.java", "RunBudget.java", "Cond.java",
            "DeadlineCharSequence.java", "RuleRunner.java", "SafeRegex.java", "RegexClock.java",
            "RuleTestHook.java", "RulebookCheck.java");

    private static final Pattern RUNNER_RUN = Pattern.compile("\\bRuleRunner\\s*\\.\\s*run\\s*\\(");
    private static final Pattern BUDGET_START = Pattern.compile("\\bRunBudget\\s*\\.\\s*start\\s*\\(");
    private static final Pattern NEW_CTX = Pattern.compile("new\\s+(?:[\\w.]+\\.)?Cond\\s*\\.\\s*Ctx\\s*\\(");
    private static final Pattern NEW_DEADLINE_CLOCK =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?DeadlineCharSequence\\s*\\.\\s*Clock\\s*\\(");
    private static final Pattern REGEX_FIND = Pattern.compile("\\.\\s*find\\s*\\(");
    private static final Pattern SINGLE_PAIR = Pattern.compile("\\bRegexClock\\s*\\.\\s*single\\s*\\(");

    /**
     * No production source runs rules on one clock. The sweep covers every built tree and each one-clock entry the
     * overloads allow, so a site the table above does not list yet is caught:
     * <ul>
     *   <li>{@code new Findings(service, clock)} outside {@link Findings};</li>
     *   <li>{@code RuleRunner.run(...)} that is not the budgeted form (8 or more arguments; the budget carries the
     *       pair) and does not end with a regex clock;</li>
     *   <li>{@code RunBudget.start(...)} that is not the four-argument pair form;</li>
     *   <li>{@code new Cond.Ctx(...)} that is not the six-argument pair form;</li>
     *   <li>{@code new DeadlineCharSequence.Clock(clock, limit)}, the two-argument one-clock form;</li>
     *   <li>a two- or three-argument {@code .find(...)} in a file that uses {@code SafeRegex} (the one-clock
     *       searches);</li>
     *   <li>{@code RegexClock.single(...)} outside the files that define the one-clock forms or hold a test
     *       seam.</li>
     * </ul>
     * Comments are skipped. A pair argument is one whose text names a regex clock ({@code regexClock},
     * {@code RegexClock.live()}).
     */
    @Test
    void noOneClockEntryInProduction() throws IOException {
        Path root = repoRoot();
        List<String> bad = new ArrayList<>();
        for (Path f : productionSources(root)) {
            String name = f.getFileName().toString();
            String src = withoutComments(Files.readString(f, StandardCharsets.UTF_8));
            String where = root.relativize(f).toString().replace('\\', '/');
            if (!name.equals("Findings.java")) {
                for (int at : calls(src, NEW_FINDINGS)) {
                    bad.add(where + ":" + lineOf(src, at) + " new Findings(service, clock)");
                }
            }
            for (int at : calls(src, RUNNER_RUN)) {
                List<String> args = args(src, at);
                if (args.size() < 8 && (args.isEmpty() || !names(args.get(args.size() - 1)))) {
                    bad.add(where + ":" + lineOf(src, at) + " one-clock RuleRunner.run");
                }
            }
            for (int at : calls(src, BUDGET_START)) {
                List<String> args = args(src, at);
                if (args.size() != 4 || !names(args.get(1))) {
                    bad.add(where + ":" + lineOf(src, at) + " one-clock RunBudget.start");
                }
            }
            for (int at : calls(src, NEW_CTX)) {
                List<String> args = args(src, at);
                if (args.size() != 6 || !names(args.get(5))) {
                    bad.add(where + ":" + lineOf(src, at) + " one-clock Cond.Ctx");
                }
            }
            for (int at : calls(src, NEW_DEADLINE_CLOCK)) {
                if (args(src, at).size() == 2) {
                    bad.add(where + ":" + lineOf(src, at) + " one-clock DeadlineCharSequence.Clock");
                }
            }
            if (!name.equals("SafeRegex.java") && src.contains("SafeRegex")) {
                for (int at : calls(src, REGEX_FIND)) {
                    int n = args(src, at).size();
                    if (n == 2 || n == 3) {
                        bad.add(where + ":" + lineOf(src, at) + " one-clock SafeRegex find");
                    }
                }
            }
            if (!SINGLE_PAIR_OWNERS.contains(name)) {
                for (int at : calls(src, SINGLE_PAIR)) {
                    bad.add(where + ":" + lineOf(src, at) + " RegexClock.single");
                }
            }
        }
        assertEquals(List.of(), bad, "production rule runs use the live pair (Findings.live, RegexClock.live())");
    }

    /** Every .java file of every built production tree: core, common, cli and each mod. */
    private static List<Path> productionSources(Path root) throws IOException {
        List<Path> trees = new ArrayList<>(List.of(
                root.resolve("watchtower-core/src/main/java"),
                root.resolve("watchtower-neoforge-common/src/main/java"),
                root.resolve("watchtower-cli/src/main/java")));
        try (Stream<Path> mods = Files.list(root.resolve("mods"))) {
            mods.map(m -> m.resolve("src/main/java")).filter(Files::isDirectory).forEach(trees::add);
        }
        List<Path> out = new ArrayList<>();
        for (Path tree : trees) {
            assertTrue(Files.isDirectory(tree), "missing source tree " + tree);
            try (Stream<Path> files = Files.walk(tree)) {
                files.filter(p -> p.toString().endsWith(".java")).sorted().forEach(out::add);
            }
        }
        return out;
    }

    /** True when an argument's text names a regex clock pair. */
    private static boolean names(String arg) {
        return arg.toLowerCase(java.util.Locale.ROOT).contains("regexclock");
    }

    /** The start index of each match. */
    private static List<Integer> calls(String src, Pattern p) {
        List<Integer> out = new ArrayList<>();
        Matcher m = p.matcher(src);
        while (m.find()) {
            out.add(m.start());
        }
        return out;
    }

    /** The top-level arguments of the call that starts at {@code at}; literals and nested brackets stay whole. */
    private static List<String> args(String src, int at) {
        int i = src.indexOf('(', at) + 1;
        int depth = 0;
        int from = i;
        List<String> out = new ArrayList<>();
        for (; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '"' || c == '\'') {
                i = endOfLiteral(src, i);
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if ((c == ')' || c == ']' || c == '}') && depth > 0) {
                depth--;
            } else if (c == ')') {
                break;
            } else if (c == ',' && depth == 0) {
                out.add(src.substring(from, i).trim());
                from = i + 1;
            }
        }
        String last = src.substring(from, Math.min(i, src.length())).trim();
        if (!last.isEmpty() || !out.isEmpty()) {
            out.add(last);
        }
        return out;
    }

    /** The index of the closing quote of the string, text block or char literal that opens at {@code i}. */
    private static int endOfLiteral(String src, int i) {
        char q = src.charAt(i);
        if (q == '"' && src.startsWith("\"\"\"", i)) {
            int end = src.indexOf("\"\"\"", i + 3);
            return end < 0 ? src.length() - 1 : end + 2;
        }
        for (int j = i + 1; j < src.length(); j++) {
            char c = src.charAt(j);
            if (c == '\\') {
                j++;
            } else if (c == q || c == '\n') {
                return j;
            }
        }
        return src.length() - 1;
    }

    /** The source with comments blanked out. Line breaks stay, so line numbers stay right. */
    private static String withoutComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '"' || c == '\'') {
                int end = endOfLiteral(src, i);
                out.append(src, i, end + 1);
                i = end;
            } else if (src.startsWith("//", i)) {
                while (i < src.length() && src.charAt(i) != '\n') {
                    i++;
                }
                if (i < src.length()) {
                    out.append('\n');
                }
            } else if (src.startsWith("/*", i)) {
                int end = src.indexOf("*/", i + 2);
                end = end < 0 ? src.length() : end + 2;
                for (int j = i; j < end; j++) {
                    out.append(src.charAt(j) == '\n' ? '\n' : ' ');
                }
                i = end - 1;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    @Test
    void liveFindingsHasLivePair() {
        RulebookService service = new RulebookService(
                new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of()));
        assertSame(RegexClock.live(), Findings.live(service).regexClock());
        assertSame(service, Findings.live(service).service());
    }

    /** The folder that holds settings.gradle, walking up from the test's working folder (ruling D11). */
    private static Path repoRoot() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null) {
            if (Files.isRegularFile(p.resolve("settings.gradle")) || Files.isRegularFile(p.resolve("settings.gradle.kts"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new AssertionError("no settings.gradle above " + System.getProperty("user.dir"));
    }

    private static int lineOf(String src, int index) {
        int line = 1;
        for (int i = 0; i < index; i++) {
            if (src.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }
}
