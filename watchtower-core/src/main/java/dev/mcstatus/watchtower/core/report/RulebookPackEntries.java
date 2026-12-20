package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.support.SupportBundlePackager;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What a support pack or recovery bundle carries about the rulebook: the manifest entry and, when the server
 * has an official copy on disk, that copy and its signature file as they are. The admin's local rule files
 * are never packed; the manifest lists only their id, state, note and a hash.
 */
public final class RulebookPackEntries {

    /** Where the official copy sits inside a pack. The DR viewer looks for exactly this path. */
    public static final String ZIP_COPY = "rulebook/current/rulebook.json.gz";
    public static final String ZIP_SIGNATURE = ZIP_COPY + ".sig";

    private RulebookPackEntries() {
    }

    /** {@code manifest} goes under the key {@code rulebook}; {@code files} are (zip name, file) pairs. */
    public record Pack(JsonObject manifest, List<SupportBundlePackager.ExtraEntry> files) {
    }

    /**
     * Reads the rulebook sources of this server and its saved switches. The switches are read, never written.
     * Never throws: a rulebook that cannot be read gives no entry.
     */
    public static Pack read(Path serverDir, StateStore state) {
        return read(serverDir, state, dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath());
    }

    /** Same, with the keys the official copy's signature is checked against (R15 T13, D29). Null keys refuse it. */
    public static Pack read(Path serverDir, StateStore state, List<byte[]> publicKeys) {
        return read(serverDir, state, publicKeys, null);
    }

    /**
     * Same, and checks the official copy's WatchTower range against {@code jarVersion}, as the main load does (R15
     * D9, D18, D33). A null or blank version skips that check; out of range, the manifest shows no official copy.
     */
    public static Pack read(Path serverDir, StateStore state, List<byte[]> publicKeys, String jarVersion) {
        if (serverDir == null) {
            return null;
        }
        try (InputStream builtin = RulebookService.builtinResourceStream()) {
            // The manifest describes the book that would run, so the official copy is signature-checked (R15 D25).
            LoadedSources sources = RulebookSources.load(serverDir, builtin, jarVersion, publicKeys);
            Switches switches = RulebookSources.switchesFrom(state);
            JsonObject manifest = RulebookSources.manifestEntry(sources, switches,
                    dev.mcstatus.watchtower.core.rulebook.RulePauses.now());
            List<SupportBundlePackager.ExtraEntry> files = new ArrayList<>();
            Path copy = RulebookSources.officialCopy(serverDir);
            if (copy != null) {
                files.add(SupportBundlePackager.ExtraEntry.file(ZIP_COPY, copy));
                Path sig = RulebookSources.officialSignature(serverDir);
                if (sig != null) {
                    files.add(SupportBundlePackager.ExtraEntry.file(ZIP_SIGNATURE, sig));
                }
            }
            return new Pack(manifest, files);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
