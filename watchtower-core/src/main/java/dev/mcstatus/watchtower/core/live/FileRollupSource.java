package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.List;

/** Reads rollups straight from the file, the way the recovery CLI does when no server is running. */
final class FileRollupSource implements RollupSource {

    private final Path rollupsPath;

    FileRollupSource(Path rollupsPath) {
        this.rollupsPath = rollupsPath;
    }

    @Override
    public List<JsonObject> rollupsForHours(int hours) {
        return PerformanceRollupWriter.loadRowsFromFile(rollupsPath, hours);
    }

    @Override
    public JsonObject rollupSummary(int hours) {
        return PerformanceRollupWriter.summarizeFromFile(rollupsPath, hours);
    }
}
