package dev.mcstatus.watchtower.core.collect.mods;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher;
import dev.mcstatus.watchtower.core.collect.SparkBytebinImport;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCall;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.net.OutboundTestSeam;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three collect callers send their request through {@link Outbound}: an off switch means no request, and a
 * host outside the call's list is refused before anything is sent. Nothing here reaches a real host.
 */
class OutboundCollectCallersTest {

    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();
    private final CopyOnWriteArrayList<String> agents = new CopyOnWriteArrayList<>();
    private volatile byte[] body = new byte[0];

    @TempDir
    Path temp;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            String ua = ex.getRequestHeaders().getFirst("User-Agent");
            agents.add(ua == null ? "" : ua);
            ex.getRequestBody().readAllBytes();
            byte[] b = body;
            ex.sendResponseHeaders(200, b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        Internet.reset();
        ModrinthLookupService.resetForTests();
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static Outbound door(String conf, OutboundCall call) {
        return OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse(conf),
                OutboundTestSeam.onLoopback(call, Duration.ofSeconds(10)));
    }

    // ---- ModrinthFileFetcher

    @Test
    void fileFetcherSaysTurnedOffWhenTheSharedDoorIsOff() {
        Internet.useConf(() -> WatchtowerConf.parse("MOD_MUTATE_ENABLED=false"));
        var r = new ModrinthFileFetcher().fetchAndVerify(
                URI.create("https://cdn.modrinth.com/data/x/versions/y/file.jar"),
                temp.resolve("staging"), "file.jar", "abc");
        assertFalse(r.ok());
        assertEquals("download_failed", r.errorCode());
        assertEquals(OutboundRefused.OFF_COPY, r.message());
        assertFalse(Files.exists(temp.resolve("staging/file.jar")));
    }

    @Test
    void fileFetcherOnAnOutboundThatDoesNotListTheCdnRefusesBeforeSending() {
        Outbound loopbackOnly = door("MOD_MUTATE_ENABLED=true", OutboundCalls.MODRINTH_FILE);
        var r = new ModrinthFileFetcher(loopbackOnly).fetchAndVerify(
                URI.create("https://cdn.modrinth.com/data/x/versions/y/file.jar"),
                temp.resolve("staging"), "file.jar", "abc");
        assertFalse(r.ok());
        assertEquals("download_failed", r.errorCode());
        assertEquals(0, hits.get());
    }

    // ---- ModrinthLookupService

    @Test
    void lookupTransportRefusedWhenOffAndSendsNothing() {
        Outbound off = door("MODRINTH_LOOKUP=false", OutboundCalls.MODRINTH_LOOKUP);
        ModrinthLookupService.HttpTransport t = ModrinthLookupService.liveTransport(off);
        assertThrows(OutboundRefused.class, () -> t.getJson(base() + "/v2/project/abc"));
        assertThrows(OutboundRefused.class, () -> t.postJson(base() + "/v2/version_files", "{}"));
        assertEquals(0, hits.get());
        assertFalse(OutboundTestSeam.clientBuilt(off));
    }

    @Test
    void lookupTransportSendsGetAndPostThroughTheDoorWhenOn() throws Exception {
        body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        Outbound on = door("MODRINTH_LOOKUP=true", OutboundCalls.MODRINTH_LOOKUP);
        ModrinthLookupService.HttpTransport t = ModrinthLookupService.liveTransport(on);
        assertEquals("{\"ok\":true}", t.getJson(base() + "/v2/project/abc"));
        assertEquals("{\"ok\":true}", t.postJson(base() + "/v2/version_files", "{\"hashes\":[]}"));
        assertEquals(2, hits.get());
        assertEquals(java.util.List.of("djinnbanter/WatchTower (mod side lookup)", "djinnbanter/WatchTower (mod side lookup)"), agents);
    }

    // ---- SparkBytebinImport

    private ReportConfig sparkConfig() throws IOException {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        return ReportConfig.builder().serverDir(serverDir.toString()).sparkFreshHours(24).build();
    }

    @Test
    void sparkImportOffSwitchIsTurnedOffAndSendsNothing() throws Exception {
        ReportConfig config = sparkConfig();
        Outbound off = door("SPARK_BYTEBIN_IMPORT=false", OutboundCalls.SPARK_BYTEBIN);
        var result = SparkBytebinImport.importFromUrl(config.serverDir(), config, "H5BVV4Annz", off);
        var err = (SparkBytebinImport.Result.Err) result;
        assertEquals("turned_off", err.code());
        assertEquals(OutboundRefused.OFF_COPY, err.message());
        assertEquals(0, hits.get());
    }

    @Test
    void sparkImportIsTurnedOffByDefaultOnTheSharedDoor() throws Exception {
        ReportConfig config = sparkConfig();
        var result = SparkBytebinImport.importFromUrl(config.serverDir(), config, "H5BVV4Annz");
        assertEquals("turned_off", ((SparkBytebinImport.Result.Err) result).code());
    }

    @Test
    void sparkImportOnAnOutboundThatDoesNotListBytebinIsRefusedBeforeSending() throws Exception {
        ReportConfig config = sparkConfig();
        Outbound on = door("SPARK_BYTEBIN_IMPORT=true", OutboundCalls.SPARK_BYTEBIN);
        // The bytebin address is fixed in the class; this door lists only loopback, so nothing may go out.
        var result = SparkBytebinImport.importFromUrl(config.serverDir(), config, "H5BVV4Annz", on);
        assertEquals("fetch_failed", ((SparkBytebinImport.Result.Err) result).code());
        assertEquals(0, hits.get());
    }

    // ---- a refusal is never stored as an answer

    private static ModrinthLookupService.HttpTransport refusing() {
        return new ModrinthLookupService.HttpTransport() {
            @Override
            public String getJson(String url) throws IOException {
                throw new OutboundRefused("modrinth-lookup", OutboundRefused.Reason.OFF, null, "off");
            }

            @Override
            public String postJson(String url, String body) throws IOException {
                throw new OutboundRefused("modrinth-lookup", OutboundRefused.Reason.OFF, null, "off");
            }
        };
    }

    @Test
    void refusedLookupLeavesNoCacheEntryAndTheNextLookupReallyFetches() throws Exception {
        Path jar = temp.resolve("mod.jar");
        Files.write(jar, "payload".getBytes(StandardCharsets.UTF_8));
        String hash = ModrinthLookupService.sha512Hex(jar);
        Path cache = temp.resolve("modrinth-cache.json");
        ReportConfig config = ReportConfig.builder().modrinthLookup(true).build();
        var candidates = java.util.List.of(new ModrinthLookupService.Candidate("testmod", jar));

        ModrinthLookupService.seedTransportForTests(refusing());
        var first = ModrinthLookupService.lookup(candidates, cache, config);
        assertTrue(first.isEmpty());
        assertFalse(Files.exists(cache), "a refused lookup must not write a cache file");

        AtomicInteger fetches = new AtomicInteger();
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                fetches.incrementAndGet();
                return "{\"" + hash + "\":{\"project_id\":\"abc\",\"id\":\"ver1\",\"version_number\":\"1.2.3\"}}";
            }

            @Override
            public String getJson(String url) {
                fetches.incrementAndGet();
                return "[{\"id\":\"abc\",\"slug\":\"testmod\",\"client_side\":\"required\","
                        + "\"server_side\":\"unsupported\",\"title\":\"Test Mod\"}]";
            }
        });
        var second = ModrinthLookupService.lookup(candidates, cache, config);
        assertEquals(1, second.size());
        assertEquals("ver1", second.get(hash).versionId());
        assertTrue(fetches.get() >= 1, "the switch is on again, so the lookup must really fetch");
    }

    @Test
    void refusedCompatLookupLeavesTheEntryUntouched() {
        var before = new ModrinthLookupService.SideInfo(
                "proj", "create", "optional", "required", "Create", false,
                "oldver", "6.0.0", false, null, null, null);
        java.util.Map<String, ModrinthLookupService.SideInfo> byId = new java.util.HashMap<>();
        byId.put("create", before);
        ModrinthLookupService.seedTransportForTests(refusing());
        ModrinthLookupService.enrichCompatibleUpdates(byId, java.util.Map.of("create", "abc"),
                java.util.Set.of("create"), "neoforge", "1.21.1", 10);
        assertSame(before, byId.get("create"));
    }

    @Test
    void refusedDependencyFetchIsNotStoredAsNoDependencies() {
        var before = new ModrinthLookupService.SideInfo(
                "proj", "create", "optional", "required", "Create", false,
                "oldver", "6.0.0", false, null, null, null);
        java.util.Map<String, ModrinthLookupService.SideInfo> byId = new java.util.HashMap<>();
        byId.put("create", before);
        ModrinthLookupService.seedTransportForTests(new ModrinthLookupService.HttpTransport() {
            @Override
            public String postJson(String url, String body) {
                return "{}";
            }

            @Override
            public String getJson(String url) throws IOException {
                if (url.contains("/v2/version/newver")) {
                    throw new OutboundRefused("modrinth-lookup", OutboundRefused.Reason.OFF, null, "off");
                }
                return "[{\"id\":\"newver\",\"version_number\":\"6.0.1\","
                        + "\"files\":[{\"primary\":true,\"hashes\":{\"sha512\":\"deadbeef\"}}]}]";
            }
        });
        ModrinthLookupService.enrichCompatibleUpdates(byId, java.util.Map.of("create", "installedhash"),
                java.util.Set.of("create"), "neoforge", "1.21.1", 10);
        var after = byId.get("create");
        assertSame(before, after, "a refused dependency fetch must not store an update with empty dependencies");
        assertNull(after.compatibleVersionId());
    }
}
