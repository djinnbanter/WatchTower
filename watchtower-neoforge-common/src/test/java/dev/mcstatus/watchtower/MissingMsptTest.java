package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R53 T4f: a server with no MSPT reading says so. No 50, no 0, no made-up TPS. */
class MissingMsptTest {

    @TempDir
    Path server;

    private static ServerContext withMspt(Path dir, double mspt) {
        ServerContext base = LiveMetricsServiceDegradedTest.stubServer(dir);
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> {
                    if (method.getName().equals("smoothedMspt")) {
                        return mspt;
                    }
                    try {
                        return method.invoke(base, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private JsonObject snapshot(double mspt) throws Exception {
        LiveMetricsService service = new LiveMetricsService(new JsonMetricsStore());
        Method m = LiveMetricsService.class.getDeclaredMethod("buildFastSnapshot", ServerContext.class, long.class);
        m.setAccessible(true);
        try {
            return (JsonObject) m.invoke(service, withMspt(server, mspt), System.currentTimeMillis());
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    @Test
    void liveSnapshotOmitsMspt() throws Exception {
        JsonObject o = snapshot(Double.NaN);
        assertFalse(o.has("mspt"), o.toString());
        assertFalse(o.has("tps"), "TPS comes from MSPT, so it is missing too");
        assertTrue(o.has("players_online"));
        JsonObject known = snapshot(12.5);
        assertEquals(12.5, known.get("mspt").getAsDouble());
        assertTrue(known.has("tps"));
    }

    @Test
    void stateSampleSkipsUnknownMspt() throws Exception {
        ServerContext ctx = new FakeServerContext(server);
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        WatchtowerSample.Sample unknown = new WatchtowerSample.Sample(
                Double.NaN, Double.NaN, 0, -1, -1, 2, List.of(), null, null, List.of(), List.of());
        StateSampler.recordSample(ctx, unknown);
        String text = Files.exists(state) ? Files.readString(state, StandardCharsets.UTF_8) : "{}";
        JsonObject parsed = JsonParser.parseString(text).getAsJsonObject();
        assertEquals(0, parsed.has("tps_samples") ? parsed.getAsJsonArray("tps_samples").size() : 0, text);
    }

    @Test
    void snapshotFileOmitsUnknownMspt() throws Exception {
        ServerContext ctx = new FakeServerContext(server);
        WatchtowerSample.Sample unknown = new WatchtowerSample.Sample(
                Double.NaN, Double.NaN, 0, -1, -1, 2, List.of(), null, null, List.of(), List.of());
        SnapshotWriter.write(ctx, unknown);
        Path file = WatchtowerPaths.snapshotPath(ctx);
        JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject ow = root.getAsJsonObject("overworld");
        assertFalse(ow.has("mspt"), ow.toString());
        assertFalse(ow.has("tps"), ow.toString());
    }

    @Test
    void manualIncidentOmitsUnknownMspt() {
        ServerContext ctx = withMspt(server, Double.NaN);
        JsonObject inc = OpsScanService.buildManualIncident(ctx, "note", "manual", null, 0, List.of(), Double.NaN, 50.0, RulebookRuntime.limits());
        assertFalse(inc.has("mspt"), inc.toString());
        assertFalse(inc.has("tps"), inc.toString());
        assertEquals("warning", inc.get("severity").getAsString());
    }
}
