package dev.mcstatus.watchtower.core.collect.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** The player count in the staging document: no key when no source knows it (B1). */
class StagingBuilderTest {

    @Test
    void noPlayerKeyWhenNoPlayerSourceExists() {
        JsonObject mc = new JsonObject();
        StagingBuilder.applyPlayers(mc, new JsonObject(), null, null);
        assertFalse(mc.has("players_online_now"), "no source, so no count");

        JsonObject withTps = new JsonObject();
        StagingBuilder.applyPlayers(withTps, new JsonObject(),
                JsonParser.parseString("{\"players_online\":0}").getAsJsonObject(), null);
        assertTrue(withTps.has("players_online_now"));
        assertEquals(0, withTps.get("players_online_now").getAsInt());

        JsonObject withList = new JsonObject();
        StagingBuilder.applyPlayers(withList, new JsonObject(), null,
                JsonParser.parseString("{\"players\":[{\"name\":\"Ann\"},{\"name\":\"Bob\"}]}").getAsJsonObject());
        assertEquals(2, withList.get("players_online_now").getAsInt());
    }
}
