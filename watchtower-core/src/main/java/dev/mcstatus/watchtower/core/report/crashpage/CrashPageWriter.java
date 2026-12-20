package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Writes the HTML page beside each crash {@code .txt}. Never deletes a crash page or a crash file. */
public final class CrashPageWriter {

    private CrashPageWriter() {}

    /** What one healthy-boot pass did. */
    public record Result(int written, int skipped, List<String> failedFiles) {}

    private static volatile boolean processCrashed;

    /** Set by the dying-process path. A JVM that has crashed must not rewrite the dying page as a boot page. */
    public static void markProcessCrashed() {
        processCrashed = true;
    }

    public static boolean processCrashed() {
        return processCrashed;
    }

    /** Test hook. */
    public static void resetProcessCrashedForTest() {
        processCrashed = false;
    }

    /** Test seam for {@code writtenAt}. */
    static Clock clock = Clock.systemUTC();

    /**
     * Writes up to {@code budget} stale pages, newest {@code .txt} first. The snapshot comes from the old page's
     * embedded row, else from the matching row in {@code latestFactsOrNull}, else there is none.
     */
    public static Result writeForBoot(Path serverDir, JsonObject latestFactsOrNull, int budget) {
        return writeForBoot(serverDir, latestFactsOrNull, budget, Map.of());
    }

    /** As above, with a plain facts object. */
    public static Result writeForBoot(Path serverDir, JsonObject latestFactsOrNull, int budget,
                                      Map<String, String> familyByKind) {
        return writeForBoot(serverDir, () -> latestFactsOrNull, budget, familyByKind);
    }

    /**
     * As above. {@code familyByKind} is the live rulebook's crash kind to family map, the one the Crashes tab uses.
     * {@code factsSupplier} is called at most once, and only when a page needs a snapshot from the facts.
     * Returns without writing when this JVM has already crashed.
     */
    public static Result writeForBoot(Path serverDir, Supplier<JsonObject> factsSupplier, int budget,
                                      Map<String, String> familyByKind) {
        return writeForBoot(serverDir, factsSupplier, budget, familyByKind, null);
    }

    /** As above. {@code hostMemorySteps} end the fix plan of a memory crash (null leaves the plans as they were). */
    public static Result writeForBoot(Path serverDir, Supplier<JsonObject> factsSupplier, int budget,
                                      Map<String, String> familyByKind, List<String> hostMemorySteps) {
        if (processCrashed) {
            return new Result(0, 0, List.of());
        }
        JsonObject latestFactsOrNull = null;
        boolean factsLoaded = false;
        int written = 0;
        int skipped = 0;
        List<String> failed = new ArrayList<>();
        Path dir = serverDir.resolve("crash-reports");
        List<Path> txts = new ArrayList<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> s = Files.list(dir)) {
                s.filter(p -> p.getFileName().toString().endsWith(".txt")).forEach(txts::add);
            } catch (IOException | RuntimeException e) {
                return new Result(0, 0, List.of(dir.getFileName().toString()));
            }
        }
        txts.sort(Comparator.comparingLong(CrashPageWriter::mtimeMillis).reversed()
                .thenComparing(p -> p.getFileName().toString()));
        for (Path txt : txts) {
            if (written >= budget) {
                break;
            }
            try {
                if (!CrashPageFiles.needsWrite(txt)) {
                    skipped++;
                    continue;
                }
                JsonObject row = CrashMtimeScanner.headRow(txt, serverDir.toString(), familyByKind, hostMemorySteps);
                JsonObject pre = oldPreCrash(txt);
                if (pre == null) {
                    if (!factsLoaded) {
                        factsLoaded = true;
                        try {
                            latestFactsOrNull = factsSupplier == null ? null : factsSupplier.get();
                        } catch (RuntimeException e) {
                            latestFactsOrNull = null;
                        }
                    }
                    pre = factsPreCrash(latestFactsOrNull, txt.getFileName().toString());
                }
                if (pre != null) {
                    row.add("pre_crash", pre);
                }
                write(txt, row, CrashPage.Source.BOOT);
                written++;
            } catch (IOException | RuntimeException e) {
                failed.add(txt.getFileName().toString());
            }
        }
        return new Result(written, skipped, List.copyOf(failed));
    }

    /**
     * The dying-process write: one page with source {@code dying}. Catches every {@code Throwable} and never
     * throws. {@code preCrashOrNull} is added to the row as {@code pre_crash}.
     */
    public static void writeDying(Path crashTxt, Path serverDir, JsonObject preCrashOrNull) {
        writeDying(crashTxt, serverDir, preCrashOrNull, Map.of());
    }

    /** As above, with the crash kind to family map. */
    public static void writeDying(Path crashTxt, Path serverDir, JsonObject preCrashOrNull,
                                  Map<String, String> familyByKind) {
        try {
            JsonObject row = CrashMtimeScanner.headRow(crashTxt, serverDir.toString(), familyByKind);
            if (preCrashOrNull != null) {
                row.add("pre_crash", preCrashOrNull);
            }
            write(crashTxt, row, CrashPage.Source.DYING);
        } catch (Throwable ignored) {
            // A missing page is not a second crash.
        }
    }

    public static boolean hasPage(Path crashTxt) {
        return Files.isRegularFile(CrashPageFiles.pagePathFor(crashTxt));
    }

    private static void write(Path txt, JsonObject row, CrashPage.Source source) throws IOException {
        String text = CrashPageFiles.readCrashText(txt);
        long mtime = Files.getLastModifiedTime(txt).toInstant().getEpochSecond();
        long size = Files.size(txt);
        CrashPage page = new CrashPage(row, text, mtime, size, source, Instant.now(clock), null);
        CrashPageFiles.writeAtomic(CrashPageFiles.pagePathFor(txt), CrashPageHtml.render(page));
    }

    private static long mtimeMillis(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static JsonObject oldPreCrash(Path txt) {
        try {
            Path page = CrashPageFiles.pagePathFor(txt);
            if (!Files.isRegularFile(page)) {
                return null;
            }
            Optional<JsonObject> row = CrashPageHtml.embeddedRow(Files.readString(page, StandardCharsets.UTF_8));
            return row.map(CrashPageWriter::preOf).orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static JsonObject preOf(JsonObject row) {
        JsonElement pre = row.get("pre_crash");
        return pre != null && pre.isJsonObject() ? pre.getAsJsonObject() : null;
    }

    private static JsonObject factsPreCrash(JsonObject facts, String fileName) {
        if (facts == null) {
            return null;
        }
        JsonElement optional = facts.get("optional");
        if (optional == null || !optional.isJsonObject()) {
            return null;
        }
        JsonElement rows = optional.getAsJsonObject().get("crash_summaries");
        if (rows == null || !rows.isJsonArray()) {
            return null;
        }
        for (JsonElement el : rows.getAsJsonArray()) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject r = el.getAsJsonObject();
            JsonElement f = r.get("file");
            if (f != null && f.isJsonPrimitive() && baseName(f.getAsString()).equals(fileName)) {
                return preOf(r);
            }
        }
        return null;
    }

    private static String baseName(String s) {
        int i = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        return i >= 0 ? s.substring(i + 1) : s;
    }
}
