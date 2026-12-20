package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The host Spark page cache follows the live rulebook (R15 T18, tidy-up R13 M6). */
class SparkProfileCacheBookTest {

    private static final String PATH = "spark/profile.sparkprofile";
    private static final String KEY = "file|1|2";

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private static Rulebook book(String version) {
        return new Rulebook("t", version, List.of(), Map.of(), Map.of(), Map.of(), java.util.Set.of());
    }

    @Test
    void aBookSwapDropsTheCachedPage() {
        RulebookService service = new RulebookService(book("1"));
        RulebookRuntime.install(service);
        DashboardHttpServer host = new DashboardHttpServer();
        JsonObject profile = new JsonObject();
        JsonObject tree = new JsonObject();
        host.rememberSparkProfile(PATH, KEY, profile, tree);
        assertSame(profile, host.cachedSparkProfile(PATH, KEY));
        assertSame(tree, host.cachedSparkFullTree(PATH));

        service.swap(book("2"));

        assertNull(host.cachedSparkProfile(PATH, KEY), "a swapped book must not serve the old page");
        assertNull(host.cachedSparkFullTree(PATH));
    }

    @Test
    void sameBookKeepsTheCachedPage() {
        RulebookRuntime.install(new RulebookService(book("1")));
        DashboardHttpServer host = new DashboardHttpServer();
        JsonObject profile = new JsonObject();
        host.rememberSparkProfile(PATH, KEY, profile, null);
        assertSame(profile, host.cachedSparkProfile(PATH, KEY));
    }
}
