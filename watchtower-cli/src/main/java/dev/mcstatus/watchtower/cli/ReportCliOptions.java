package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.report.engine.ReportPreset;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * CLI options for {@code watchtower report}.
 */
final class ReportCliOptions {

    static final CliArgs SPEC = CliArgs.spec("report")
            .flag("--server", true, "Server directory (default: current directory)")
            .flag("--preset", true, "quick | full | panel (default: full)")
            .flag("--lookback", true, "Override lookback hours")
            .flag("--incremental", false, "Force incremental window")
            .flag("--no-incremental", false, "Force full window")
            .flag("--out", true, "Where to write the report")
            .flag("--into-live", false, "Write into the server folder's own report files")
            .build();

    private final Path serverDir;
    private final ReportPreset preset;
    private final Integer lookbackHours;
    private final Boolean incremental;
    private final Path out;
    private final boolean intoLive;

    private ReportCliOptions(
            Path serverDir,
            ReportPreset preset,
            Integer lookbackHours,
            Boolean incremental,
            Path out,
            boolean intoLive) {
        this.serverDir = serverDir;
        this.preset = preset;
        this.lookbackHours = lookbackHours;
        this.incremental = incremental;
        this.out = out;
        this.intoLive = intoLive;
    }

    Path serverDir() {
        return serverDir;
    }

    ReportPreset preset() {
        return preset;
    }

    Integer lookbackHours() {
        return lookbackHours;
    }

    Boolean incremental() {
        return incremental;
    }

    /** The folder given with {@code --out}, or null for the default under {@code watchtower/cli/}. */
    Path out() {
        return out;
    }

    /** True with {@code --into-live}: write the live report files, as the CLI did before. */
    boolean intoLive() {
        return intoLive;
    }

    static ReportCliOptions parse(String[] args, int startIndex) {
        CliArgs.Parsed p = SPEC.parse(Arrays.copyOfRange(args, startIndex, args.length));
        if (p.help()) {
            throw new HelpRequested();
        }
        Path server = p.has("--server")
                ? Path.of(p.value("--server")).toAbsolutePath().normalize()
                : Paths.get(".").toAbsolutePath().normalize();
        ReportPreset preset = ReportPreset.FULL;
        if (p.has("--preset")) {
            try {
                preset = ReportPreset.parse(p.value("--preset"));
            } catch (IllegalArgumentException e) {
                throw new CliUsageException(e.getMessage());
            }
        }
        Integer lookback = p.integer("--lookback");
        Path out = p.has("--out") ? Path.of(p.value("--out")).toAbsolutePath().normalize() : null;
        boolean intoLive = p.has("--into-live");
        Boolean incremental = null;
        if (p.has("--incremental")) {
            incremental = true;
        }
        if (p.has("--no-incremental")) {
            incremental = false;
        }

        if (intoLive && out != null) {
            throw new CliUsageException("Use either --out or --into-live, not both.");
        }
        return new ReportCliOptions(server, preset, lookback, incremental, out, intoLive);
    }

    static final class HelpRequested extends RuntimeException {
    }
}
