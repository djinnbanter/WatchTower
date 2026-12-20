package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssuesLiveRecordRuleFieldsTest {

    @Test
    void roundTripOmitsRuleFieldsWhenAbsent() {
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("DISK_HIGH").message("Disk is high").build();
        JsonObject json = r.toJson();
        assertFalse(json.has("rule_id"));
        assertFalse(json.has("rule_source"));
        assertFalse(json.has("rule_priority"));
        IssuesLiveRecord back = IssuesLiveRecord.fromJson(json);
        assertEquals("", back.ruleId());
        assertEquals("", back.ruleSource());
        assertEquals(0, back.rulePriority());
        assertEquals(json, back.toJson());
    }

    @Test
    void roundTripKeepsRuleFields() {
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("issue.example.demo")
                .ruleId("issue.example.demo").ruleSource("local").rulePriority(40).build();
        JsonObject json = r.toJson();
        assertEquals("issue.example.demo", json.get("rule_id").getAsString());
        assertEquals("local", json.get("rule_source").getAsString());
        assertEquals(40, json.get("rule_priority").getAsInt());
        IssuesLiveRecord back = IssuesLiveRecord.fromJson(json);
        assertEquals("issue.example.demo", back.ruleId());
        assertEquals("local", back.ruleSource());
        assertEquals(40, back.rulePriority());
        assertTrue(back.toBuilder().build().toJson().has("rule_id"));
    }
}
