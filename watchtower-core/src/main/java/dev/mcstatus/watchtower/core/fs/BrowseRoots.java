package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The folders the dashboard file browser may open: the server folder and the backup folders as
 * they stood at boot. A BACKUP_DIRS change reaches the browser only after a restart.
 */
public final class BrowseRoots {

    private final String serverDir;
    private final JsonObject rootsPayload;
    private final List<String> allowed;

    private BrowseRoots(String serverDir, JsonObject rootsPayload) {
        this.serverDir = serverDir;
        this.rootsPayload = rootsPayload;
        this.allowed = List.copyOf(FsBrowseService.rootPathsFrom(rootsPayload));
    }

    /** Take the roots now. Call once at boot and keep the result. */
    public static BrowseRoots atBoot(String serverDir, ReportConfig config) {
        return new BrowseRoots(serverDir, FsBrowseService.listRoots(serverDir, config, null));
    }

    /**
     * The server folder alone. Used when the roots could not be read at boot: it stays this way until restart, and
     * BACKUP_DIRS is never read later.
     */
    public static BrowseRoots serverFolderOnly(String serverDir) {
        return new BrowseRoots(serverDir, FsBrowseService.listServerFolderOnly(serverDir));
    }

    public JsonObject rootsPayload() {
        return rootsPayload.deepCopy();
    }

    /** List a folder. Throws when its real path is not under one of the boot roots. */
    public JsonObject list(String path) throws IOException {
        return FsBrowseService.listDirectory(resolve(path), allowed);
    }

    private String resolve(String path) {
        if (serverDir == null || path == null || path.isBlank() || path.contains("..")) {
            return path;
        }
        java.nio.file.Path candidate = Path.of(path);
        if (candidate.isAbsolute()) {
            return path;
        }
        return Path.of(serverDir).resolve(candidate).normalize().toString();
    }
}
