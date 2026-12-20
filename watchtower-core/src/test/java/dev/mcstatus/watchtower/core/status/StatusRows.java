package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Test helper: the one status for a list of issue rows and a crash count, with no ops cache. */
public final class StatusRows {

    private StatusRows() {
    }

    public static Status of(JsonArray issues, int unreviewed, boolean rollupEmpty) {
        List<JsonObject> rows = new ArrayList<>();
        if (issues != null) {
            for (JsonElement el : issues) {
                if (el.isJsonObject()) {
                    rows.add(el.getAsJsonObject());
                }
            }
        }
        return StatusProjection.of(new StatusInputs(rows, unreviewed, null, rollupEmpty, 0, null,
                new StatusLimits(50.0, 5), Instant.parse("2026-11-14T12:00:00Z")));
    }
}
