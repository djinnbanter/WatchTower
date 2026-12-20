package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookSourcesManifestTest {

    private static final String ID = "crash.world.nbt-corrupt";

    @TempDir
    Path server;

    private LoadedSources sources() throws IOException {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            return RulebookSources.load(server, in);
        }
    }

    @Test
    void manifestListsPausedIds() throws IOException {
        LoadedSources s = sources();
        JsonObject one = RulebookSources.manifestEntry(s, Switches.none(), Map.of(ID, 42L));
        assertEquals("[\"" + ID + "\"]", one.getAsJsonArray("paused_for_time").toString());
        JsonObject none = RulebookSources.manifestEntry(s, Switches.none(), Map.of());
        assertTrue(none.has("paused_for_time"), "the key is always there");
        assertEquals(0, none.getAsJsonArray("paused_for_time").size());
        assertEquals(0, RulebookSources.manifestEntry(s, Switches.none()).getAsJsonArray("paused_for_time").size());
        for (JsonElement e : one.getAsJsonArray("paused_for_time")) {
            assertFalse(e.getAsString().contains("/") || e.getAsString().contains(".yaml"), e.getAsString());
        }
    }

    @Test
    void pausedIdsAreSorted() throws IOException {
        JsonObject o = RulebookSources.manifestEntry(sources(), Switches.none(),
                Map.of("crash.world.nbt-corrupt", 5L, "crash.create.contraption-null-axis", 9L));
        JsonArray a = o.getAsJsonArray("paused_for_time");
        assertEquals(List.of("crash.create.contraption-null-axis", "crash.world.nbt-corrupt"),
                List.of(a.get(0).getAsString(), a.get(1).getAsString()));
    }

    @Test
    void listingNotesAPausedRow() throws IOException {
        List<RuleListing> rows = RulebookSources.listing(sources(), Switches.none(), null, Map.of(ID, 42L));
        RuleListing row = rows.stream().filter(r -> r.id().equals(ID)).findFirst().orElseThrow();
        assertTrue(row.note().contains("paused for about 42 more minutes after slow regex searches"), row.note());
        RuleListing other = rows.stream().filter(r -> !r.id().equals(ID)).findFirst().orElseThrow();
        assertFalse(other.note().contains("paused"));
    }

    @Test
    void localCrashPackIdPassesThroughAsGiven() throws IOException {
        JsonObject o = RulebookSources.manifestEntry(sources(), Switches.none(),
                Map.of("mypack/slow-rule", 5L, ID, 9L));
        JsonArray a = o.getAsJsonArray("paused_for_time");
        assertEquals(List.of(ID, "mypack/slow-rule"), List.of(a.get(0).getAsString(), a.get(1).getAsString()));
    }
}
