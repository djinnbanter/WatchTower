package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Keeps the crash scan write in step with reviews that land while it runs. */
public final class CrashAckSync {

    /** Test seam: runs between the scan's ack read and its save, where a late ack would otherwise be lost. */
    public static volatile Runnable afterAckReadHook;

    private CrashAckSync() {
    }

    static void afterAckRead() {
        Runnable hook = afterAckReadHook;
        if (hook != null) {
            hook.run();
        }
    }

    /**
     * An ack that landed after the scan read the review map already ran its own re-stamp on the old block, so the
     * scan's save may have written stale flags. When the map moved, stamp again from the current one.
     */
    static JsonObject recheck(OpsStore store, Path statePath, JsonObject usedAcks, JsonObject saved) throws IOException {
        if (usedAcks.equals(StateManager.getAcknowledgedCrashes(statePath))) {
            return saved;
        }
        return ReviewWriters.applyCrashAcks(store, statePath);
    }

    /** Newest crash first by mtime (stable), so "latest" is the newest whatever order the scan walked the folder in. */
    static JsonArray sortNewestFirst(JsonArray rows) {
        List<JsonObject> list = new ArrayList<>();
        for (JsonElement el : rows) {
            if (el.isJsonObject()) {
                list.add(el.getAsJsonObject());
            }
        }
        list.sort((a, b) -> Long.compare(CrashAckStamp.mtimeOf(b), CrashAckStamp.mtimeOf(a)));
        JsonArray out = new JsonArray();
        list.forEach(out::add);
        return out;
    }
}
