package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R50 (plan Task 4, spec 3.3, rulings D2, D3, D13, D20): main code writes files through {@code SafeFiles}.
 * Reads stay free. Banned: {@code ATOMIC_MOVE}, {@code Files.write}, {@code Files.writeString},
 * {@code Files.move}, {@code Files.copy}, {@code Files.newOutputStream}, {@code Files.newBufferedWriter},
 * {@code new FileOutputStream}, {@code FileChannel.open} with WRITE or APPEND, and
 * {@code StandardOpenOption.APPEND}, {@code new FileWriter}, {@code Files.newByteChannel}, and
 * {@code File.renameTo}, {@code new PrintWriter/PrintStream} on a file or path (not on a stream), and
 * {@code new RandomAccessFile(.., "rw"|"rws"|"rwd")}. The last one is matched on the raw text, because the code
 * scan blanks string literals.
 *
 * <p>Exempt by folder: {@code core/fs/} (the safe path itself) and {@code core/storage/Sqlite*} (the JDBC engine;
 * this covers {@code SqliteLockFile}, D13). The allowlist below is by file, one reason each; a line that no
 * longer matches anything fails, so the list cannot go stale.
 */
class SafeWritesArchTest {

    private static final Map<String, Pattern> BANNED = new LinkedHashMap<>();

    static {
        BANNED.put("ATOMIC_MOVE", Pattern.compile("\\bATOMIC_MOVE\\b"));
        BANNED.put("Files.write", Pattern.compile("\\bFiles\\s*\\.\\s*write\\s*\\("));
        BANNED.put("Files.writeString", Pattern.compile("\\bFiles\\s*\\.\\s*writeString\\s*\\("));
        BANNED.put("Files.move", Pattern.compile("\\bFiles\\s*\\.\\s*move\\s*\\("));
        BANNED.put("Files.copy", Pattern.compile("\\bFiles\\s*\\.\\s*copy\\s*\\("));
        BANNED.put("Files.newOutputStream", Pattern.compile("\\bFiles\\s*\\.\\s*newOutputStream\\s*\\("));
        BANNED.put("Files.newBufferedWriter", Pattern.compile("\\bFiles\\s*\\.\\s*newBufferedWriter\\s*\\("));
        BANNED.put("new FileOutputStream",
                Pattern.compile("\\bnew\\s+(?:java\\.io\\.)?FileOutputStream\\s*\\("));
        BANNED.put("StandardOpenOption.APPEND", Pattern.compile("\\bStandardOpenOption\\s*\\.\\s*APPEND\\b"));
        BANNED.put("new FileWriter", Pattern.compile("\\bnew\\s+(?:java\\.io\\.)?FileWriter\\s*\\("));
        BANNED.put("Files.newByteChannel", Pattern.compile("\\bFiles\\s*\\.\\s*newByteChannel\\s*\\("));
        BANNED.put("File.renameTo", Pattern.compile("\\.\\s*renameTo\\s*\\("));
    }

    /** {@code new PrintWriter(} or {@code new PrintStream(} is a write only when its first argument names a file. */
    private static final Pattern PRINT_OPEN = Pattern.compile(
            "\\bnew\\s+(?:java\\.io\\.)?Print(?:Writer|Stream)\\s*\\(");
    private static final Pattern FILE_ARGUMENT = Pattern.compile(
            "\"|\\bfile\\b|\\bpath\\b|[a-z0-9](?:File|Path)\\b|\\.toFile\\s*\\(|\\bPaths?\\s*\\.|\\bFiles\\s*\\.|"
                    + "\\bnew\\s+(?:java\\.io\\.)?File\\s*\\(");
    private static final String PRINT_KEY = "new PrintWriter/PrintStream on a file";

    /** Raw-text check: {@code RandomAccessFile} opened for writing. Read-only {@code "r"} stays free. */
    private static final Pattern RAF_WRITE = Pattern.compile(
            "\\bnew\\s+(?:java\\.io\\.)?RandomAccessFile\\s*\\([^;]*?\"rw[sd]?\"");
    private static final String RAF_KEY = "new RandomAccessFile rw";

    /** {@code FileChannel.open(} is a write only when its arguments name WRITE or APPEND. */
    private static final Pattern CHANNEL_OPEN = Pattern.compile("\\bFileChannel\\s*\\.\\s*open\\s*\\(");
    private static final Pattern WRITE_OPTION = Pattern.compile("\\b(?:WRITE|APPEND)\\b");
    private static final String CHANNEL_KEY = "FileChannel.open WRITE/APPEND";

    /** Folders exempt as a whole (module folder, then path under its source root). */
    private static final List<String> EXEMPT_PREFIXES = List.of(
            "watchtower-core/dev/mcstatus/watchtower/core/fs/",
            "watchtower-core/dev/mcstatus/watchtower/core/storage/Sqlite");

    /** File that may keep a raw write, with why. */
    private static final Map<String, String> ALLOWED = new LinkedHashMap<>();

    static {
        allow("watchtower-core/dev/mcstatus/watchtower/core/live/LiveHistoryFiles.java",
                "append journal with its own torn-tail repair; SafeFiles.append would not truncate partial lines; live-history storage keeps its own journal (D13)");
        allow("watchtower-core/dev/mcstatus/watchtower/core/collect/snapshot/ExtrasCollector.java",
                "disk-speed probe writes a scratch file and deletes it after (D13)");
        allow("watchtower-cli/dev/mcstatus/watchtower/cli/DatabaseRecords.java",
                "scratch copy of DB files into a temp working folder, deleted after (D3)");
        allow("watchtower-cli/dev/mcstatus/watchtower/cli/DrCliMain.java",
                "copyRawDbFiles copies into a temp folder, deleted after (D3)");
        allow("watchtower-core/dev/mcstatus/watchtower/core/analyze/BackupTestRestore.java",
                "extracts a backup into a scratch restore folder, deleted after (D3)");
        allow("watchtower-cli/dev/mcstatus/watchtower/cli/ServerLiveness.java",
                "probe of Minecraft's session.lock; never writes (D20)");
    }

    private static void allow(String file, String reason) {
        ALLOWED.put(file, reason);
    }

    record Hit(String construct, int line, int col) {

        static Hit at(String construct, String text, int pos) {
            return new Hit(construct, ArchSources.lineOf(text, pos), pos - text.lastIndexOf('\n', pos - 1));
        }
    }

    static List<Hit> scan(String code, String raw) {
        List<Hit> hits = new ArrayList<>();
        for (Map.Entry<String, Pattern> b : BANNED.entrySet()) {
            Matcher m = b.getValue().matcher(code);
            while (m.find()) {
                hits.add(Hit.at(b.getKey(), code, m.start()));
            }
        }
        Matcher c = CHANNEL_OPEN.matcher(code);
        while (c.find()) {
            if (WRITE_OPTION.matcher(ArchSources.callText(code, c.end() - 1)).find()) {
                hits.add(Hit.at(CHANNEL_KEY, code, c.start()));
            }
        }
        Matcher pr = PRINT_OPEN.matcher(code);
        while (pr.find()) {
            if (FILE_ARGUMENT.matcher(firstArgument(ArchSources.callText(code, pr.end() - 1))).find()) {
                hits.add(Hit.at(PRINT_KEY, code, pr.start()));
            }
        }
        Matcher r = RAF_WRITE.matcher(raw);
        while (r.find()) {
            hits.add(Hit.at(RAF_KEY, raw, r.start()));
        }
        hits.sort(java.util.Comparator.comparingInt(Hit::line).thenComparingInt(Hit::col));
        return hits;
    }

    /** The first argument of a call text such as {@code (a, b)}: up to the first comma at depth one. */
    private static String firstArgument(String call) {
        int depth = 0;
        for (int i = 0; i < call.length(); i++) {
            char c = call.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 1) {
                return call.substring(1, i);
            }
        }
        return call.length() > 2 ? call.substring(1, call.length() - 1) : "";
    }

    @Test
    void mainCodeWritesThroughSafeFiles() throws IOException {
        List<String> found = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        for (ArchSources.Source s : ArchSources.all()) {
            if (EXEMPT_PREFIXES.stream().anyMatch(s.rel()::startsWith)) {
                continue;
            }
            for (Hit h : scan(s.code(), s.raw())) {
                if (ALLOWED.containsKey(s.rel())) {
                    used.add(s.rel());
                } else {
                    found.add(s.rel() + " | " + h.construct() + " (line " + h.line() + ")");
                }
            }
        }
        assertTrue(found.isEmpty(), "write through SafeFiles (core/fs), or add an allowlist line with its reason:\n  "
                + String.join("\n  ", found));
        List<String> stale = ALLOWED.keySet().stream().filter(k -> !used.contains(k)).toList();
        assertTrue(stale.isEmpty(), "allowlist lines that match nothing now; remove them:\n  " + String.join("\n  ", stale));
    }

    @Test
    void theCheckSeesEachConstruct() {
        String sample = String.join("\n",
                "class X {",
                "  // Files.write( in a comment is fine",
                "  String s = \"Files.move(a, b)\";",
                "  void a() { Files.write(p, b); }",
                "  void b() { Files.writeString(p, s); }",
                "  void c() { java.nio.file.Files.move(a, b, StandardCopyOption.ATOMIC_MOVE); }",
                "  void d() { new FileOutputStream(f); }",
                "  void e() { FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE); }",
                "  void f() { FileChannel.open(p, StandardOpenOption.READ); }",
                "  void g() { FileChannel.open(p, Set.of(APPEND)); }",
                "  void h() { SafeFiles.write(p, b); SafeFiles.move(a, b); SafeFiles.writeString(p, s); }",
                "  void i() { Files.readString(p); Files.newInputStream(p); }",
                "  void j() { Files.copy(a, b); Files.newOutputStream(p); Files.newBufferedWriter(p); }",
                "  void k() { new FileWriter(f); }",
                "  void l() { Files.newByteChannel(p); }",
                "  void m() { new RandomAccessFile(f, \"rw\"); }",
                "  void n() { new java.io.RandomAccessFile(f, \"rwd\"); }",
                "  void o() { new RandomAccessFile(f.toFile(), \"r\"); }",
                "  void p() { tmp.renameTo(dest); }",
                "  void q() { new PrintWriter(outFile); }",
                "  void r() { new java.io.PrintWriter(\"x.txt\", UTF_8); }",
                "  void s() { new PrintStream(target.toFile()); }",
                "  void t() { new PrintStream(System.out, true, UTF_8); new PrintWriter(out); new PrintWriter(sw, true); }",
                "  void u() { new PrintWriter(new OutputStreamWriter(stream, UTF_8)); }",
                "  void v() { new PrintStream(profileOut); new PrintWriter(fileStream); new PrintWriter(new BufferedWriter(w)); }",
                "  void w() { new PrintWriter(dest.toFile()); new PrintStream(Paths.get(x)); new PrintWriter(new File(n)); }",
                "  void x() { new PrintStream(logFile); new PrintWriter(Files.newOutputStream(p)); }",
                "}");
        List<String> keys = scan(ArchSources.codeOnly(sample), sample).stream().map(Hit::construct).toList();
        assertEquals(List.of("Files.write", "Files.writeString", "Files.move", "ATOMIC_MOVE", "new FileOutputStream",
                CHANNEL_KEY, CHANNEL_KEY, "Files.copy", "Files.newOutputStream", "Files.newBufferedWriter", "new FileWriter",
                "Files.newByteChannel", RAF_KEY, RAF_KEY, "File.renameTo", PRINT_KEY, PRINT_KEY, PRINT_KEY, PRINT_KEY, PRINT_KEY, PRINT_KEY, PRINT_KEY, PRINT_KEY,
                "Files.newOutputStream"), keys);
    }
}
