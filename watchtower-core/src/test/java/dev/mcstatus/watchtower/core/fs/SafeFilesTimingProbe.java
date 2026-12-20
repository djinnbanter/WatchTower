package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * R50 D16 timing probe. Skipped unless {@code -Dwatchtower.timingProbe=true}, so the gate never runs it. Copies a
 * real-size ops cache into a temp folder and times 50 saves through {@link JsonOpsStore}. Prints the median in ms.
 *
 * <p>Run: set the environment variable {@code WATCHTOWER_TIMING_PROBE=true} (the Gradle test JVM inherits it; core's
 * build file does not forward {@code -D} flags), then {@code ./gradlew.bat :watchtower-core:test
 * --tests "*SafeFilesTimingProbe*" -i --no-build-cache}. The system property works for direct JVM runs.
 */
class SafeFilesTimingProbe {

    @TempDir
    Path temp;

    private static boolean enabled() {
        return "true".equalsIgnoreCase(System.getProperty("watchtower.timingProbe"))
                || "true".equalsIgnoreCase(System.getenv("WATCHTOWER_TIMING_PROBE"));
    }

    @Test
    void fiftyOpsCacheWrites() throws Exception {
        Assumptions.assumeTrue(enabled(), "timing probe off (set watchtower.timingProbe=true)");
        Path repo = Path.of("..").toAbsolutePath().normalize();
        Path aside = repo.resolve("mods/neoforge-1.21/run/watchtower-task12-aside/ops-cache.json");
        Path source = Files.isRegularFile(aside) ? aside : repo.resolve("web/dashboard-archive-2026-12/data/ops-cache.json");
        Path cache = temp.resolve("ops-cache.json");
        Files.copy(source, cache);
        JsonOpsStore store = new JsonOpsStore(cache, null);
        List<Long> ms = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            long t0 = System.nanoTime();
            store.save(save -> {
                JsonObject doc = save.document();
                doc.addProperty("timing_probe_tick", System.nanoTime());
            });
            ms.add((System.nanoTime() - t0) / 1_000);
        }
        Collections.sort(ms);
        double median = (ms.get(24) + ms.get(25)) / 2.0 / 1000.0;
        System.out.println("TIMING-PROBE source=" + source + " size=" + Files.size(source) + " bytes"
                + " writes=50 median_ms=" + String.format("%.3f", median)
                + " min_ms=" + ms.get(0) / 1000.0 + " max_ms=" + ms.get(49) / 1000.0);
    }
}
