package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OpsDiffTest {

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void identicalDocumentsGiveEmptyChangeSet() {
        JsonObject doc = obj("{\"a\":{\"x\":1},\"b\":[1,2],\"c\":3}");
        OpsDiff.OpsChangeSet set = OpsDiff.between(doc, obj(doc.toString()));
        assertTrue(set.isEmpty());
        assertNull(set.keyOrder());
    }

    @Test
    void changedSectionIsUpsertedUntouchedIsNot() {
        OpsDiff.OpsChangeSet set =
                OpsDiff.between(obj("{\"a\":{\"x\":1},\"b\":{\"y\":2}}"), obj("{\"a\":{\"x\":9},\"b\":{\"y\":2}}"));
        assertEquals(Set.of("a"), set.upserts().keySet());
        assertTrue(set.deletes().isEmpty());
        assertNull(set.keyOrder());
        assertFalse(set.isEmpty());
    }

    @Test
    void removedKeyIsDeleted() {
        OpsDiff.OpsChangeSet set = OpsDiff.between(obj("{\"a\":{\"x\":1},\"b\":2}"), obj("{\"a\":{\"x\":1}}"));
        assertEquals(List.of("b"), List.copyOf(set.deletes()));
        assertTrue(set.upserts().isEmpty());
        assertEquals(List.of("a"), set.keyOrder());
    }

    @Test
    void newKeyAtEndChangesOrder() {
        OpsDiff.OpsChangeSet set =
                OpsDiff.between(obj("{\"a\":{\"x\":1},\"b\":{\"y\":2}}"), obj("{\"a\":{\"x\":1},\"b\":{\"y\":2},\"c\":{}}"));
        assertEquals(Set.of("c"), set.upserts().keySet());
        assertEquals(List.of("a", "b", "c"), set.keyOrder());
    }

    @Test
    void reorderOnlyChangesOrder() {
        OpsDiff.OpsChangeSet set =
                OpsDiff.between(obj("{\"a\":{\"x\":1},\"b\":{\"y\":2}}"), obj("{\"b\":{\"y\":2},\"a\":{\"x\":1}}"));
        assertTrue(set.upserts().isEmpty());
        assertTrue(set.deletes().isEmpty());
        assertEquals(List.of("b", "a"), set.keyOrder());
        assertFalse(set.isEmpty());
    }

    @Test
    void numberTextDifferenceCounts() {
        OpsDiff.OpsChangeSet set = OpsDiff.between(obj("{\"n\":1}"), obj("{\"n\":1.0}"));
        assertEquals(Set.of("n"), set.upserts().keySet());
    }

    @Test
    void placementChangeIsUpsert() {
        OpsDiff.OpsChangeSet set = OpsDiff.between(obj("{\"k\":{\"a\":1}}"), obj("{\"k\":\"text\"}"));
        assertEquals(Set.of("k"), set.upserts().keySet());
    }

    @Test
    void placementOf() {
        assertEquals(OpsDiff.Placement.ISSUES_TABLE, OpsDiff.placementOf("issues_live", JsonParser.parseString("[]")));
        assertEquals(OpsDiff.Placement.SECTION, OpsDiff.placementOf("issues_live", JsonParser.parseString("{}")));
        assertEquals(OpsDiff.Placement.META, OpsDiff.placementOf("k", JsonParser.parseString("\"3\"")));
        assertEquals(OpsDiff.Placement.META, OpsDiff.placementOf("k", JsonParser.parseString("3")));
        assertEquals(OpsDiff.Placement.META, OpsDiff.placementOf("k", JsonParser.parseString("true")));
        assertEquals(OpsDiff.Placement.SECTION, OpsDiff.placementOf("incident_stories", JsonParser.parseString("[]")));
    }
}
