package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.RuntimeChangeStore;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** B16: notes at boot what differs from the last boot (heap limit, Minecraft, loader, Java, WatchTower). */
final class RuntimeChangeBoot {

    private RuntimeChangeBoot() {
    }

    /** The five values for this boot. A value the host cannot give is left out, so it never reads as a change. */
    static Map<String, String> values(ServerContext server, List<String> jvmArgs, long maxMemoryBytes) {
        Map<String, String> out = new LinkedHashMap<>();
        put(out, "xmx", RuntimeChangeStore.xmxGb(jvmArgs, maxMemoryBytes));
        put(out, "minecraft", server.minecraftVersion());
        put(out, "loader", server.loaderVersion());
        put(out, "java", System.getProperty("java.version"));
        put(out, "watchtower", server.modVersion());
        return out;
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value != null && !value.isBlank() && !"unknown".equalsIgnoreCase(value.strip())) {
            map.put(key, value.strip());
        }
    }

    /** One write at boot. Never throws: the record is a nice-to-have. */
    static void record(ServerContext server, Path statePath, Instant now) {
        try {
            List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
            RuntimeChangeStore.recordBoot(statePath, now, values(server, args, Runtime.getRuntime().maxMemory()));
        } catch (Exception e) {
            ModRuntime.logger().debug("Runtime change record failed: {}", e.toString());
        }
    }
}
