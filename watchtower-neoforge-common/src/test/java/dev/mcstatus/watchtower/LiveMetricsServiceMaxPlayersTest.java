package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveMetricsServiceMaxPlayersTest {

    @TempDir
    Path server;

    /** The empty stub server, with {@code maxPlayers()} answering {@code cap}; null leaves the default method. */
    private static ServerContext stubWithCap(Path dir, Integer cap) {
        ServerContext base = LiveMetricsServiceDegradedTest.stubServer(dir);
        if (cap == null) {
            return base;
        }
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> {
                    if (method.getName().equals("maxPlayers")) {
                        return cap;
                    }
                    try {
                        return method.invoke(base, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * buildFastSnapshot stays private: TickThreadDiskWriteArchitectureTest anchors on its exact
     * declaration, so the test reaches it by reflection instead of widening it.
     */
    private JsonObject snapshot(Integer cap) throws Exception {
        LiveMetricsService service = new LiveMetricsService(new JsonMetricsStore());
        Method m = LiveMetricsService.class.getDeclaredMethod("buildFastSnapshot", ServerContext.class, long.class);
        m.setAccessible(true);
        try {
            return (JsonObject) m.invoke(service, stubWithCap(server, cap), System.currentTimeMillis());
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    @Test
    void snapshotIncludesMaxPlayers() throws Exception {
        JsonObject o = snapshot(30);
        assertEquals(30, o.get("max_players").getAsInt());
        assertTrue(o.has("players_online"));
    }

    @Test
    void unknownCapIsOmitted() throws Exception {
        JsonObject o = snapshot(null);
        assertFalse(o.has("max_players"));
        assertTrue(o.has("players_online"));
    }

    @Test
    void zeroCapIsOmitted() throws Exception {
        assertFalse(snapshot(0).has("max_players"));
    }
}
