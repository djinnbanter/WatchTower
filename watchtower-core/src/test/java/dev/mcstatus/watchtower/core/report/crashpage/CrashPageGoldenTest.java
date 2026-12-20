package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Renders three real crash texts (mod exception, watchdog, out of memory) with fixed rows and a fixed time, and
 * compares them to {@code samples/fixtures/crash-page/*.html}. Set the environment variable
 * {@code WT_UPDATE_GOLDENS=1} to rewrite the goldens.
 */
class CrashPageGoldenTest {

    private static final Instant AT = Instant.parse("2026-12-07T10:00:00Z");

    @Test
    void modException() throws IOException {
        JsonObject row = row("crash-2026-06-22_14-33-07-server.txt", "2026-06-22T14:33:07Z",
                "A Create contraption crashed the server",
                "Create hit a null axis while moving a contraption.",
                "High confidence", false,
                "Stop or break the stuck Create contraption first.",
                "Back up the server first.", "Break the contraption at the crash coordinates.", "Update Create.");
        row.addProperty("rule_id", "crash.create.contraption_collider");
        row.addProperty("suspect_mod_id", "create");
        row.addProperty("likely_cause", "Create contraption collision threw an exception while ticking.");
        row.addProperty("exception", "java.lang.NullPointerException: axis");
        row.add("fix_plan", JsonParser.parseString("{\"headline\":\"x\",\"family\":\"mod\",\"chip_label\":\"Mod\","
                + "\"steps\":[\"Break the contraption at the crash coordinates.\",\"Update Create.\",\"Mark the crash reviewed.\"]}"));
        row.add("stack_frames", JsonParser.parseString("["
                + "{\"mod_id\":\"create\",\"method\":\"com.simibubi.create.Collider.collide\",\"source\":\"Collider.java:412\"},"
                + "{\"mod_id\":\"create\",\"method\":\"com.simibubi.create.Entity.tick\",\"source\":\"Entity.java:318\"},"
                + "{\"mod_id\":\"create\",\"method\":\"com.simibubi.create.Entity.tick\",\"source\":\"Entity.java:318\"},"
                + "{\"mod_id\":\"minecraft\",\"method\":\"net.minecraft.world.entity.Entity.tick\",\"source\":\"Entity.java:462\"}]"));
        row.add("pre_crash", JsonParser.parseString("{\"window_minutes\":10,"
                + "\"tps\":{\"min\":9.38,\"max\":20,\"last\":9.38,\"points\":" + series(20, 20, 20, 19.8, 18.2, 15.2, 13.1, 11, 9.9, 9.38) + "},"
                + "\"mspt\":{\"max\":88.1,\"last\":88.1,\"points\":" + series(31, 30, 33, 39, 47, 56, 61, 70, 79, 88.1) + "},"
                + "\"players\":{\"last\":4,\"max\":4,\"points\":" + series(2, 2, 3, 3, 4, 4, 4, 4, 4, 4) + "},"
                + "\"chunk_gen\":{\"active\":true,\"source\":\"squaremap\"},"
                + "\"log_tail\":[\"[14:31:02] [Server thread/INFO] [minecraft/MinecraftServer]: Saved the game\","
                + "\"[14:32:58] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up!\","
                + "\"[14:33:07] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception\"]}"));
        check("mod-exception", row, text("crash-intelligence/create-npe.txt"));
    }

    @Test
    void watchdog() throws IOException {
        JsonObject row = row("crash-2026-05-25_02-26-09-server.txt", "2026-05-25T02:26:09Z",
                "The server stopped responding",
                "One tick ran far past the limit and the watchdog shut the server down.",
                "Medium confidence", true,
                "Find what was running when it hung.",
                "Check the log lines before the crash.", "Look at the mods that load chunks.");
        row.addProperty("failure_kind", "watchdog");
        row.addProperty("watchdog_tick_ms", 60000);
        row.add("pre_crash", JsonParser.parseString("{\"window_minutes\":10,"
                + "\"tps\":{\"last\":20,\"min\":20,\"points\":" + series(20, 20, 20, 20, 20, 20, 20, 20, 20, 20) + "},"
                + "\"mspt\":{\"last\":0.4,\"max\":6.1,\"points\":" + series(4.2, 5.1, 6.1, 3.3, 2.2, 1.1, 0.9, 0.6, 0.5, 0.4) + "},"
                + "\"players\":{\"last\":1,\"max\":2,\"points\":" + series(2, 2, 2, 1, 1, 1, 1, 1, 1, 1) + "}}"));
        check("watchdog", row, text("crash-intelligence/watchdog-seconds.txt"));
    }

    @Test
    void outOfMemory() throws IOException {
        JsonObject row = row("crash-2026-07-01_03-10-00-server.txt", "2026-07-01T03:10:00Z",
                "The server ran out of memory",
                "Java ran out of heap space.",
                "High confidence", false,
                "Give the server more memory or cut what it loads.",
                "Raise -Xmx if the machine has room.", "Check for a mod that leaks memory.");
        check("oom", row, text("ca-parity/oom-heap.txt"));
    }

    /** Ten samples, one a minute; the last is at the crash time, 14:33:07. */
    private static String series(double... v) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                b.append(',');
            }
            Instant t = Instant.parse("2026-06-22T14:24:07Z").plusSeconds(60L * i);
            b.append("{\"t\":\"").append(t).append("\",\"v\":").append(v[i]).append('}');
        }
        return b.append(']').toString();
    }

    private static JsonObject row(String file, String time, String title, String plain, String conf,
                                  boolean manual, String headline, String... steps) {
        JsonObject r = new JsonObject();
        r.addProperty("file", file);
        r.addProperty("time", time);
        r.addProperty("title", title);
        r.addProperty("plain_english", plain);
        r.addProperty("confidence_label", conf);
        r.addProperty("manual_review", manual);
        JsonObject plan = new JsonObject();
        plan.addProperty("headline", headline);
        JsonArray a = new JsonArray();
        for (String s : steps) {
            a.add(s);
        }
        plan.add("steps", a);
        r.add("fix_plan", plan);
        return r;
    }

    private static void check(String name, JsonObject row, String crashText) throws IOException {
        CrashPage page = new CrashPage(row, crashText, 1782138787L, crashText.length(),
                CrashPage.Source.BOOT, AT, null);
        String html = CrashPageHtml.render(page, ZoneId.of("UTC"));
        Path golden = fixtures().resolve("crash-page").resolve(name + ".html");
        if ("1".equals(System.getenv("WT_UPDATE_GOLDENS"))) {
            Files.createDirectories(golden.getParent());
            Files.writeString(golden, html, StandardCharsets.UTF_8);
        }
        assertTrue(Files.isRegularFile(golden),
                "Golden file missing: " + golden + ". Run with WT_UPDATE_GOLDENS=1 to create it.");
        assertEquals(Files.readString(golden, StandardCharsets.UTF_8).replace("\r\n", "\n"), html, name);
    }

    private static String text(String rel) throws IOException {
        return Files.readString(fixtures().resolve(rel), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static Path fixtures() {
        Path cur = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 8 && cur != null; i++) {
            Path f = cur.resolve("samples/fixtures");
            if (Files.isDirectory(f)) {
                return f;
            }
            cur = cur.getParent();
        }
        throw new IllegalStateException("samples/fixtures not found");
    }
}
