package dev.mcstatus.watchtower.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Parsed CLI options for the {@code dr} subcommand.
 */
final class DrOptions {

    static final int DEFAULT_MINUTES = 1440;
    private static final int MIN_MINUTES = 1;
    private static final int MAX_MINUTES = 1440;

    static final CliArgs SPEC = CliArgs.spec("dr")
            .flag("--server", true, "Server folder (auto when run from mods/)")
            .flag("--minutes", true, "Log fallback window in minutes (default 1440)")
            .flag("--out", true, "Write the zip to this folder or .zip path on the host")
            .build();

    private final String serverDir;
    private final int minutes;
    private final Path outputDir;
    private final Path zipFile;
    private final boolean outExplicit;

    DrOptions(String serverDir, int minutes, Path outputDir, Path zipFile, boolean outExplicit) {
        this.serverDir = serverDir;
        this.minutes = minutes;
        this.outputDir = outputDir;
        this.zipFile = zipFile;
        this.outExplicit = outExplicit;
    }

    String serverDir() {
        return serverDir;
    }

    int minutes() {
        return minutes;
    }

    Path outputDir() {
        return outputDir;
    }

    /**
     * When set, bundle is written to this exact path; otherwise {@link DrBundlePackager} picks a timestamped name in {@link #outputDir()}.
     */
    Path zipFile() {
        return zipFile;
    }

    boolean outExplicit() {
        return outExplicit;
    }

    static DrOptions parse(String[] args, int startIndex) {
        CliArgs.Parsed p = SPEC.parse(Arrays.copyOfRange(args, startIndex, args.length));
        if (p.help()) {
            throw new HelpRequested();
        }
        String serverDir = p.value("--server");
        Integer given = p.integer("--minutes", MIN_MINUTES, MAX_MINUTES);
        int minutes = given != null ? given : DEFAULT_MINUTES;
        String outArg = p.value("--out");
        boolean outExplicit = p.has("--out");

        if (serverDir == null || serverDir.isBlank()) {
            serverDir = inferServerFromCwd();
        }
        if (serverDir == null || serverDir.isBlank()) {
            throw new IllegalArgumentException(
                    "Could not infer server directory — run from server/mods/ or pass --server <path>");
        }

        Path serverPath = Path.of(serverDir).toAbsolutePath().normalize();
        Path outputDir;
        Path zipFile = null;
        if (outArg == null || outArg.isBlank()) {
            outputDir = CliOutputPaths.drDefault(serverPath);
        } else {
            Path outPath = Path.of(outArg).toAbsolutePath().normalize();
            CliOutputPaths.refuseInsideMods(serverPath, outPath);
            CliOutputPaths.refuseLiveFolder(serverPath, outPath);
            if (isZipPath(outPath)) {
                zipFile = outPath;
                Path parent = outPath.getParent();
                outputDir = parent != null ? parent : Path.of("").toAbsolutePath().normalize();
            } else {
                outputDir = outPath;
            }
        }

        return new DrOptions(serverPath.toString(), minutes, outputDir, zipFile, outExplicit);
    }

    private static boolean isZipPath(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".zip");
    }

    /**
     * When cwd is {@code mods/}, server root is the parent directory.
     */
    static String inferServerFromCwd() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (!Files.isDirectory(cwd)) {
            return null;
        }
        String fileName = cwd.getFileName().toString();
        if ("mods".equalsIgnoreCase(fileName)) {
            Path parent = cwd.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                return parent.toString();
            }
        }
        return null;
    }

    static final class HelpRequested extends RuntimeException {
    }
}
