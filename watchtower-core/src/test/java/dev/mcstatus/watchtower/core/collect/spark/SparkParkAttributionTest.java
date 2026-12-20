package dev.mcstatus.watchtower.core.collect.spark;

import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Park time under a mod frame is the mod's waiting time (wait_pct), not its own cost and not idle. */
class SparkParkAttributionTest {

    private static SparkSamplerProtos.StackTraceNode node(String cls, String method, double time, int... kids) {
        SparkSamplerProtos.StackTraceNode.Builder b = SparkSamplerProtos.StackTraceNode.newBuilder()
                .setClassName(cls).setMethodName(method).addTimes(time);
        for (int k : kids) {
            b.addChildrenRefs(k);
        }
        return b.build();
    }

    private static double ownWeight(SparkSamplerProtos.SamplerData data, String modId) {
        return SparkReader.scanThreads(data).frames().stream()
                .filter(f -> modId.equals(f.modId()))
                .mapToDouble(SparkModel.MethodFrame::selfWeight).sum();
    }

    private static double waitWeight(SparkSamplerProtos.SamplerData data, String modId) {
        return SparkReader.scanThreads(data).frames().stream()
                .filter(f -> modId.equals(f.modId()))
                .mapToDouble(SparkModel.MethodFrame::waitWeight).sum();
    }

    @Test
    void parkWithNativeChildrenIsCredited() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100, 1))
                .addChildren(node("native./usr/lib/x86_64-linux-gnu/libc.so.6", "pthread_cond_wait", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder().addThreads(server).build();
        assertEquals(100.0, ownWeight(data, "jvm"), 0.001);
        assertEquals(0.0, ownWeight(data, "native"), 0.001);
    }

    @Test
    void parkUnderModFrameIsWait() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("com.example.mymod.Pool", "take", 100, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(server).putClassSources("com.example.mymod.Pool", "mymod").build();
        assertEquals(0.0, ownWeight(data, "mymod"), 0.001);
        assertEquals(100.0, waitWeight(data, "mymod"), 0.001);
        assertEquals(0.0, ownWeight(data, "jvm"), 0.001);
    }

    @Test
    void parkUnderNestedModsWaitsOnClosest() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("com.example.outer.A", "run", 100, 1))
                .addChildren(node("com.example.inner.B", "call", 70, 2))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 70))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(server)
                .putClassSources("com.example.outer.A", "outer")
                .putClassSources("com.example.inner.B", "inner").build();
        assertEquals(70.0, waitWeight(data, "inner"), 0.001);
        assertEquals(0.0, ownWeight(data, "inner"), 0.001);
        assertEquals(30.0, ownWeight(data, "outer"), 0.001);
        assertEquals(0.0, waitWeight(data, "outer"), 0.001);
    }

    @Test
    void waitPctOnlyWrittenWhenPositive() {
        SparkSamplerProtos.ThreadNode noPark = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("com.example.mymod.Pool", "take", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData plain = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(noPark).putClassSources("com.example.mymod.Pool", "mymod").build();
        assertEquals(false, rollupJson(plain).has("wait_pct"));

        SparkSamplerProtos.ThreadNode parked = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(160)
                .addChildren(node("com.example.mymod.Pool", "take", 20, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 20))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData withPark = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(parked).putClassSources("com.example.mymod.Pool", "mymod").build();
        assertEquals(12.5, rollupJson(withPark).get("wait_pct").getAsDouble(), 0.001);
    }

    @Test
    void waitHintAddsSentenceAtLimit() {
        SparkSamplerProtos.ThreadNode parked = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(160)
                .addChildren(node("com.example.mymod.Pool", "take", 20, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 20))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(parked).putClassSources("com.example.mymod.Pool", "mymod").build();
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        SparkParser.ModRollup rollup = SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()),
                scan.normalizationWeight()).get("mymod");
        String on = rollup.toHintJson(false, false, new com.google.gson.JsonObject(), 5.0)
                .get("summary").getAsString();
        assertEquals(true, on.contains("share. The server thread spent 12.5% waiting on mymod's helper threads."
                + " That time is their work, not mymod's own cost."), on);
        String off = rollup.toHintJson(false, false, new com.google.gson.JsonObject(), 20.0)
                .get("summary").getAsString();
        assertEquals(false, off.contains("waiting on"), off);
    }

    @Test
    void waitHintPrintsWholeNumberWithoutDecimal() {
        SparkSamplerProtos.ThreadNode parked = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("com.example.mymod.Pool", "take", 20, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 20))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(parked).putClassSources("com.example.mymod.Pool", "mymod").build();
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        SparkParser.ModRollup rollup = SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()),
                scan.normalizationWeight()).get("mymod");
        String text = rollup.toHintJson(false, false, new com.google.gson.JsonObject(), 5.0)
                .get("summary").getAsString();
        assertEquals(true, text.contains("spent 20% waiting"), text);
        assertEquals(false, text.contains("20.0"), text);
    }

    private static SparkParser.ModRollup waitingRollup(double rootTime, double waitTime) {
        SparkSamplerProtos.ThreadNode parked = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(rootTime)
                .addChildren(node("com.example.mymod.Pool", "take", waitTime, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", waitTime))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(parked).putClassSources("com.example.mymod.Pool", "mymod").build();
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        return SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()), scan.normalizationWeight()).get("mymod");
    }

    /** 4.996 is shown as 5%, so it counts as the 5% limit. The compare uses the number the owner reads. */
    @Test
    void waitHintComparesTheShownRoundedShare() {
        String text = waitingRollup(100000, 4996)
                .toHintJson(false, false, new com.google.gson.JsonObject(), 5.0).get("summary").getAsString();
        assertEquals(true, text.contains("spent 5% waiting"), text);
        String below = waitingRollup(100000, 4994)
                .toHintJson(false, false, new com.google.gson.JsonObject(), 5.0).get("summary").getAsString();
        assertEquals(false, below.contains("waiting on"), below);
    }

    /** The sentence names the mod, not the mod plus its version ("sable 1.2.2's helper threads"). */
    @Test
    void waitHintNamesTheModWithoutItsVersion() {
        com.google.gson.JsonObject row = new com.google.gson.JsonObject();
        row.addProperty("name", "My Mod");
        row.addProperty("version", "1.2.2");
        com.google.gson.JsonObject catalog = new com.google.gson.JsonObject();
        catalog.add("mymod", row);
        com.google.gson.JsonObject hint = waitingRollup(160, 20).toHintJson(false, false, catalog, 5.0);
        String text = hint.get("summary").getAsString();
        assertEquals(true, text.contains("waiting on My Mod's helper threads."), text);
        assertEquals(false, text.contains("1.2.2"), text);
        assertEquals("My Mod 1.2.2", hint.get("display_name").getAsString());
    }

    private static com.google.gson.JsonObject rollupJson(SparkSamplerProtos.SamplerData data) {
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        return SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()), scan.normalizationWeight())
                .get("mymod").toRollupJson(new com.google.gson.JsonObject());
    }

    @Test
    void parkWithNoModFrameStaysIdle() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("java.util.concurrent.locks.LockSupport", "park", 100, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(server).build();
        assertEquals(100.0, ownWeight(data, "jvm"), 0.001);
    }

    @Test
    void parkCreditedLabelNamesModFrame() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(100)
                .addChildren(node("com.example.mymod.Pool", "take", 100, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(server).putClassSources("com.example.mymod.Pool", "mymod").build();
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        SparkParser.ModRollup rollup = SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()),
                scan.normalizationWeight()).get("mymod");
        com.google.gson.JsonObject json = rollup.toRollupJson(new com.google.gson.JsonObject());
        assertEquals("Pool.take", json.get("top_label").getAsString());
    }

    @Test
    void parkUnderVanillaFrameNotDoubleCounted() {
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread").addTimes(200)
                .addChildren(node("com.example.mymod.Pool", "take", 100, 1))
                .addChildren(node("net.minecraft.X", "wait", 100, 2))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(server).putClassSources("com.example.mymod.Pool", "mymod").build();
        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        com.google.gson.JsonObject json = SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()),
                scan.normalizationWeight()).get("mymod").toRollupJson(new com.google.gson.JsonObject());
        assertEquals(50.0, json.get("involvement_pct").getAsDouble(), 0.01);
        assertEquals(0.0, json.get("own_pct").getAsDouble(), 0.01);
        assertEquals(50.0, json.get("wait_pct").getAsDouble(), 0.01);
        assertEquals(1, json.get("method_count").getAsInt());
    }

    @Test
    void parkOnFallbackThreadNotCredited() {
        SparkSamplerProtos.ThreadNode worker = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Worker-1").addTimes(100)
                .addChildren(node("com.example.mymod.Pool", "take", 100, 1))
                .addChildren(node("jdk.internal.misc.Unsafe", "park", 100))
                .addChildrenRefs(0).build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .addThreads(worker).putClassSources("com.example.mymod.Pool", "mymod").build();
        assertEquals(0.0, ownWeight(data, "mymod"), 0.001);
        assertEquals(100.0, ownWeight(data, "jvm"), 0.001);
    }
}
