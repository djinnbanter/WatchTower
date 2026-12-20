package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookKeys;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSignature;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * What the command line needs to turn a server folder into findings: the rulebook that is installed on that server,
 * the fact supply and the report pipeline over both. The mod builds the same pieces at boot.
 *
 * <p>The CLI answers the way the dashboard does. {@code RULEBOOK_SOURCE} in {@code watchtower.conf} (read with the
 * same reader the mod uses) decides whether the installed official copy is used at all, and the rule switches saved
 * in the state file are applied, and the limits set in {@code watchtower.conf} reach the resolver. The state is only
 * read, never written.
 *
 * <p>The installed official copy is used only when its signature checks out against the keys shipped in the jar,
 * the way the download checks it. The file is read once: the bytes that are checked are the bytes that are loaded.
 * When the check fails, the CLI falls back to the built-in book and says so once on stderr.
 */
public final class CliRuntime {

    /** Reads one file. A seam so a test can hand the CLI other bytes than the disk holds. */
    interface FileReader {
        byte[] read(Path file) throws IOException;
    }

    /**
     * The regex clock says once per JVM which clock it uses, at INFO. The CLI sets up no logging, so that line would
     * reach stderr on every run and tell a CLI user nothing. Held here so a GC cannot reset the level.
     */
    private static final java.util.logging.Logger REGEX_CLOCK_LOG =
            java.util.logging.Logger.getLogger("dev.mcstatus.watchtower.core.rulebook.RegexClock");

    private final Findings findings;

    private CliRuntime(Findings findings) {
        this.findings = findings;
    }

    public static CliRuntime forServer(Path serverDir) {
        return forServer(serverDir, WatchtowerFiles.state(serverDir), RulebookKeys.fromClasspath(), System.err);
    }

    /** {@code stateFile} is the state to read the rule switches from: the copy a report works on, or the live one. */
    public static CliRuntime forServer(Path serverDir, Path stateFile) {
        return forServer(serverDir, stateFile, RulebookKeys.fromClasspath(), System.err);
    }

    public static CliRuntime forServer(Path serverDir, List<byte[]> publicKeys, PrintStream err) {
        return forServer(serverDir, WatchtowerFiles.state(serverDir), publicKeys, err);
    }

    public static CliRuntime forServer(Path serverDir, Path stateFile, List<byte[]> publicKeys, PrintStream err) {
        return forServer(serverDir, stateFile, publicKeys, err, Files::readAllBytes);
    }

    static CliRuntime forServer(Path serverDir, Path stateFile, List<byte[]> publicKeys, PrintStream err,
                                FileReader reader) {
        return forServer(serverDir, stateFile, publicKeys, err, reader, CliVersion.current());
    }

    /** Same, with the WatchTower version the official copy's range is checked against (R15 D9; blank skips it). */
    static CliRuntime forServer(Path serverDir, Path stateFile, List<byte[]> publicKeys, PrintStream err,
                                FileReader reader, String jarVersion) {
        quietRegexClock();
        RulebookService service = RulebookService.builtin();
        LoadedSources loaded = RulebookSources.load(serverDir, RulebookService.builtinResourceStream(), jarVersion,
                publicKeys);
        boolean useOfficial = RulebookUpdate.officialEnabled(serverDir);
        if (useOfficial) {
            loaded = new LoadedSources(loaded.builtin(),
                    checkedOfficial(serverDir, publicKeys, err, reader, jarVersion));
        }
        StateStore state = stateFile == null ? null : StorageHandles.stateView(stateFile);
        service.swap(RulebookSources.mergeWith(loaded, null, state, new RebuildInputs(useOfficial, Map.of())));
        service.useConf(readConf(serverDir));
        service.markLive();
        return new CliRuntime(Findings.live(service));
    }

    /**
     * The server's watchtower.conf, read once, so the limits follow it the way the mod's do. A missing file is an
     * empty conf; so is one that cannot be read, as at the mod's boot.
     */
    private static WatchtowerConf readConf(Path serverDir) {
        try {
            return WatchtowerConf.read(WatchtowerFiles.conf(serverDir));
        } catch (IOException | RuntimeException e) {
            return WatchtowerConf.empty();
        }
    }

    /**
     * Keeps the regex clock's INFO line off the terminal. Its warnings still show. {@link DrCliMain} calls it first
     * thing, before any command loads a rulebook; {@link #forServer} calls it too for other callers.
     */
    static void quietRegexClock() {
        java.util.logging.Level level = REGEX_CLOCK_LOG.getLevel();
        if (level == null || level.intValue() < java.util.logging.Level.WARNING.intValue()) {
            REGEX_CLOCK_LOG.setLevel(java.util.logging.Level.WARNING);
        }
    }

    public Findings findings() {
        return findings;
    }

    public Function<FactInputs, FactSet> factSupply() {
        return FactSupply::build;
    }

    public ReportPipeline pipeline() {
        return new ReportPipeline(findings, factSupply());
    }

    /**
     * The official copy loaded from the bytes that were verified, or an empty book (with one stderr line) when the
     * copy fails the check. No copy at all is not a problem: the built-in book runs alone.
     */
    private static LoadResult checkedOfficial(Path serverDir, List<byte[]> keys, PrintStream err, FileReader reader,
                                              String jarVersion) {
        Path copy = RulebookSources.officialCopy(serverDir);
        if (copy == null) {
            return noBook();
        }
        String problem;
        try {
            Path sigFile = RulebookSources.officialSignature(serverDir);
            if (sigFile == null) {
                problem = "the installed rulebook has no signature file.";
            } else {
                byte[] gz = reader.read(copy);
                byte[] raw = RulebookSignature.decodeHex(
                        new String(Files.readAllBytes(sigFile), StandardCharsets.UTF_8));
                if (!RulebookSignature.verify(gz, raw, keys)) {
                    problem = "the installed rulebook signature does not match.";
                } else {
                    LoadResult official = RulebookLoader.loadBundle(new ByteArrayInputStream(gz), Source.OFFICIAL);
                    boolean broken = official.diagnostics().stream()
                            .anyMatch(d -> d.level() == Diagnostic.Level.ERROR);
                    // The WatchTower range, checked on the verified bytes, as the server checks it at load (R15 D9).
                    String refused = RulebookSources.rangeRefusal(official.book(), jarVersion);
                    if (!broken && refused != null) {
                        err.println("Rulebook: " + refused + " Using the built-in rulebook.");
                        return noBook();
                    }
                    if (!broken) {
                        return official;
                    }
                    problem = "the installed rulebook did not load.";
                }
            }
        } catch (IOException | RuntimeException e) {
            problem = "the installed rulebook could not be checked.";
        }
        err.println("Rulebook: " + problem + " Using the built-in rulebook.");
        return noBook();
    }

    private static LoadResult noBook() {
        return new LoadResult(new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of()), List.of());
    }
}
