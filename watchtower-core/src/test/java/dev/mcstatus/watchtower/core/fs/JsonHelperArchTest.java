package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T6: one rule for reading JSON fields. No helper (any modifier) named {@code str}, {@code dbl}, {@code num},
 * {@code bool}, {@code string}, {@code getStr}, {@code getString} or {@code getDouble} that takes a {@code JsonObject}; call
 * {@code core/util/Json}. {@code Json} itself is exempt. {@code RulebookLoader} stays: it decodes strictly on purpose.
 */
class JsonHelperArchTest {

    private static final Set<String> ALLOWED = Set.of(
            "watchtower-core/dev/mcstatus/watchtower/core/util/Json.java",
            "watchtower-core/dev/mcstatus/watchtower/core/rulebook/RulebookLoader.java");

    /**
     * A method declaration with one of the helper names, whatever its modifier (private, package-private, public);
     * the body brace after the parameter list keeps a call such as {@code str(o, k)} from matching. The parameter
     * list is checked for a JsonObject.
     */
    private static final Pattern HELPER = Pattern.compile(
            "\\b(?:(?:public|protected|private|static|final|synchronized)\\s+)*[\\w.<>\\[\\]?, ]+?\\s+"
                    + "(str|dbl|num|bool|string|getStr|getDouble|getString)\\s*\\(([^)]*)\\)\\s*(?:throws[^{;]*)?\\{");

    static List<String> scan(String rel, String code) {
        List<String> hits = new ArrayList<>();
        if (ALLOWED.contains(rel)) {
            return hits;
        }
        Matcher m = HELPER.matcher(code);
        while (m.find()) {
            if (m.group(2).contains("JsonObject")) {
                hits.add(rel + ":" + ArchSources.lineOf(code, m.start()) + " helper " + m.group(1)
                        + "(JsonObject ..)");
            }
        }
        return hits;
    }

    @Test
    void noJsonFieldHelpersOutsideJson() throws IOException {
        List<String> found = new ArrayList<>();
        for (ArchSources.Source s : ArchSources.all()) {
            found.addAll(scan(s.rel(), s.code()));
        }
        assertTrue(found.isEmpty(), "read JSON fields with core/util/Json, not a private helper:\n  "
                + String.join("\n  ", found));
    }

    @Test
    void scanBites() {
        String f = "watchtower-core/dev/x/A.java";
        assertEquals(1, scan(f, "class A { private static String str(JsonObject o, String k) { return null; } }")
                .size());
        assertEquals(1, scan(f, "class A { private double num(JsonObject o, String k, double d) { return d; } }")
                .size());
        assertEquals(1, scan(f,
                "class A { private static Optional<String> getStr(final JsonObject o, String k) { return null; } }")
                .size());
        assertEquals(1, scan(f, "class A { static String str(JsonObject o, String k) { return null; } }").size());
        assertEquals(1, scan(f, "class A { public static Double dbl(JsonObject o, String key) { return null; } }")
                .size());
        assertEquals(1, scan(f, "class A { static boolean bool(JsonObject o, String k, boolean d) throws X { return d; } }")
                .size());
        assertEquals(1, scan(f, "class A { public static String getString(JsonObject o, String k) { return \"\"; } }")
                .size());
        assertEquals(0, scan(f, "class A { void f() { String s = str(o, k); return str(o, k); } }").size());
        assertEquals(0, scan(f, "class A { private static String str(Map m, String k) { return null; } }").size());
        assertEquals(0, scan(f, "class A { private static String label(JsonObject o) { return null; } }").size());
        assertEquals(0, scan("watchtower-core/dev/mcstatus/watchtower/core/util/Json.java",
                "class J { private static String str(JsonObject o, String k) { return null; } }").size());
    }
}
