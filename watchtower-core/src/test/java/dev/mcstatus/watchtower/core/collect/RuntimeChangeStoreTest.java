package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B16: what changed between boots (heap limit, Minecraft, loader, Java, WatchTower), kept in the state file. */
class RuntimeChangeStoreTest {

    private static final Instant T0 = Instant.parse("2026-10-20T08:00:00Z");

    @TempDir
    Path dir;

    private static Map<String, String> values(String xmx, String mc) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("xmx", xmx);
        m.put("minecraft", mc);
        m.put("loader", "21.1.233");
        m.put("java", "21.0.5");
        m.put("watchtower", "1.0.0-alpha.1");
        return m;
    }

    private JsonObject section() throws Exception {
        return StateManager.loadStateObject(dir.resolve("state.json")).getAsJsonObject(RuntimeChangeStore.SECTION);
    }

    @Test
    void firstBootWritesABaselineAndNoChangeRows() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        JsonObject s = section();
        assertEquals(0, s.getAsJsonArray("changes").size());
        assertEquals("10", s.getAsJsonObject("last").get("xmx").getAsString());
    }

    @Test
    void aChangedHeapLimitAppendsOneRow() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(86_400), values("14", "1.21.1"));
        JsonArray changes = section().getAsJsonArray("changes");
        assertEquals(1, changes.size());
        JsonObject c = changes.get(0).getAsJsonObject();
        assertEquals("xmx", c.get("kind").getAsString());
        assertEquals("10", c.get("from").getAsString());
        assertEquals("14", c.get("to").getAsString());
        assertEquals(T0.plusSeconds(86_400).toString(), c.get("at").getAsString());
    }

    @Test
    void sameValuesAddNothingAndARedoOfTheSameBootAddsNothingTwice() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(60), values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(120), values("12", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(120), values("12", "1.21.1"));
        assertEquals(1, section().getAsJsonArray("changes").size());
    }

    @Test
    void severalKindsChangingInOneBootGiveOneRowEach() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(100), values("12", "1.21.4"));
        assertEquals(2, section().getAsJsonArray("changes").size());
    }

    @Test
    void aMissingValueNeverCountsAsAChange() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        Map<String, String> partial = values("10", null);
        partial.put("java", null);
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(100), partial);
        assertEquals(0, section().getAsJsonArray("changes").size());
        assertEquals("1.21.1", section().getAsJsonObject("last").get("minecraft").getAsString());
    }

    @Test
    void theListKeepsTheNewest20() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("1", "1.21.1"));
        for (int i = 2; i <= 30; i++) {
            RuntimeChangeStore.recordBoot(state, T0.plusSeconds(i * 3600L), values(String.valueOf(i), "1.21.1"));
        }
        JsonArray changes = section().getAsJsonArray("changes");
        assertEquals(20, changes.size());
        assertEquals("30", changes.get(19).getAsJsonObject().get("to").getAsString());
        assertEquals("11", changes.get(0).getAsJsonObject().get("to").getAsString());
    }

    @Test
    void rowsOlderThan90DaysAreDropped() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(3600), values("12", "1.21.1"));
        Instant later = T0.plusSeconds(91L * 86_400);
        RuntimeChangeStore.recordBoot(state, later, values("14", "1.21.1"));
        JsonArray changes = section().getAsJsonArray("changes");
        assertEquals(1, changes.size(), "the 10 to 12 row is 91 days old");
        assertEquals("14", changes.get(0).getAsJsonObject().get("to").getAsString());
    }

    @Test
    void otherStateSectionsSurvive() throws Exception {
        Path state = dir.resolve("state.json");
        StateManager.batch(state, e -> e.document().addProperty("keep_me", "yes"));
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        assertEquals("yes", StateManager.loadStateObject(state).get("keep_me").getAsString());
    }

    @Test
    void xmxFromJvmArgumentsReadsGigabytesAndMegabytes() {
        assertEquals("12", RuntimeChangeStore.xmxGb(List.of("-Xms4G", "-Xmx12G"), 0));
        assertEquals("12", RuntimeChangeStore.xmxGb(List.of("-Xmx12288M"), 0));
        assertEquals("12.5", RuntimeChangeStore.xmxGb(List.of("-Xmx12800m"), 0));
        assertEquals("1", RuntimeChangeStore.xmxGb(List.of("-Xmx1048576k"), 0));
        assertEquals("16", RuntimeChangeStore.xmxGb(List.of("-Xmx17179869184"), 0));
    }

    @Test
    void withoutAnXmxArgumentTheJvmLimitIsRoundedToAQuarterGigabyte() {
        long almost12 = (long) (11.93 * 1024 * 1024 * 1024);
        assertEquals("12", RuntimeChangeStore.xmxGb(List.of("-Dfoo=bar"), almost12));
        assertNull(RuntimeChangeStore.xmxGb(List.of(), 0));
    }

    @Test
    void heapRaisedAfterACrashNamesTheFirstLaterIncrease() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(86_400), values("14", "1.21.1"));
        JsonObject s = section();
        JsonObject raised = RuntimeChangeStore.heapRaisedAfter(s, T0.plusSeconds(3600));
        assertEquals(10.0, raised.get("from_gb").getAsDouble());
        assertEquals(14.0, raised.get("to_gb").getAsDouble());
        assertEquals(T0.plusSeconds(86_400).toString(), raised.get("at").getAsString());
        assertNull(RuntimeChangeStore.heapRaisedAfter(s, T0.plusSeconds(2 * 86_400)), "the change came before the crash");
    }

    @Test
    void loweringTheHeapIsNotARaise() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("14", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(86_400), values("10", "1.21.1"));
        assertNull(RuntimeChangeStore.heapRaisedAfter(section(), T0.minusSeconds(1)));
    }

    @Test
    void noSectionMeansNoAnswer() {
        assertNull(RuntimeChangeStore.heapRaisedAfter(null, T0));
        assertTrue(RuntimeChangeStore.changes(null).isEmpty());
        assertFalse(RuntimeChangeStore.changes(new JsonObject()).iterator().hasNext());
    }

    private static JsonObject oomGroup(String ruleId, String exception, String lastAt) {
        JsonObject member = new JsonObject();
        member.addProperty("rule_id", ruleId);
        member.addProperty("exception", exception);
        JsonArray members = new JsonArray();
        members.add(member);
        JsonObject g = new JsonObject();
        g.add("members", members);
        g.addProperty("last_at", lastAt);
        return g;
    }

    @Test
    void onlyHeapOutOfMemoryGroupsGetTheHeapRaisedMarker() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(86_400), values("14", "1.21.1"));
        JsonObject heap = oomGroup("crash.jvm.oom_heap", "java.lang.OutOfMemoryError: Java heap space",
                T0.plusSeconds(3600).toString());
        JsonObject byText = oomGroup("crash.other", "java.lang.OutOfMemoryError: Java heap space",
                T0.plusSeconds(3600).toString());
        JsonObject nativeOom = oomGroup("crash.jvm.oom_native", "java.lang.OutOfMemoryError: unable to create native thread",
                T0.plusSeconds(3600).toString());
        JsonObject other = oomGroup("crash.mod.npe", "java.lang.NullPointerException", T0.plusSeconds(3600).toString());
        JsonArray groups = new JsonArray();
        groups.add(heap);
        groups.add(byText);
        groups.add(nativeOom);
        groups.add(other);
        JsonObject grouped = new JsonObject();
        grouped.add("groups", groups);
        RuntimeChangeStore.applyHeapRaised(grouped, section());
        assertEquals(14.0, heap.getAsJsonObject("heap_raised").get("to_gb").getAsDouble());
        assertTrue(byText.has("heap_raised"));
        assertFalse(nativeOom.has("heap_raised"));
        assertFalse(other.has("heap_raised"));
    }

    @Test
    void aGroupWithNoTimeOrNoLaterRaiseIsLeftAlone() throws Exception {
        Path state = dir.resolve("state.json");
        RuntimeChangeStore.recordBoot(state, T0, values("10", "1.21.1"));
        RuntimeChangeStore.recordBoot(state, T0.plusSeconds(86_400), values("14", "1.21.1"));
        JsonObject late = oomGroup("crash.jvm.oom_heap", "Java heap space", T0.plusSeconds(5 * 86_400).toString());
        JsonObject noTime = oomGroup("crash.jvm.oom_heap", "Java heap space", T0.toString());
        noTime.remove("last_at");
        JsonArray groups = new JsonArray();
        groups.add(late);
        groups.add(noTime);
        JsonObject grouped = new JsonObject();
        grouped.add("groups", groups);
        RuntimeChangeStore.applyHeapRaised(grouped, section());
        RuntimeChangeStore.applyHeapRaised(new JsonObject(), section());
        RuntimeChangeStore.applyHeapRaised(grouped, null);
        assertFalse(late.has("heap_raised"));
        assertFalse(noTime.has("heap_raised"));
    }
}
