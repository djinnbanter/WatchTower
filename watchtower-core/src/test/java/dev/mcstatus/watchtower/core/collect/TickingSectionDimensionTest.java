package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/** B15: the dimension the ticking entity or block was in, read from the "Affected level" section. */
class TickingSectionDimensionTest {

    private static final String BLOCK = "-- Block entity being ticked --\nDetails:\n"
            + "\tName: create:encased_fluid_pipe // com.simibubi.create.X\n"
            + "\tBlock location: World: (812,64,-2210), Section: (at 4,7,2 in 50,4,-139; chunk ...)\n";
    private static final String LEVEL = "\nStacktrace:\n\tat a.b.C.d(C.java:1)\n\n-- Affected level --\nDetails:\n"
            + "\tAll players: 2 total; [ServerPlayer['Someone'/1, l='ServerLevel[world]', x=1.00, y=2.00, z=3.00]]\n"
            + "\tChunk stats: 4838, 601\n\tLevel dimension: minecraft:the_nether\n\tLevel name: world\n";

    @Test
    void blockEntityReadsTheDimensionLine() {
        TickingSection t = TickingSection.parse(BLOCK + LEVEL).orElseThrow();
        assertEquals("minecraft:the_nether", t.dimension());
        assertEquals("minecraft:the_nether", t.toJson().get("dimension").getAsString());
    }

    @Test
    void entityReadsTheDimensionLine() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (x)\n"
                + "\tEntity's Exact location: 10.20, 64.00, -3.70\n" + LEVEL.replace("the_nether", "overworld");
        assertEquals("minecraft:overworld", TickingSection.parse(r).orElseThrow().dimension());
    }

    @Test
    void aModDimensionKeepsItsNamespace() {
        String r = BLOCK + LEVEL.replace("minecraft:the_nether", "twilightforest:twilight_forest");
        assertEquals("twilightforest:twilight_forest", TickingSection.parse(r).orElseThrow().dimension());
    }

    @Test
    void noDimensionLineLeavesItOutOfTheJson() {
        TickingSection t = TickingSection.parse(BLOCK).orElseThrow();
        assertEquals("", t.dimension());
        assertFalse(t.toJson().has("dimension"));
    }

    @Test
    void textThatIsNotADimensionIdIsIgnored() {
        String r = BLOCK + "\n-- Affected level --\nDetails:\n\tLevel dimension: C:\\Users\\someone\\world\n";
        assertEquals("", TickingSection.parse(r).orElseThrow().dimension());
    }

    @Test
    void theDimensionRoundTripsThroughJson() {
        JsonObject o = TickingSection.parse(BLOCK + LEVEL).orElseThrow().toJson();
        TickingSection back = TickingSection.fromJson(o).orElseThrow();
        assertEquals("minecraft:the_nether", back.dimension());
        assertEquals("812, 64, -2210", back.pos());
        assertTrue(TickingSection.fromJson(TickingSection.parse(BLOCK).orElseThrow().toJson()).orElseThrow()
                .dimension().isEmpty());
    }
}
