package dev.mcstatus.watchtower.core.report;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;

import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes one pack zip. Every entry goes through the same {@link RedactionRules}, so a secret hidden in the facts is
 * hidden in the log excerpt too. Redacted entries wait in a spool folder next to the target; nothing reaches the
 * target name until {@link #commit()}, which writes the zip through {@link SafeFiles} (temp file, then atomic move).
 * {@link #close()} only removes the spool, so a compose that dies half way, or a try block that throws, leaves no
 * half zip. The report goes into the zip as {@code redaction.json}, counts only.
 *
 * <p>Size: {@link #addStream} and {@link #addFile} read a file through a small buffer, redact it line by line and
 * write it straight to the spool, so memory use does not grow with the file and files past 2 GB work.
 * {@link #addText} and {@link #addJson} hold their whole input in memory and are for small items (facts, conf,
 * a brief); {@code addText} refuses more than {@link #MAX_TEXT_CHARS}.
 */
public final class RedactingWriter implements AutoCloseable {

    public static final String REPORT_ENTRY = "redaction.json";
    /** The largest string {@link #addText} accepts. Bigger input goes through {@link #addStream}. */
    public static final int MAX_TEXT_CHARS = 16 * 1024 * 1024;
    /** A line longer than this many chars is removed whole and replaced by {@link #OVERSIZE_MARKER}. */
    static final int LINE_CAP = 1 << 20;
    /** Written in place of a line longer than {@link #LINE_CAP}. */
    static final String OVERSIZE_MARKER = "[line longer than 1 MB removed]";
    /** Test seam: the most chars dropped from one oversize line. */
    static volatile long maxDroppedSeen;
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int BINARY_SNIFF_BYTES = 8192;
    private static final String SPOOL_PREFIX = ".wt-pack-spool-";
    private static final Duration STALE_SPOOL = Duration.ofHours(1);

    /** Test seam: the longest line buffer any stream has held. */
    static volatile int maxLineBufferSeen;

    private final Path target;
    private final RedactionRules rules;
    private final PlayerTokens players;
    private final PlayerTokens noTokens = PlayerTokens.keepNames();
    private final RedactionReport report = new RedactionReport();
    private final Map<String, Path> spooled = new LinkedHashMap<>();
    private final java.util.Set<String> gzipped = new java.util.HashSet<>();
    private Path spoolDir;
    private boolean committed;
    private boolean closed;

    /**
     * @param modIds every installed mod id (empty if none). A player whose name equals one keeps the mod id in logs
     *               and lists; see {@link PlayerTokens}. Required here so a caller cannot forget it.
     */
    public RedactingWriter(Path zipTarget, RedactionRules rules, PlayerTokens players, Collection<String> modIds) {
        this.target = zipTarget;
        this.rules = rules;
        this.players = players == null ? PlayerTokens.keepNames() : players;
        this.players.protectModIds(modIds);
        report.setPlayerNamesHidden(this.players.isHiding());
    }

    /** Small text only (at most {@link #MAX_TEXT_CHARS}); use {@link #addStream} for logs. */
    public void addText(String entry, String text) throws IOException {
        if (text != null && text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("addText takes at most " + MAX_TEXT_CHARS + " chars; use addStream");
        }
        String name = checkedName(entry);
        RedactionReport.Counter counter = report.forEntry(name);
        String redacted = rules.redactText(text, tokensFor(name), counter);
        spool(name, redacted.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * JSON that is already text (a stored document). Redacted as JSON text, which also hides quoted secret values
     * and keeps the JSON valid. Small text only, at most {@link #MAX_TEXT_CHARS}.
     */
    public void addJsonText(String entry, String json) throws IOException {
        if (json != null && json.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("addJsonText takes at most " + MAX_TEXT_CHARS + " chars");
        }
        String name = checkedName(entry);
        RedactionReport.Counter counter = report.forEntry(name);
        String redacted = rules.redactJsonText(json, tokensFor(name), counter);
        spool(name, redacted.getBytes(StandardCharsets.UTF_8));
    }

    /** A parsed JSON tree, held in memory: small facts only. */
    public void addJson(String entry, JsonElement json) throws IOException {
        String name = checkedName(entry);
        RedactionReport.Counter counter = report.forEntry(name);
        JsonElement redacted = rules.redactJson(json, tokensFor(name), counter);
        spool(name, (PRETTY.toJson(redacted) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** As {@link #addStream(String, Path, long)} with no limit. */
    public void addStream(String entry, Path source) throws IOException {
        addStream(entry, source, Long.MAX_VALUE);
    }

    /**
     * Reads a text file, keeps at most its last {@code maxBytes} (a log's newest lines matter most; a cut first
     * line is dropped), redacts it line by line and adds it. A file that looks binary is not added: it cannot be
     * redacted, so it is listed as skipped in the report.
     */
    public void addStream(String entry, Path source, long maxBytes) throws IOException {
        try (SeekableByteChannel ch = java.nio.channels.FileChannel.open(source)) {
            addStream(entry, ch, ch.size(), maxBytes);
        }
    }

    /**
     * Adds a file byte for byte, with no redaction and no memory use beyond a copy buffer. For files that cannot be
     * redacted line by line (a database copy) and that the caller chose to include anyway. The entry is counted in
     * the report ({@code raw_unredacted_files}) so the pack always says what it carries unredacted. The source is
     * read at {@link #commit()}, so the caller must keep the file in place until then.
     */
    public void addRaw(String entry, Path source) throws IOException {
        String name = checkedName(entry);
        if (!Files.isRegularFile(source)) {
            throw new java.nio.file.NoSuchFileException(source.toString());
        }
        report.forEntry(name);
        report.markRaw(name);
        spooled.put(name, source);
    }

    /**
     * Adds a signed rulebook pack file as it is. It holds no user data, so it is counted as
     * {@code signed_pack_files}, not as unredacted. Read at {@link #commit()}, like {@link #addRaw}.
     */
    public void addPublicFile(String entry, Path source) throws IOException {
        String name = checkedName(entry);
        if (!Files.isRegularFile(source)) {
            throw new java.nio.file.NoSuchFileException(source.toString());
        }
        report.markSignedPack(name);
        spooled.put(name, source);
    }

    /** Written when an archived log is cut at the size limit. */
    static final String ARCHIVE_CAPPED_MARKER = "[archived log cut at the size limit]";
    /** Written when an archived log cannot be read to its end. */
    static final String ARCHIVE_UNREADABLE_MARKER = "[the rest of this archived log could not be read]";

    /**
     * Adds an archived {@code .log.gz}: gunzips it (at most {@code maxDecompressed} bytes, so a gzip bomb cannot fill
     * the disk), redacts the text line by line, and stores it gzipped again under the same entry name, which is
     * the form the DR viewer reads. A cut or unreadable archive gets one counted marker line and does not fail the
     * pack.
     */
    public void addGzipLog(String entry, Path source, long maxDecompressed) throws IOException {
        String name = checkedName(entry);
        nextSpoolFile(); // makes sure the spool folder exists
        Path tmp = spoolDir.resolve("gunzip-" + spooled.size() + ".tmp");
        String marker = null;
        String rule = null;
        try {
            // The decompressed copy is a scratch file written through SafeFiles. A read error or the cap does not
            // fail the write: the body keeps what it got, appends the marker, and returns normally.
            String[] outcome = new String[2];
            SafeFiles.writeStream(tmp, o -> {
                long wrote = 0;
                try (InputStream gin = new java.util.zip.GZIPInputStream(
                        new BufferedInputStream(Files.newInputStream(source), 64 * 1024))) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = gin.read(buf)) >= 0) {
                        long room = maxDecompressed - wrote;
                        if (n > room) {
                            o.write(buf, 0, (int) Math.max(0L, room));
                            outcome[0] = ARCHIVE_CAPPED_MARKER;
                            outcome[1] = RedactionReport.RULE_ARCHIVE_CAPPED;
                            break;
                        }
                        o.write(buf, 0, n);
                        wrote += n;
                    }
                } catch (IOException e) {
                    outcome[0] = ARCHIVE_UNREADABLE_MARKER;
                    outcome[1] = RedactionReport.RULE_ARCHIVE_UNREADABLE;
                }
                if (outcome[0] != null) {
                    o.write(("\n" + outcome[0] + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }, Durability.NO_SYNC);
            marker = outcome[0];
            rule = outcome[1];
            if (marker != null) {
                report.forEntry(name).hit(rule, 1);
            }
            addStreamChecked(name, tmp, Long.MAX_VALUE);
            if (spooled.containsKey(name)) {
                gzipped.add(name);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Most decompressed bytes the tail mode reads while counting lines: a gzip bomb cannot run forever. */
    static long gzipTailScanCap = 128L * 1024 * 1024;
    /** Written first when older lines of an archived log were left out of a tail. */
    static final String ARCHIVE_OLDER_LEFT_OUT_MARKER = "[older lines of this archived log were left out]";

    /**
     * Adds an archived {@code .log.gz} keeping only its newest {@code tailLines} lines (and at most
     * {@code maxKeepBytes} of them), like a plain log tail. The archive is unpacked twice: the first pass counts lines
     * and the second skips the older ones, so memory stays flat. At most {@link #gzipTailScanCap} bytes are read;
     * past that the tail is taken from what was read and the archive is marked cut. The kept lines are redacted
     * and stored gzipped under the same entry name. {@link #addGzipLog} keeps its whole-file behaviour for the DR
     * bundle.
     */
    public void addGzipLogTail(String entry, Path source, long tailLines, long maxKeepBytes) throws IOException {
        String name = checkedName(entry);
        nextSpoolFile();
        Path tmp = spoolDir.resolve("gunzip-tail-" + spooled.size() + ".tmp");
        try {
            long[] counted = new long[3]; // newlines, bytes read, last byte
            boolean[] unreadable = {false};
            boolean[] moreAfterCap = {false};
            try (InputStream gin = new java.util.zip.GZIPInputStream(
                    new BufferedInputStream(Files.newInputStream(source), 64 * 1024))) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while (counted[1] < gzipTailScanCap && (n = gin.read(buf)) >= 0) {
                    int use = (int) Math.min(n, gzipTailScanCap - counted[1]);
                    for (int i = 0; i < use; i++) {
                        if (buf[i] == (byte) 10) {
                            counted[0]++;
                        }
                    }
                    counted[1] += use;
                    if (use > 0) {
                        counted[2] = buf[use - 1];
                    }
                }
                if (counted[1] >= gzipTailScanCap) {
                    moreAfterCap[0] = gin.read(buf) >= 0;
                }
            } catch (IOException e) {
                unreadable[0] = true;
            }
            long total = counted[0] + (counted[1] > 0 && counted[2] != 10 ? 1 : 0);
            long skip = Math.max(0L, total - Math.max(1L, tailLines));
            boolean cutByScan = moreAfterCap[0];
            String[] outcome = new String[2];
            boolean[] scanCut = {false};
            SafeFiles.writeStream(tmp, o -> {
                long newlines = 0;
                long read = 0;
                boolean skipping = skip > 0;
                if (skip > 0) {
                    outcome[0] = ARCHIVE_OLDER_LEFT_OUT_MARKER;
                    outcome[1] = RedactionReport.RULE_ARCHIVE_CAPPED;
                    o.write((outcome[0] + "\n").getBytes(StandardCharsets.UTF_8));
                }
                if (unreadable[0] && counted[1] == 0) {
                    outcome[0] = ARCHIVE_UNREADABLE_MARKER;
                    outcome[1] = RedactionReport.RULE_ARCHIVE_UNREADABLE;
                    o.write((outcome[0] + "\n").getBytes(StandardCharsets.UTF_8));
                    return;
                }
                try (InputStream gin = new java.util.zip.GZIPInputStream(
                        new BufferedInputStream(Files.newInputStream(source), 64 * 1024))) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while (read < counted[1] && (n = gin.read(buf)) >= 0) {
                        int use = (int) Math.min(n, counted[1] - read);
                        read += use;
                        int from = 0;
                        if (skipping) {
                            for (int i = 0; i < use; i++) {
                                if (buf[i] == (byte) 10 && ++newlines == skip) {
                                    from = i + 1;
                                    skipping = false;
                                    break;
                                }
                            }
                            if (skipping) {
                                continue;
                            }
                        }
                        o.write(buf, from, use - from);
                    }
                } catch (IOException e) {
                    outcome[0] = ARCHIVE_UNREADABLE_MARKER;
                    outcome[1] = RedactionReport.RULE_ARCHIVE_UNREADABLE;
                    o.write(("\n" + outcome[0] + "\n").getBytes(StandardCharsets.UTF_8));
                }
                if (cutByScan && !ARCHIVE_UNREADABLE_MARKER.equals(outcome[0])) {
                    // The scan stopped at the cap: the newest lines of the archive are not in this copy.
                    o.write(("\n" + RulebookText.say("text.outbound.pack_gz_scan_cut", RulebookText.values())
                            + "\n").getBytes(StandardCharsets.UTF_8));
                    scanCut[0] = true;
                }
            }, Durability.NO_SYNC);
            if (outcome[0] != null) {
                report.forEntry(name).hit(outcome[1], 1);
            }
            if (scanCut[0]) {
                report.forEntry(name).hit(RedactionReport.RULE_ARCHIVE_CAPPED, 1);
            }
            addStreamChecked(name, tmp, maxKeepBytes);
            if (spooled.containsKey(name)) {
                gzipped.add(name);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Same as {@link #addStream(String, Path, long)}; kept for callers that think in files. */
    public void addFile(String entry, Path source, long maxBytes) throws IOException {
        addStream(entry, source, maxBytes);
    }

    /** The streaming core. {@code size} is passed in so a test can claim a file past 2 GB. */
    void addStream(String entry, SeekableByteChannel ch, long size, long maxBytes) throws IOException {
        addStream(entry, ch, size, maxBytes, false);
    }

    /**
     * Reads a text file, keeps at most its first {@code maxBytes} (a crash report's cause is at the top), redacts
     * it line by line and adds it. A line cut by the limit stays cut. The entry is listed as truncated when
     * the file was longer.
     */
    public void addStreamHead(String entry, Path source, long maxBytes) throws IOException {
        try (SeekableByteChannel ch = java.nio.channels.FileChannel.open(source)) {
            addStream(entry, ch, ch.size(), maxBytes, true);
        }
    }

    private void addStream(String entry, SeekableByteChannel ch, long size, long maxBytes, boolean head)
            throws IOException {
        streamChecked(checkedName(entry), ch, size, maxBytes, head);
    }

    /** For a name that already went through {@link #checkedName}: scratch files of the gz paths, so a name is counted once. */
    private void addStreamChecked(String name, Path source, long maxBytes) throws IOException {
        try (SeekableByteChannel ch = java.nio.channels.FileChannel.open(source)) {
            streamChecked(name, ch, ch.size(), maxBytes, false);
        }
    }

    private void streamChecked(String name, SeekableByteChannel ch, long size, long maxBytes, boolean head)
            throws IOException {
        RedactionReport.Counter counter = report.forEntry(name);
        long take = Math.max(0L, Math.min(size, maxBytes));
        long start = head ? 0L : size - take;
        boolean startInPem = false;
        Path file = null;
        while (true) {
            // Seek one byte early so we know whether the tail starts exactly on a line start.
            ch.position(start > 0 ? start - 1 : 0);
            InputStream rawIn = Channels.newInputStream(ch);
            if (head && take < size) {
                rawIn = new BoundedInput(rawIn, take);
            }
            BufferedInputStream in = new BufferedInputStream(rawIn, 64 * 1024);
            boolean cutMidLine = false;
            if (start > 0) {
                cutMidLine = in.read() != '\n';
            }
            final boolean dropFirst = cutMidLine;
            in.mark(BINARY_SNIFF_BYTES + 1);
            byte[] sniff = in.readNBytes(BINARY_SNIFF_BYTES);
            for (byte b : sniff) {
                if (b == 0) {
                    report.markSkipped(name);
                    return;
                }
            }
            in.reset();
            if (start > 0 || (head && take < size)) {
                report.markTruncated(name);
            }
            if (file == null) {
                file = nextSpoolFile();
            }
            // Hits are held until the pass is known good: a pass thrown away below must leave no counts.
            RedactionRules.BufferedCounter held = new RedactionRules.BufferedCounter();
            RedactionRules.Session session = startInPem
                    ? rules.sessionInsidePem(tokensFor(name), held)
                    : rules.session(tokensFor(name), held);
            try {
                SafeFiles.writeStream(file, out -> {
                    BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8),
                            64 * 1024);
                    Lines lines = new Lines(decoder(in));
                    if (dropFirst) {
                        lines.next(); // the first line was cut by the seek
                    }
                    while (lines.next()) {
                        if (lines.oversize) {
                            session.noteOversize(lines.head);
                            held.hit(RedactionReport.RULE_OVERSIZE_LINES, 1);
                            w.write(OVERSIZE_MARKER);
                        } else {
                            w.write(session.line(lines.text));
                        }
                        if (lines.terminated) {
                            w.write('\n');
                        }
                        if (session.orphanEnd()) {
                            throw new OrphanEnd();
                        }
                    }
                    w.flush();
                }, Durability.NO_SYNC);
            } catch (OrphanEnd e) {
                // An END with no BEGIN before it: the tail began inside a key block. Read it again from the
                // top with the block already open, so everything up to that END is hidden.
                startInPem = true;
                continue;
            }
            held.flushTo(counter);
            break;
        }
        spooled.put(name, file);
    }

    /** Stops after {@code left} bytes; closing it does not close the channel it wraps. */
    private static final class BoundedInput extends InputStream {
        private final InputStream in;
        private long left;

        BoundedInput(InputStream in, long left) {
            this.in = in;
            this.left = left;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                left--;
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            if (left <= 0) {
                return -1;
            }
            int n = in.read(buf, off, (int) Math.min(len, left));
            if (n > 0) {
                left -= n;
            }
            return n;
        }
    }

    /** Thrown inside a pass to throw that pass away and start it again inside a key block. */
    private static final class OrphanEnd extends RuntimeException {
        OrphanEnd() {
            super(null, null, false, false);
        }
    }

    /** First byte offset to read for a tail of {@code maxBytes}; long arithmetic only. */
    static long tailStart(long size, long maxBytes) {
        return size - Math.max(0L, Math.min(size, maxBytes));
    }

    private static Reader decoder(InputStream in) {
        return new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE));
    }

    /**
     * Reads lines. A line of at most {@link #LINE_CAP} chars comes back whole. A longer line is never sliced: its
     * first {@link #LINE_CAP} chars are kept in {@link #head} (so the caller can see whether it opened a key block)
     * and the rest is read and thrown away up to the newline, counted in a long. Memory stays at one cap.
     */
    private static final class Lines {
        private final Reader r;
        private final char[] buf = new char[8192];
        private final StringBuilder sb = new StringBuilder();
        private int pos;
        private int len;
        String text = "";
        boolean terminated;
        boolean oversize;
        CharSequence head = "";

        Lines(Reader r) {
            this.r = r;
        }

        boolean next() throws IOException {
            sb.setLength(0);
            oversize = false;
            head = "";
            boolean started = false;
            while (true) {
                if (pos == len) {
                    int n = r.read(buf);
                    if (n < 0) {
                        return started && emit(false);
                    }
                    pos = 0;
                    len = n;
                    continue;
                }
                started = true;
                char ch = buf[pos++];
                if (ch == '\n') {
                    return emit(true);
                }
                if (sb.length() == LINE_CAP) {
                    return discardRest();
                }
                sb.append(ch);
            }
        }

        /** The line is over the cap and its char {@code buf[pos-1]} is not kept: drop chars up to the newline. */
        private boolean discardRest() throws IOException {
            oversize = true;
            head = sb;
            long dropped = 1;
            boolean nl = false;
            outer:
            while (true) {
                while (pos < len) {
                    char c = buf[pos++];
                    if (c == '\n') {
                        nl = true;
                        break outer;
                    }
                    dropped++;
                }
                int n = r.read(buf);
                if (n < 0) {
                    break;
                }
                pos = 0;
                len = n;
            }
            if (dropped > maxDroppedSeen) {
                maxDroppedSeen = dropped;
            }
            return emit(nl);
        }

        private boolean emit(boolean nl) {
            if (sb.length() > maxLineBufferSeen) {
                maxLineBufferSeen = sb.length();
            }
            text = oversize ? "" : sb.toString();
            terminated = nl;
            return true;
        }
    }

    /** Counts per rule, per entry. Safe to read at any time. */
    public RedactionReport report() {
        return report;
    }

    /** True once {@link #commit()} has written the zip. */
    boolean committed() {
        return committed;
    }

    /** Writes the zip, with {@code redaction.json} added, to the target in one atomic step. */
    public void commit() throws IOException {
        if (committed) {
            throw new IllegalStateException("already committed");
        }
        if (closed) {
            throw new IllegalStateException("writer is closed; its spool is gone");
        }
        Map<String, Path> all = new LinkedHashMap<>(spooled);
        byte[] reportBytes = (PRETTY.toJson(report.toJson()) + "\n").getBytes(StandardCharsets.UTF_8);
        SafeFiles.writeStream(target, out -> {
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                for (Map.Entry<String, Path> e : all.entrySet()) {
                    zos.putNextEntry(new ZipEntry(e.getKey()));
                    if (gzipped.contains(e.getKey())) {
                        java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(zos);
                        copyInto(e.getValue(), g);
                        g.finish();
                    } else {
                        copyInto(e.getValue(), zos);
                    }
                    zos.closeEntry();
                }
                zos.putNextEntry(new ZipEntry(REPORT_ENTRY));
                zos.write(reportBytes);
                zos.closeEntry();
            }
        });
        committed = true;
    }

    /** Removes the spool. Does not write the zip. */
    @Override
    public void close() {
        closed = true;
        if (spoolDir == null) {
            return;
        }
        deleteTree(spoolDir);
        spoolDir = null;
        spooled.clear();
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // a leftover spool file is harmless; the next sweep clears it
                }
            });
        } catch (IOException | UncheckedIOException ignored) {
            // same
        }
    }

    private PlayerTokens tokensFor(String entry) {
        return RedactionRules.tokenisesEntry(entry) ? players : noTokens;
    }

    private String checkedName(String entry) {
        if (entry == null || entry.isBlank()) {
            throw new IllegalArgumentException("entry name is empty");
        }
        String name = entry.replace('\\', '/');
        if (name.startsWith("/") || name.contains("../") || name.equals("..") || name.contains(":")) {
            throw new IllegalArgumentException("unsafe entry name: " + entry);
        }
        if (players.isHiding() && RedactionRules.tokenisesEntry(name)) {
            // A player name or UUID in a file name must not survive either.
            name = rules.redactLine(name, players, report.forEntry("(entry names)"));
        }
        if (REPORT_ENTRY.equals(name)) {
            throw new IllegalArgumentException(REPORT_ENTRY + " is written by the writer");
        }
        if (spooled.containsKey(name)) {
            throw new IllegalArgumentException("duplicate entry: " + name);
        }
        return name;
    }

    /** Streams a spool file into an output with a fixed buffer. A read, not a write of a file. */
    private static void copyInto(Path from, java.io.OutputStream to) throws IOException {
        try (InputStream in = Files.newInputStream(from)) {
            in.transferTo(to);
        }
    }

    private Path nextSpoolFile() throws IOException {
        if (spoolDir == null) {
            Path parent = target.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            sweepStaleSpools(parent);
            spoolDir = Files.createTempDirectory(parent, SPOOL_PREFIX);
        }
        return spoolDir.resolve(spooled.size() + ".part");
    }

    /** A hard kill leaves its spool behind; remove ones older than an hour, as SafeFiles does for its temps. */
    private static void sweepStaleSpools(Path parent) {
        long cutoff = System.currentTimeMillis() - STALE_SPOOL.toMillis();
        try (Stream<Path> kids = Files.list(parent)) {
            kids.filter(p -> p.getFileName().toString().startsWith(SPOOL_PREFIX))
                    .filter(Files::isDirectory)
                    .filter(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis() < cutoff;
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .forEach(RedactingWriter::deleteTree);
        } catch (IOException | UncheckedIOException ignored) {
            // best effort
        }
    }

    private void spool(String name, byte[] bytes) throws IOException {
        Path file = nextSpoolFile();
        SafeFiles.write(file, bytes, Durability.NO_SYNC);
        spooled.put(name, file);
    }
}
