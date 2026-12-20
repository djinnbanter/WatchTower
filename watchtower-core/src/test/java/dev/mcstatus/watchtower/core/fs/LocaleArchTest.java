package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T6: main code gives the same answer on every host locale. No {@code toLowerCase()} or {@code toUpperCase()}
 * without a locale (a Turkish "I"), no {@code String.format} or {@code formatted} with a numeric conversion
 * ({@code %d %f %e %g}, which print the host's digits and decimal mark) without a Locale, and no
 * {@code DateTimeFormatter.ofPattern} outside {@code core/util/Times}. Hex ({@code %x}) and {@code %s} are not
 * localized by Java, so they pass. There is no allow-list: {@code RulebookLoader} reads JSON strictly and has no
 * locale issue.
 */
class LocaleArchTest {

    private static final String TIMES = "watchtower-core/dev/mcstatus/watchtower/core/util/Times.java";

    private static final Pattern CASE_NO_LOCALE = Pattern.compile("\\.\\s*to(?:Lower|Upper)Case\\s*\\(\\s*\\)");
    private static final Pattern OF_PATTERN = Pattern.compile("\\bDateTimeFormatter\\s*\\.\\s*ofPattern\\s*\\(");
    private static final Pattern STRING_FORMAT = Pattern.compile("\\bString\\s*\\.\\s*format\\s*\\(");
    private static final Pattern FORMATTED = Pattern.compile("\\.\\s*formatted\\s*\\(");
    /** The only first arguments that pass: Locale.ROOT, ENGLISH or US (fixed locales; not Locale.getDefault(), a variable, ...). */
    private static final Pattern SAFE_LOCALE = Pattern.compile(
            "(?s)\\s*(?:java\\.util\\.)?Locale\\s*\\.\\s*(?:ROOT|ENGLISH|US)\\s*");
    /** Formatters that read the host locale unless the call names a safe Locale. */
    private static final Pattern HOST_FORMATTER = Pattern.compile(
            "\\bnew\\s+(?:java\\.util\\.)?Formatter\\s*(?=\\()|\\bnew\\s+(?:java\\.text\\.)?DecimalFormat\\s*(?=\\()"
                    + "|\\bNumberFormat\\s*\\.\\s*get\\w*Instance\\s*(?=\\()|\\.\\s*printf\\s*(?=\\()");
    /** A numeric conversion. {@code %%} is removed by the caller; hex and {@code %s} do not match. */
    private static final Pattern NUMERIC_SPEC =
            Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[dfeEgG]");

    static List<String> scan(String rel, String raw) {
        List<String> hits = new ArrayList<>();
        if (rel.equals(TIMES)) {
            return hits;
        }
        String text = blankComments(raw);
        String code = ArchSources.codeOnly(raw);
        Matcher m = CASE_NO_LOCALE.matcher(code);
        while (m.find()) {
            hits.add(rel + ":" + ArchSources.lineOf(code, m.start()) + " " + m.group().replaceAll("\\s+", ""));
        }
        m = OF_PATTERN.matcher(code);
        while (m.find()) {
            hits.add(rel + ":" + ArchSources.lineOf(code, m.start())
                    + " DateTimeFormatter.ofPattern (use Times.pattern)");
        }
        m = STRING_FORMAT.matcher(text);
        while (m.find()) {
            String first = firstArg(ArchSources.callText(text, m.end() - 1));
            if (SAFE_LOCALE.matcher(first).matches()) {
                continue;
            }
            if (isNumericOrUnknown(first)) {
                hits.add(rel + ":" + ArchSources.lineOf(text, m.start()) + " String.format without Locale");
            }
        }
        m = HOST_FORMATTER.matcher(code);
        while (m.find()) {
            String call = ArchSources.callText(code, m.end());
            if (!SAFE_LOCALE.matcher(firstArg(call)).matches() && !SAFE_LOCALE.matcher(lastArg(call)).matches()) {
                hits.add(rel + ":" + ArchSources.lineOf(code, m.start()) + " "
                        + m.group().replaceAll("\\s+", "") + " without Locale.ROOT");
            }
        }
        m = FORMATTED.matcher(text);
        while (m.find()) {
            String receiver = literalBefore(text, m.start());
            if (receiver == null || NUMERIC_SPEC.matcher(receiver.replace("%%", "")).find()) {
                hits.add(rel + ":" + ArchSources.lineOf(text, m.start())
                        + " .formatted (use String.format(Locale.ROOT, ..))");
            }
        }
        return hits;
    }

    private static boolean isNumericOrUnknown(String formatArg) {
        if (formatArg.indexOf('"') < 0) {
            return true; // a constant or variable: its specifiers are out of sight, so the call must name a Locale
        }
        return NUMERIC_SPEC.matcher(formatArg.replace("%%", "")).find();
    }

    /** First argument of a call text "(a, b, c)", cut at the first top-level comma. */
    static String firstArg(String call) {
        int depth = 0;
        boolean str = false;
        for (int i = 1; i < call.length(); i++) {
            char c = call.charAt(i);
            if (str) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    str = false;
                }
                continue;
            }
            if (c == '"') {
                str = true;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth-- == 0) {
                    return call.substring(1, i);
                }
            } else if (c == ',' && depth == 0) {
                return call.substring(1, i);
            }
        }
        return call.substring(1);
    }

    /** Last argument of a call text "(a, b, c)"; DecimalFormat takes its symbols (and so its locale) last. */
    static String lastArg(String call) {
        int depth = 0;
        int cut = 0;
        for (int i = 1; i < call.length(); i++) {
            char c = call.charAt(i);
            if (c == '"') {
                i++;
                while (i < call.length() && call.charAt(i) != '"') {
                    i += call.charAt(i) == '\\' ? 2 : 1;
                }
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth-- == 0) {
                    return call.substring(cut + 1, i);
                }
            } else if (c == ',' && depth == 0) {
                cut = i;
            }
        }
        return call.substring(cut + 1);
    }

    /** The string literal (or text block) right before {@code at}, or null when the receiver is not a literal. */
    static String literalBefore(String text, int at) {
        int end = at - 1;
        while (end >= 0 && Character.isWhitespace(text.charAt(end))) {
            end--;
        }
        if (end < 0 || text.charAt(end) != '"') {
            return null;
        }
        if (end >= 2 && text.startsWith("\"\"\"", end - 2)) {
            int start = text.lastIndexOf("\"\"\"", end - 3);
            return start < 0 ? null : text.substring(start + 3, end - 2);
        }
        int i = end - 1;
        while (i >= 0) {
            if (text.charAt(i) == '"' && (i == 0 || text.charAt(i - 1) != '\\')) {
                return text.substring(i + 1, end);
            }
            i--;
        }
        return null;
    }

    /** The source with comments blanked to spaces (same length, line breaks kept) and literals kept. */
    static String blankComments(String src) {
        StringBuilder out = new StringBuilder(src);
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.setCharAt(i++, ' ');
                }
            } else if (c == '/' && next == '*') {
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) != '\n') {
                        out.setCharAt(i, ' ');
                    }
                    i++;
                }
                if (i < n) {
                    out.setCharAt(i++, ' ');
                    out.setCharAt(i++, ' ');
                }
            } else if (c == '"' && src.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !src.startsWith("\"\"\"", i)) {
                    if (src.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i += 3;
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < n && src.charAt(i) != c && src.charAt(i) != '\n') {
                    if (src.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i++;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    @Test
    void mainCodeNeverReadsTheHostLocale() throws IOException {
        List<String> found = new ArrayList<>();
        for (ArchSources.Source s : ArchSources.all()) {
            found.addAll(scan(s.rel(), s.raw()));
        }
        assertTrue(found.isEmpty(), "pass Locale.ROOT (or use Text / Times from core/util):\n  "
                + String.join("\n  ", found));
    }

    @Test
    void scanBitesOnEachKind() {
        String f = "watchtower-core/dev/x/A.java";
        assertEquals(1, scan(f, "class A { String s = x.toLowerCase(); }").size());
        assertEquals(1, scan(f, "class A { String s = x . toUpperCase ( ); }").size());
        assertEquals(0, scan(f, "class A { String s = x.toLowerCase(Locale.ROOT); }").size());
        assertEquals(1, scan(f, "class A { String s = String.format(\"%d items\", n); }").size());
        assertEquals(1, scan(f, "class A { String s = String.format(\"%,d / %.1f\", n, d); }").size());
        assertEquals(1, scan(f, "class A { String s = String.format(FMT, n); }").size());
        assertEquals(1, scan(f, "class A { String s = \"%d\".formatted(n); }").size());
        assertEquals(1, scan(f, "class A { var d = DateTimeFormatter.ofPattern(\"yyyy\"); }").size());
    }

    @Test
    void onlyRootOrEnglishLocalePasses() {
        String f = "watchtower-core/dev/x/A.java";
        assertEquals(1, scan(f, "class A { String s = String.format(Locale.getDefault(), \"%d\", n); }").size());
        assertEquals(0, scan(f, "class A { String s = String.format(Locale.US, \"%d\", n); }").size());
        assertEquals(1, scan(f, "class A { String s = String.format(Locale.FRANCE, \"%d\", n); }").size());
        assertEquals(1, scan(f, "class A { String s = String.format(locale, \"%d\", n); }").size());
        assertEquals(0, scan(f, "class A { String s = String.format(Locale.ENGLISH, \"%d\", n); }").size());
        assertEquals(1, scan(f, "class A { var f = new DecimalFormat(\"0.0\"); }").size());
        assertEquals(1, scan(f, "class A { var f = NumberFormat.getInstance(); }").size());
        assertEquals(0, scan(f, "class A { var f = NumberFormat.getInstance(Locale.ROOT); }").size());
        assertEquals(1, scan(f, "class A { var f = new Formatter(); }").size());
        assertEquals(0, scan(f, "class A { var f = new Formatter(Locale.ROOT); }").size());
        assertEquals(1, scan(f, "class A { void f() { out.printf(\"%d\", n); } }").size());
        assertEquals(0, scan(f, "class A { void f() { out.printf(Locale.ROOT, \"%d\", n); } }").size());
    }

    @Test
    void scanLetsSafeCallsPass() {
        String f = "watchtower-core/dev/x/A.java";
        assertEquals(0, scan(f, "class A { String s = String.format(Locale.ROOT, \"%d\", n); }").size());
        assertEquals(0, scan(f, "class A { String s = String.format(java.util.Locale.ROOT, FMT, n); }").size());
        assertEquals(0, scan(f, "class A { String s = String.format(\"%02x %s %%d\", b, t); }").size());
        assertEquals(0, scan(f, "class A { String s = \"[\\\"%s\\\"]\".formatted(loader); }").size());
        assertEquals(0, scan(f, "class A { /* String.format(\"%d\", n) */ // x.toLowerCase()\n }").size());
        assertEquals(0, scan("watchtower-core/dev/mcstatus/watchtower/core/util/Times.java",
                "class T { var d = DateTimeFormatter.ofPattern(p, Locale.ROOT); }").size());
    }
}
