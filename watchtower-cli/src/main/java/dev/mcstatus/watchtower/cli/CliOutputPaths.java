package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.Path;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Where each command writes by default, and the one place that refuses a folder inside {@code mods/}.
 * The mod never reads {@code watchtower/cli/}.
 */
final class CliOutputPaths {

    static final String CLI_DIR = "cli";
    static final String DR_DIR = "dr";
    static final String INSIDE_MODS = "The output folder cannot be inside mods/. Pick another folder.";

    static final String INSIDE_LIVE = "The output folder cannot be the server's watchtower/ folder or inside it"
            + " (watchtower/cli/ and watchtower/dr/ are fine). Pick another folder.";

    private static final DateTimeFormatter STAMP = Times.pattern("yyyyMMdd-HHmmss");

    private CliOutputPaths() {
    }

    /** {@code <server>/watchtower/cli/report-<yyyyMMdd-HHmmss>/}. */
    static Path reportDefault(Path serverDir, Clock clock) {
        return cliRoot(serverDir).resolve("report-" + stamp(clock));
    }

    /** {@code <server>/watchtower/cli/forensics-<yyyyMMdd-HHmmss>/}. */
    static Path forensicsDefault(Path serverDir, Clock clock) {
        return cliRoot(serverDir).resolve("forensics-" + stamp(clock));
    }

    /** {@code <server>/watchtower/dr/}. */
    static Path drDefault(Path serverDir) {
        return WatchtowerFiles.root(serverDir).resolve(DR_DIR);
    }

    /**
     * Throws {@link CliUsageException} when {@code out} resolves to {@code <server>/mods} or anything under it.
     * The path is normalised first, so {@code mods/../out} is allowed.
     */
    static void refuseInsideMods(Path serverDir, Path out) {
        Path mods = serverDir.toAbsolutePath().normalize().resolve("mods");
        if (out.toAbsolutePath().normalize().startsWith(mods)) {
            throw new CliUsageException(INSIDE_MODS);
        }
    }

    /**
     * Throws {@link CliUsageException} when {@code out} is the server's own {@code watchtower/} folder or inside it,
     * except {@code watchtower/cli/} and {@code watchtower/dr/} and below. The live reports, state and ops cache sit in that folder.
     * The path is normalised first.
     */
    static void refuseLiveFolder(Path serverDir, Path out) {
        Path live = WatchtowerFiles.root(serverDir).toAbsolutePath().normalize();
        Path target = out.toAbsolutePath().normalize();
        if (target.startsWith(live) && !target.startsWith(live.resolve(CLI_DIR))
                && !target.startsWith(live.resolve(DR_DIR))) {
            throw new CliUsageException(INSIDE_LIVE);
        }
    }

    private static Path cliRoot(Path serverDir) {
        return WatchtowerFiles.root(serverDir).resolve(CLI_DIR);
    }

    private static String stamp(Clock clock) {
        return ZonedDateTime.now(clock).format(STAMP);
    }
}
