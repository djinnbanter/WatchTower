package dev.mcstatus.watchtower.core.rulebook;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** LL3 T10: a rule can stay quiet when another rule is raised in the same round, even from another bag. */
class SuppressIfRaisedTest {

    private static final String JOIN = "\"join_clinic\":{\"entries\":[{\"key\":\"|Steve|a\",\"player\":\"Steve\","
            + "\"missing\":[{\"mod_id\":\"a\"}]}]}";
    private static final String LUCKPERMS = "\"silent_fails\":{\"entries\":[{\"kind\":\"known.luckperms-capability\","
            + "\"severity\":\"warning\",\"mod_id\":\"luckperms\",\"key\":\"known.luckperms-capability|luckperms\","
            + "\"title\":\"LuckPerms\"}]}";

    private static boolean unknown(List<IssuesLiveRecord> rows) {
        return rows.stream().anyMatch(r -> "issue.join.unknown".equals(r.ruleId()));
    }

    private static boolean luckperms(List<IssuesLiveRecord> rows) {
        return rows.stream().anyMatch(r -> "issue.join.luckperms-capability".equals(r.ruleId()));
    }

    @Test
    void unknownJoinHeldWhenLuckpermsRaised() {
        List<IssuesLiveRecord> rows = raise(cache("{" + JOIN + "," + LUCKPERMS + "}"));
        assertTrue(luckperms(rows), "luckperms row is written: " + rows.stream().map(IssuesLiveRecord::ruleId).toList());
        assertFalse(unknown(rows), "unknown join row is held back");
    }

    @Test
    void unknownJoinRaisedAlone() {
        List<IssuesLiveRecord> rows = raise(cache("{" + JOIN + "}"));
        assertTrue(unknown(rows));
        assertFalse(luckperms(rows));
    }

    @Test
    void orderDoesNotMatter() {
        List<IssuesLiveRecord> rows = raise(cache("{" + LUCKPERMS + "," + JOIN + "}"));
        assertTrue(luckperms(rows));
        assertFalse(unknown(rows));
    }

    private static List<Diagnostic> errors(String extra) {
        String yaml = "id: issue.lag.mspt-high\nshows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\npriority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\nresult: { severity: warning }\n"
                + "text: { summary: Tick lag detected }\n" + extra;
        return RulebookSchema.check(new Yaml().compose(new StringReader(yaml)), "rules/test.yaml", FactCatalogue.builtin())
                .stream().filter(d -> d.level() == Level.ERROR).toList();
    }

    @Test
    void schemaRejectsSelfAndBadIds() {
        assertEquals(List.of(), errors("suppress_if_raised: [issue.disk.high]\n"));
        assertFalse(errors("suppress_if_raised: [issue.lag.mspt-high]\n").isEmpty(), "self id");
        assertFalse(errors("suppress_if_raised: [not-an-id]\n").isEmpty(), "bad id");
        String crash = "id: crash.mod.x\nshows_on: crashes\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\npriority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\nresult: { severity: warning }\n"
                + "text: { summary: x }\nsuppress_if_raised: [issue.disk.high]\n";
        assertFalse(RulebookSchema.check(new Yaml().compose(new StringReader(crash)), "rules/t.yaml", FactCatalogue.builtin())
                .stream().filter(d -> d.level() == Level.ERROR).toList().isEmpty(), "only on issues rules");
    }
}
