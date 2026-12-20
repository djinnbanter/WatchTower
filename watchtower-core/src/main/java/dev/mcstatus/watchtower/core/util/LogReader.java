package dev.mcstatus.watchtower.core.util;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Reads log text as UTF-8 without ever throwing on bad bytes. Each malformed byte sequence becomes one
 * U+FFFD and is counted, so the rest of the line still matches its patterns. Files ending in
 * {@code .gz} are unzipped first.
 *
 * <p>{@code report/RedactingWriter} keeps its own REPLACE reader on purpose: it must keep exact
 * byte offsets for redaction and does not count. This class is for scanners.
 */
public final class LogReader implements AutoCloseable {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(LogReader.class.getName());

    /** Lines of one file and how many malformed sequences were replaced. */
    public record Lines(List<String> lines, int badBytes) {
    }

    private final BufferedReader reader;
    private final CountingReader counter;
    private long charsRead;
    private boolean cutShort;

    private LogReader(CountingReader counter) {
        this.counter = counter;
        this.reader = new BufferedReader(counter);
    }

    public static LogReader open(Path path) throws IOException {
        InputStream in = Files.newInputStream(path);
        try {
            if (path.getFileName().toString().endsWith(".gz")) {
                in = new GZIPInputStream(in);
            }
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
        return open(in);
    }

    public static LogReader open(InputStream in) {
        return new LogReader(new CountingReader(in));
    }

    /** Next line, or null at end of input. */
    public String readLine() throws IOException {
        return reader.readLine();
    }

    /** Characters consumed so far, line ends included. */
    public long charsRead() {
        return charsRead;
    }

    /** True once a bounded read cut a line short or stopped at its hard limit. */
    public boolean cutShort() {
        return cutShort;
    }

    /**
     * Next line like {@link #readLine()}, but never holds more than {@code maxChars} of it and never reads past
     * {@code hardLimit} characters in all. The rest of a longer line is read and dropped, so memory and time stay
     * bounded; {@link #cutShort()} then says so. A read that reaches the limit returns what it has (null when
     * nothing was read).
     */
    public String readLine(int maxChars, long hardLimit) throws IOException {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        while (charsRead < hardLimit) {
            int c = reader.read();
            if (c < 0) {
                return any ? sb.toString() : null;
            }
            charsRead++;
            any = true;
            if (c == '\n') {
                return sb.toString();
            }
            if (c == '\r') {
                reader.mark(1);
                int next = reader.read();
                if (next == '\n') {
                    charsRead++;
                } else if (next >= 0) {
                    reader.reset();
                }
                return sb.toString();
            }
            if (sb.length() < maxChars) {
                sb.append((char) c);
            } else {
                cutShort = true;
            }
        }
        cutShort = true;
        return any ? sb.toString() : null;
    }

    /** Bad byte runs replaced so far. */
    public int badBytes() {
        return counter.bad;
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }

    public static Lines readLines(Path path) throws IOException {
        List<String> out = new ArrayList<>();
        try (LogReader r = open(path)) {
            String line;
            while ((line = r.readLine()) != null) {
                out.add(line);
            }
            return new Lines(out, r.badBytes());
        }
    }

    public static List<String> readAllLines(Path path) throws IOException {
        return readLines(path).lines();
    }

    /** Like {@link #readAllLines(Path)}; a bad byte count goes to the staging warnings, or is held for the next collection when staging is null. */
    public static List<String> readAllLines(Path path, JsonObject staging) throws IOException {
        Lines l = readLines(path);
        warn(staging, path, l.badBytes());
        return l.lines();
    }

    public static String readString(Path path) throws IOException {
        return readString(path, null);
    }

    public static String readString(Path path, JsonObject staging) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (LogReader r = open(path)) {
            char[] buf = new char[8192];
            int n;
            while ((n = r.counter.read(buf, 0, buf.length)) >= 0) {
                sb.append(buf, 0, n);
            }
            warn(staging, path, r.badBytes());
        }
        return sb.toString();
    }

    /**
     * True when the OS refused to open the file: permission denied, a sharing violation, or a locked file.
     * A corrupt archive or a failure part-way through a read is not a refused open.
     */
    public static boolean isOpenRefused(IOException e) {
        if (e instanceof java.nio.file.AccessDeniedException) {
            return true;
        }
        if (e instanceof java.io.FileNotFoundException) {
            // The JDK also throws this for "No such file" and "Is a directory", which are not refusals.
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
            return msg.contains("denied") || msg.contains("being used") || msg.contains("another process");
        }
        // The reason words below are English only. A localized sharing violation does not match, falls through to
        // "could not finish reading", and still shows plain words. That is accepted.
        if (e instanceof java.nio.file.FileSystemException fse) {
            String reason = fse.getReason() == null ? "" : fse.getReason().toLowerCase(java.util.Locale.ROOT);
            return reason.contains("access") || reason.contains("denied") || reason.contains("permission")
                    || reason.contains("another process") || reason.contains("sharing") || reason.contains("locked");
        }
        return false;
    }

    /** True when the OS refuses to open this file for reading. Any other error behaves as before and is logged. */
    public static boolean cannotOpen(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            return false;
        } catch (IOException e) {
            boolean refused = isOpenRefused(e);
            LOG.log(java.util.logging.Level.WARNING, refused ? "Log file cannot be opened" : "Log file open failed", e);
            return refused;
        } catch (RuntimeException e) {
            LOG.log(java.util.logging.Level.WARNING, "Log file open failed", e);
            return false;
        }
    }

    /** The plain-English warning for a log that could not be read. It names the file, never the folder or the error. */
    public static String unreadableMessage(Path path) {
        String name = path.getFileName() == null ? "a log file" : path.getFileName().toString();
        return RulebookText.say("text.common.log_unreadable", RulebookText.values("file", name));
    }

    /** Records a log that failed part-way (corrupt archive, read error): neutral words, file name only. */
    public static void warnReadIncomplete(JsonObject staging, Path path) {
        String name = path.getFileName() == null ? "a log file" : path.getFileName().toString();
        addOnce(staging, RulebookText.say("text.common.log_read_incomplete", RulebookText.values("file", name)));
    }

    /** Records an unreadable log in {@code staging} once; with no staging document the warning is held for the next collection. */
    public static void warnUnreadable(JsonObject staging, Path path) {
        addOnce(staging, unreadableMessage(path));
    }

    private static void addOnce(JsonObject staging, String msg) {
        if (staging == null) {
            CollectionWarnings.raise(msg);
            return;
        }
        for (var el : CollectionWarnings.getOrCreate(staging)) {
            if (msg.equals(el.getAsString())) {
                return;
            }
        }
        CollectionWarnings.add(staging, msg);
    }

    private static String badBytesMessage(Path path, int badBytes) {
        String name = path.getFileName() == null ? path.toString() : path.getFileName().toString();
        return RulebookText.say("text.common.log_bad_bytes", RulebookText.values("file", name, "count", badBytes));
    }

    /**
     * Records a bad byte count in {@code staging}. With no staging document at hand ({@code staging} null) the
     * count is held for the next collection instead ({@link #warnLater}), so a caller never drops it.
     */
    public static void warn(JsonObject staging, Path path, int badBytes) {
        if (badBytes <= 0) {
            return;
        }
        if (staging == null) {
            warnLater(path, badBytes);
            return;
        }
        String msg = badBytesMessage(path, badBytes);
        for (var el : CollectionWarnings.getOrCreate(staging)) {
            if (msg.equals(el.getAsString())) {
                return;
            }
        }
        CollectionWarnings.add(staging, msg);
    }

    /**
     * For scanners that have no staging document at hand: the bad byte count is held for the next collection
     * ({@link CollectionWarnings#raise}), the same message {@link #warn} writes.
     */
    public static void warnLater(Path path, int badBytes) {
        if (badBytes > 0) {
            CollectionWarnings.raise(badBytesMessage(path, badBytes));
        }
    }

    private static final class CountingReader extends Reader {
        private final InputStream in;
        private final CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder();
        private final ByteBuffer bb = ByteBuffer.allocate(8192);
        private boolean eof;
        private boolean done;
        int bad;

        CountingReader(InputStream in) {
            this.in = in;
            bb.flip();
        }

        @Override
        public int read(char[] cbuf, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (done) {
                return -1;
            }
            CharBuffer out = CharBuffer.wrap(cbuf, off, len);
            while (true) {
                CoderResult r = dec.decode(bb, out, eof);
                if (r.isOverflow()) {
                    break;
                }
                if (r.isUnderflow()) {
                    if (eof) {
                        dec.flush(out);
                        done = true;
                        break;
                    }
                    if (out.position() > off) {
                        break;
                    }
                    bb.compact();
                    int n = in.read(bb.array(), bb.arrayOffset() + bb.position(), bb.remaining());
                    if (n < 0) {
                        eof = true;
                    } else {
                        bb.position(bb.position() + n);
                    }
                    bb.flip();
                    continue;
                }
                if (out.remaining() == 0) {
                    break;
                }
                bad++;
                out.put('�');
                bb.position(bb.position() + r.length());
            }
            int n = out.position() - off;
            return n == 0 && done ? -1 : n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
