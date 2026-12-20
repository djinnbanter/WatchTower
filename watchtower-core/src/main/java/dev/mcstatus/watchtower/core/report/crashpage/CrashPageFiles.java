package dev.mcstatus.watchtower.core.report.crashpage;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Where a crash page lives, when it is stale, and how it reaches the disk. */
public final class CrashPageFiles {

    private CrashPageFiles() {}

    /** {@code crash-x.txt} gives {@code crash-x.html} in the same folder. */
    public static Path pagePathFor(Path crashTxt) {
        String name = crashTxt.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return crashTxt.resolveSibling(base + ".html");
    }

    /**
     * True when the page is missing, damaged, older than this build, written by the dying process, or built from
     * a different {@code .txt} than the one on disk (mtime in epoch seconds, size in bytes).
     */
    public static boolean needsWrite(Path crashTxt) {
        Path page = pagePathFor(crashTxt);
        if (!Files.isRegularFile(page)) {
            return true;
        }
        Optional<CrashPageHtml.Mark> mark;
        try {
            mark = CrashPageHtml.mark(readHead(page));
        } catch (IOException | RuntimeException e) {
            return true;
        }
        if (mark.isEmpty()) {
            return true;
        }
        CrashPageHtml.Mark m = mark.get();
        if (m.source() == CrashPage.Source.DYING) {
            return true;
        }
        // A recovery tool page holds findings a boot page cannot rebuild, so a version bump never rewrites it.
        if (m.version() < CrashPageHtml.VERSION && m.source() != CrashPage.Source.CLI) {
            return true;
        }
        try {
            return m.txtMtimeEpoch() != Files.getLastModifiedTime(crashTxt).toInstant().getEpochSecond()
                    || m.txtSize() != Files.size(crashTxt);
        } catch (IOException e) {
            return true;
        }
    }

    /** The mark sits in the first few hundred bytes, so a scan reads only this much of a page. */
    static final int HEAD_BYTES = 4096;

    private static String readHead(Path page) throws IOException {
        try (InputStream in = Files.newInputStream(page)) {
            return new String(in.readNBytes(HEAD_BYTES), StandardCharsets.UTF_8);
        }
    }

    /**
     * Writes through {@link SafeFiles}: temp file, then move. No fsync, so a dying process cannot hang on the disk.
     * SafeFiles also deletes its own temps older than an hour in this folder.
     */
    public static void writeAtomic(Path target, String html) throws IOException {
        SafeFiles.writeString(target, html, Durability.NO_SYNC);
    }

    /** The crash text, cut at 512 KB. An unreadable file throws {@link UncheckedIOException}. */
    public static String readCrashText(Path crashTxt) {
        try (InputStream in = Files.newInputStream(crashTxt)) {
            byte[] bytes = in.readNBytes(CrashPageHtml.MAX_TEXT_BYTES);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
