package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spec 9.4 and ruling D10: one class holds the live rulebook. No other main class has a static field of type
 * {@code RulebookService} or {@code Rulebook}, except {@code RulebookService}'s own lazy built-in book
 * ({@code BuiltinBook.BOOK}).
 *
 * <p>The scan is type-exact on purpose. Two statics hold a service or a book inside another type and are not
 * holders: {@code CrashRuleRegistry.Carry.BY_SERVICE} is a weak map keyed by service (R57's pause carry; it holds
 * services as keys, never a live service of its own), and {@code IntelligencePackCatalog.words} caches the pack
 * words of one book next to that book. {@code RulebookRuntime}'s conf-link registration keeps the service it was
 * registered for in a record for the same reason: it is a key, not a second live service.
 */
class RulebookHolderTest {

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    /** The one place a static of type RulebookService or Rulebook may live, besides the holder itself. */
    private static final Set<String> ALLOWED = Set.of(
            "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook/RulebookService.java BOOK");

    /** The real holder, the one file the scan skips. */
    private static final String HOLDER =
            "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook/RulebookHolder.java";

    private static final Pattern STATIC_FIELD = Pattern.compile(
            "\\bstatic\\s+(?:(?:final|volatile|transient)\\s+)*(?:[\\w]+\\.)*(RulebookService|Rulebook|RulebookHolder\\.Slots)\\s+(\\w+)\\s*[;=]");

    /** A bare {@code Slots} counts only inside the rulebook package, where it can only mean the holder's type. */
    private static final Pattern BARE_SLOTS = Pattern.compile(
            "\\bstatic\\s+(?:(?:final|volatile|transient)\\s+)*(Slots)\\s+(\\w+)\\s*[;=]");

    private static final String RULEBOOK_PACKAGE = "/core/rulebook/";

    @Test
    void onlyHolderHoldsService() throws IOException {
        Path root = repoRoot();
        List<String> found = holders(root);
        assertEquals(List.of(), found, "only RulebookHolder holds the rulebook (spec 9.4, ruling D10)");
    }

    @Test
    void theScanFindsEveryShapeOfHolder() throws IOException {
        Path tree = Files.createDirectories(temp.resolve("watchtower-core/src/main/java/x"));
        Files.createDirectories(temp.resolve("mods"));
        Files.writeString(tree.resolve("A.java"), String.join("\n",
                "class A {",
                "    private static volatile RulebookService live;",
                "    static final dev.mcstatus.watchtower.core.rulebook.Rulebook BOOK2 = null;",
                "    private static Rulebook marker;",
                "    static final RulebookHolder.Slots shadow = null;",
                "    // private static RulebookService inAComment;",
                "    public static RulebookService service() { return null; }",
                "    private static java.util.Map<RulebookService, String> keyed;",
                "    static Slots unrelated = null;",
                "}"), StandardCharsets.UTF_8);
        // A file named RulebookHolder.java anywhere but the real holder's path is scanned like any other.
        Files.writeString(tree.resolve("RulebookHolder.java"),
                "class RulebookHolder { private static volatile RulebookService stray; }", StandardCharsets.UTF_8);
        Path pkg = Files.createDirectories(temp.resolve("watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook"));
        Files.writeString(pkg.resolve("B.java"), "class B { static Slots loose = null; }", StandardCharsets.UTF_8);
        Path real = temp.resolve(HOLDER);
        Files.createDirectories(real.getParent());
        Files.writeString(real, "class RulebookHolder { private static volatile RulebookService installed; }",
                StandardCharsets.UTF_8);
        assertEquals(List.of(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook/B.java:1 loose",
                "watchtower-core/src/main/java/x/A.java:2 live",
                "watchtower-core/src/main/java/x/A.java:3 BOOK2",
                "watchtower-core/src/main/java/x/A.java:4 marker",
                "watchtower-core/src/main/java/x/A.java:5 shadow",
                "watchtower-core/src/main/java/x/RulebookHolder.java:1 stray"), holders(temp));
    }

    @Test
    void builtinIsOneObjectAndCurrentFallsBackToIt() {
        RulebookHolder.install(null);
        RulebookService b = RulebookHolder.builtin();
        assertNotNull(b);
        assertSame(b, RulebookHolder.builtin(), "the pause carry keys on this service, so it never changes");
        assertNull(RulebookHolder.installed());
        assertSame(b, RulebookHolder.current(), "before any install the built-in service answers");
    }

    @Test
    void installAndUninstallOnlyClearsTheSameService() {
        RulebookService a = service();
        RulebookService other = service();
        RulebookHolder.install(a);
        assertSame(a, RulebookHolder.installed());
        assertSame(a, RulebookHolder.current());
        RulebookHolder.uninstall(other);
        assertSame(a, RulebookHolder.installed(), "a newer install stays");
        RulebookHolder.uninstall(a);
        assertNull(RulebookHolder.installed());
    }

    @Test
    void adviceRulesReadTheHolder() {
        RulebookService a = service();
        AdviceRules.install(a);
        assertSame(a, RulebookHolder.installed());
        RulebookHolder.install(null);
        assertNull(AdviceRules.liveBook());
        a.markLive();
        assertSame(a, RulebookHolder.installed());
        assertSame(a.current(), AdviceRules.liveBook());
        a.unmarkLive();
        assertNull(RulebookHolder.installed());
    }

    @Test
    void rulebookTextReadsTheHolder() {
        Rulebook b = new Rulebook("t", "1", List.of(), Map.of(), Map.of(), Map.of("x.y", "Hello"), Set.of());
        RulebookText.install(b);
        assertSame(b, RulebookHolder.installedText());
        RulebookHolder.installText(null);
        assertNull(RulebookText.installedBook());
    }

    @Test
    void packWordsKeepTheirOwnBook() {
        RulebookService packs = RulebookHolder.packWords();
        assertNotNull(packs);
        assertSame(packs, IntelligencePackCatalog.service());
        assertNotSame(RulebookHolder.builtin(), packs, "a pack swap never reaches the built-in crash or advice rules");
    }

    @Test
    void twoHoldersDoNotShareState() {
        RulebookHolder.Slots one = new RulebookHolder.Slots();
        RulebookHolder.Slots two = new RulebookHolder.Slots();
        RulebookService a = service();
        one.install(a);
        one.installText(a.current());
        one.markMigrated(a.current());
        assertSame(a, one.installed());
        assertNull(two.installed());
        assertNull(two.installedText());
        assertNull(two.lastMigrated());
        assertNotSame(one.packWords(), two.packWords());
    }

    @Test
    void sharedMatchesStaticFacade() {
        RulebookService a = service();
        RulebookHolder.install(a);
        assertSame(a, RulebookHolder.shared().installed());
        assertSame(RulebookHolder.shared(), RulebookHolder.shared());
        assertSame(RulebookHolder.builtin(), RulebookHolder.shared().builtin());
        assertSame(RulebookHolder.packWords(), RulebookHolder.shared().packWords());
        RulebookHolder.install(null);
        assertNull(RulebookHolder.shared().installed());
    }

    @Test
    void builtinIsBuiltOncePerHolder() {
        RulebookHolder.Slots one = new RulebookHolder.Slots();
        RulebookService b = one.builtin();
        assertSame(b, one.builtin());
        assertNotSame(b, new RulebookHolder.Slots().builtin());
        assertSame(b, one.current());
    }

    private static RulebookService service() {
        return new RulebookService(new Rulebook("s", "1", List.of(), Map.of(), Map.of(), Map.of(), Set.of()));
    }

    /** Every static RulebookService or Rulebook field in the production trees under {@code root}, as path:line name. */
    private static List<String> holders(Path root) throws IOException {
        List<Path> trees = new ArrayList<>(List.of(
                root.resolve("watchtower-core/src/main/java"),
                root.resolve("watchtower-neoforge-common/src/main/java"),
                root.resolve("watchtower-cli/src/main/java")));
        try (Stream<Path> mods = Files.list(root.resolve("mods"))) {
            mods.map(m -> m.resolve("src/main/java")).filter(Files::isDirectory).forEach(trees::add);
        }
        List<String> out = new ArrayList<>();
        for (Path tree : trees) {
            if (!Files.isDirectory(tree)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(tree)) {
                files = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            }
            for (Path f : files) {
                String where = root.relativize(f).toString().replace('\\', '/');
                if (where.equals(HOLDER)) {
                    continue;
                }
                String src = withoutComments(Files.readString(f, StandardCharsets.UTF_8));
                List<Matcher> found = new ArrayList<>(List.of(STATIC_FIELD.matcher(src)));
                if (where.contains(RULEBOOK_PACKAGE)) {
                    found.add(BARE_SLOTS.matcher(src));
                }
                for (Matcher m : found) {
                    while (m.find()) {
                        if (!ALLOWED.contains(where + " " + m.group(2))) {
                            out.add(where + ":" + lineOf(src, m.start()) + " " + m.group(2));
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Line and block comments blanked out, line breaks kept. Strings are not parsed: no main string holds a field. */
    private static String withoutComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        for (int i = 0; i < src.length(); i++) {
            if (src.startsWith("//", i)) {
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
                out.append(src.charAt(i));
            }
        }
        return out.toString();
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

    /** The folder that holds settings.gradle, walking up from the test's working folder. */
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
}
