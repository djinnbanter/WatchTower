package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Records the shape of every JSON GET answer the Desk reads, over the three sample servers (R45 T2).
 *
 * <p>Each sample under {@code samples/fixtures/wire-servers/} is copied to a temp folder and served by the real
 * dashboard on port 0, with the built-in rulebook installed through the boot path ({@code
 * WatchtowerStorage.startRulebook}, keyed load). The requests come from {@code contracts/wire/requests.json}.
 * 2xx JSON answers are recorded and merged per route path; anything else goes to {@code skipped.json}.
 *
 * <p>{@code -Dwire.record=true} writes {@code contracts/wire/}. Without it the test compares and fails on any
 * change in a shape, in {@code routes.json} or in {@code skipped.json}.
 */
class WireShapeRecorder {

    static final List<String> SAMPLES = List.of("small", "busy", "fresh");
    private static final String OWNER_PASSWORD = "owner-wire-pass-1";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    @TempDir
    Path work;

    @Test
    void recordOrCompare() throws Exception {
        boolean record = Boolean.getBoolean("wire.record");
        Path contract = contractDir();
        List<Request> requests = loadRequests(contract.resolve("requests.json"));
        Set<String> maps = loadMaps(contract.resolve("maps.txt"));
        Map<String, Set<String>> notMaps = loadNotMaps(contract.resolve("not-maps.txt"));

        TreeMap<String, WireShape> shapes = new TreeMap<>();
        List<JsonObject> skipped = new ArrayList<>();
        for (String sample : SAMPLES) {
            Path dir = work.resolve(sample);
            copyTree(samplesDir().resolve(sample), dir);
            moveHistoryToNow(dir);
            Path conf = dir.resolve("watchtower").resolve("watchtower.conf");
            // Mod downloads are off by default; every sample turns them on in its temp copy so the version-list
            // route answers (R52 T7a).
            String confText = Files.readString(conf, StandardCharsets.UTF_8) + "\nMOD_MUTATE_ENABLED=true\n";
            if ("busy".equals(sample)) {
                // R52 T6a: the samples ship with the update check off. busy turns it on so the recorder reaches
                // the release writer; small and fresh keep the "off" answer.
                confText = confText.replace("UPDATE_CHECK=false", "UPDATE_CHECK=true");
                // R47 T6: the settings answer carries rulebook_source only when the key is set, so busy sets it and
                // small and fresh leave it out; the recorder then sees the field as optional.
                confText += "\nRULEBOOK_SOURCE=builtin\n";            }
            Files.writeString(conf, confText, StandardCharsets.UTF_8);
            try (Server server = Server.boot(dir)) {
                if ("busy".equals(sample)) {
                    // An upgraded server that never set these keys: the Overview carries the one-time notice.
                    dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.onBoot(
                            WatchtowerPaths.statePath(dir),
                            dev.mcstatus.watchtower.core.config.WatchtowerConf.empty(), false);
                }
                Server.installPlayerWindow(sample);
                Server.installPlayerHistory(dir, "busy".equals(sample));
                if ("busy".equals(sample)) {
                    // R65 T14: the other samples boot with no database probe, so they answer "could not check". busy
                    // answers as a JSON server where SQLite can run (available, no reason), so the recorder sees
                    // sqliteUnavailableReason as optional, as the jar sends it (StorageApi.document drops the null).
                    StorageApi.facts(dir).probe(c -> new dev.mcstatus.watchtower.core.storage.StorageFacts.Availability(true, null));
                    // beta.4 2.1: on NeoForge the jar knows which mod owns each config file; the other samples have
                    // no owner list, so the recorder sees owner_mod_id as optional.
                    dev.mcstatus.watchtower.core.config.ConfigOwners.set(
                            () -> Map.of("config/create-server.toml", "create"));
                    // beta.4 1.7: a check that found no rulebook for this jar (404) carries last_reason_code.
                    Path status = dev.mcstatus.watchtower.core.WatchtowerFiles.rulebookStatus(dir);
                    Files.createDirectories(status.getParent());
                    Files.writeString(status, "{\"last_result\":\"failed\",\"last_reason\":"
                            + new com.google.gson.JsonPrimitive(dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                                    "text.outbound.rulebook_status",
                                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values("code", "404")))
                            + "}", StandardCharsets.UTF_8);
                } else {
                    dev.mcstatus.watchtower.core.config.ConfigOwners.set(null);
                }
                for (Request request : requests) {
                    for (String query : request.queriesFor(sample)) {
                        String target = query.isEmpty() ? request.path : request.path + "?" + query;
                        // beta.6: lookup is off in every sample, so busy answers this one route from a cache hit
                        // made just for it (the text) and small answers null.
                        Answer answer = "busy".equals(sample) && "/api/mods/modrinth-text".equals(request.path)
                                ? withCachedModrinthText(dir, conf, () -> server.get(target))
                                : server.get(target);
                        JsonElement json = answer.json();
                        if (answer.status / 100 != 2 || json == null) {
                            skipped.add(skippedRow(target, sample, answer, json));
                            continue;
                        }
                        if ("busy".equals(sample) && "/api/performance/dashboard".equals(request.path)) {
                            addSlowDiskCard(json);
                        }
                        if ("busy".equals(sample) && ("/api/ops-cache".equals(request.path)
                                || "/api/reports/latest".equals(request.path))) {
                            capPointsAt(json);
                        }
                        if ("small".equals(sample) && "/api/reports/latest".equals(request.path)) {
                            // Rulebook fact-check B1: a server with no player source (no tick file, no native list yet) has no
                            // players_online_now. The small sample boots with a source, so drop the key here to record it as optional.
                            dropPlayersOnlineNow(json);
                        }
                        WireShape one = WireShape.of(json, maps, notMaps.getOrDefault(request.path, Set.of()));
                        shapes.merge(request.path, one, WireShape::merge);
                    }
                }
            }
        }

        dev.mcstatus.watchtower.core.config.ConfigOwners.set(null);
        Map<String, String> files = new TreeMap<>();
        for (Map.Entry<String, WireShape> e : shapes.entrySet()) {
            String name = slug(e.getKey()) + ".shape.json";
            Path existing = contract.resolve(name);
            JsonObject onDisk = Files.exists(existing)
                    ? JsonParser.parseString(Files.readString(existing, StandardCharsets.UTF_8)).getAsJsonObject()
                    : null;
            files.put(name, renderShape(withLiveFields(e.getValue().toJson(e.getKey()), onDisk)));
        }
        WireWrites.Output writes = WireWrites.build(repoRoot(), liveRoutes());
        files.put("routes.json", renderRoutes());
        files.put("writes.json", WireWrites.render(writes.writes()));
        skipped.addAll(writes.skipped());
        files.put("skipped.json", renderSkipped(skipped));

        if (record) {
            for (Map.Entry<String, String> e : files.entrySet()) {
                Files.writeString(contract.resolve(e.getKey()), e.getValue(), StandardCharsets.UTF_8);
            }
            List<String> stale = staleShapes(contract, files.keySet());
            if (!stale.isEmpty()) {
                fail("shape files on disk that no request recorded (remove them by hand)\n" + String.join("\n", stale));
            }
            return;
        }

        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            Path file = contract.resolve(e.getKey());
            if (!Files.exists(file)) {
                problems.add(e.getKey() + ": not on disk");
                continue;
            }
            String onDisk = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            if (onDisk.equals(e.getValue())) {
                continue;
            }
            if (e.getKey().endsWith(".shape.json")) {
                WireShape was = WireShape.fromJson(JsonParser.parseString(onDisk).getAsJsonObject());
                WireShape now = WireShape.fromJson(JsonParser.parseString(e.getValue()).getAsJsonObject());
                List<String> lines = WireShape.diff(was, now);
                problems.add(e.getKey() + " changed" + (lines.isEmpty() ? " (layout only)" : ":\n  "
                        + String.join("\n  ", lines)));
            } else {
                problems.add(e.getKey() + " changed");
            }
        }
        problems.addAll(staleShapes(contract, files.keySet()));
        if (!problems.isEmpty()) {
            fail("The wire changed. If it should, re-record with -Dwire.record=true and review the diff.\n"
                    + String.join("\n", problems));
        }
    }

    // ---- canned internet (R52 T6a) ----

    /** The GitHub releases answer: a draft that is skipped, then the newest published release with its jar. */
    static final String GITHUB_RELEASES = """
            [
              {"tag_name":"v1.3.0","draft":true,"published_at":null,"html_url":"https://github.com/djinnbanter/WatchTower/releases/tag/untagged-1","assets":[]},
              {"tag_name":"v1.1.4","draft":false,"published_at":"2026-10-02T15:41:07Z",
               "html_url":"https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.4",
               "assets":[{"name":"watchtower-neoforge-1.1.4+mc1.21.jar",
                          "browser_download_url":"https://github.com/djinnbanter/WatchTower/releases/download/v1.1.4/watchtower-neoforge-1.1.4+mc1.21.jar"}]}
            ]
            """;

    /** The Modrinth version list for one project, newest first, in the shape api.modrinth.com sends. */
    static final String MODRINTH_VERSIONS = """
            [
              {"id":"gG7zRrvL","project_id":"AANobbMI","author_id":"DzLrfrbK","featured":true,
               "name":"Sodium 0.6.13","version_number":"mc1.21.1-0.6.13-neoforge",
               "changelog":"Fixes a crash when resource packs change chunk meshing while a world loads.",
               "game_versions":["1.21.1"],"version_type":"release","loaders":["neoforge"],
               "date_published":"2026-09-11T09:12:44.210000Z","downloads":1894210,
               "dependencies":[],
               "files":[{"hashes":{"sha1":"5b2c0d1d1ac1f55e1f6d2f8bb60e0f4b9d4d7a31","sha512":"8d4e9a0b2f7c61d3e5a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4"},
                        "url":"https://cdn.modrinth.com/data/AANobbMI/versions/gG7zRrvL/sodium-neoforge-0.6.13%2Bmc1.21.1.jar",
                        "filename":"sodium-neoforge-0.6.13+mc1.21.1.jar","primary":true,"size":1236480,"file_type":null}]},
              {"id":"u1OEc3sB","project_id":"AANobbMI","author_id":"DzLrfrbK","featured":false,
               "name":"Sodium 0.6.12","version_number":"mc1.21.1-0.6.12-neoforge",
               "changelog":"Improves chunk build times on servers with many loaded regions.",
               "game_versions":["1.21.1"],"version_type":"release","loaders":["neoforge"],
               "date_published":"2026-08-28T17:03:19.554000Z","downloads":2210377,
               "dependencies":[],
               "files":[{"hashes":{"sha1":"a41f3c90e7d8b25c6f1e0d9a8b7c6d5e4f3a2b1c","sha512":"1f0e9d8c7b6a5948372615049382716059483726150493827160594837261504938271605948372615049382716059483726150493827160594837261504938271a"},
                        "url":"https://cdn.modrinth.com/data/AANobbMI/versions/u1OEc3sB/sodium-neoforge-0.6.12%2Bmc1.21.1.jar",
                        "filename":"sodium-neoforge-0.6.12+mc1.21.1.jar","primary":true,"size":1229312,"file_type":null}]}
            ]
            """;

    /**
     * An {@link java.net.http.HttpClient} that answers only the two canned addresses and 404s the rest. It runs
     * the same body handler {@code Outbound} gives the real client, so the byte cap and the status checks stay real.
     */
    static final class CannedInternet extends java.net.http.HttpClient {
        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request, java.net.http.HttpResponse.BodyHandler<T> handler) {
            java.net.URI uri = request.uri();
            int status = 404;
            String body = "{\"error\":\"not_found\"}";
            if ("api.github.com".equals(uri.getHost())
                    && uri.getPath().equals("/repos/djinnbanter/WatchTower/releases")) {
                status = 200;
                body = GITHUB_RELEASES;
            } else if ("api.modrinth.com".equals(uri.getHost())
                    && uri.getPath().matches("/v2/project/[A-Za-z0-9]+/version")) {
                status = 200;
                body = MODRINTH_VERSIONS;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            java.net.http.HttpHeaders headers = java.net.http.HttpHeaders.of(
                    Map.of("Content-Type", List.of("application/json"),
                            "Content-Length", List.of(String.valueOf(bytes.length))),
                    (a, b) -> true);
            int code = status;
            java.net.http.HttpResponse.ResponseInfo info = new java.net.http.HttpResponse.ResponseInfo() {
                public int statusCode() { return code; }
                public java.net.http.HttpHeaders headers() { return headers; }
                public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_1_1; }
            };
            java.net.http.HttpResponse.BodySubscriber<T> subscriber = handler.apply(info);
            subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                public void request(long n) { }
                public void cancel() { }
            });
            subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(bytes)));
            subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(value -> new java.net.http.HttpResponse<T>() {
                public int statusCode() { return code; }
                public java.net.http.HttpRequest request() { return request; }
                public java.util.Optional<java.net.http.HttpResponse<T>> previousResponse() { return java.util.Optional.empty(); }
                public java.net.http.HttpHeaders headers() { return headers; }
                public T body() { return value; }
                public java.util.Optional<javax.net.ssl.SSLSession> sslSession() { return java.util.Optional.empty(); }
                public java.net.URI uri() { return uri; }
                public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_1_1; }
            });
        }

        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request, java.net.http.HttpResponse.BodyHandler<T> handler,
                java.net.http.HttpResponse.PushPromiseHandler<T> push) {
            return sendAsync(request, handler);
        }

        @Override
        public <T> java.net.http.HttpResponse<T> send(java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
            try {
                return sendAsync(request, handler).get();
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException(e.getCause());
            }
        }

        @Override public java.util.Optional<java.net.CookieHandler> cookieHandler() { return java.util.Optional.empty(); }
        @Override public java.util.Optional<java.time.Duration> connectTimeout() { return java.util.Optional.empty(); }
        @Override public Redirect followRedirects() { return Redirect.NEVER; }
        @Override public java.util.Optional<java.net.ProxySelector> proxy() { return java.util.Optional.empty(); }
        @Override public javax.net.ssl.SSLContext sslContext() { throw new UnsupportedOperationException(); }
        @Override public javax.net.ssl.SSLParameters sslParameters() { return new javax.net.ssl.SSLParameters(); }
        @Override public java.util.Optional<java.net.Authenticator> authenticator() { return java.util.Optional.empty(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public java.util.Optional<java.util.concurrent.Executor> executor() { return java.util.Optional.empty(); }
    }

    // ---- contract inputs ----

    record Request(String path, List<String> query, Map<String, List<String>> samples, String skip) {
        List<String> queriesFor(String sample) {
            if (skip != null) {
                return List.of();
            }
            if (samples != null) {
                return samples.getOrDefault(sample, List.of());
            }
            return query;
        }
    }

    static List<Request> loadRequests(Path file) throws IOException {
        assertTrue(Files.exists(file), "missing " + file);
        JsonObject doc = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        List<Request> out = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        for (JsonElement el : doc.getAsJsonArray("requests")) {
            JsonObject row = el.getAsJsonObject();
            String path = row.get("path").getAsString();
            assertTrue(seen.add(path), "requests.json lists " + path + " twice");
            List<String> query = row.has("query") ? strings(row.getAsJsonArray("query")) : List.of("");
            Map<String, List<String>> samples = null;
            if (row.has("samples")) {
                samples = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> s : row.getAsJsonObject("samples").entrySet()) {
                    assertTrue(SAMPLES.contains(s.getKey()), "requests.json names unknown sample " + s.getKey());
                    samples.put(s.getKey(), strings(s.getValue().getAsJsonArray()));
                }
            }
            String skip = row.has("skip") ? row.get("skip").getAsString() : null;
            out.add(new Request(path, query, samples, skip));
        }
        return out;
    }

    private static List<String> strings(JsonArray array) {
        List<String> out = new ArrayList<>();
        array.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    static Set<String> loadMaps(Path file) throws IOException {
        assertTrue(Files.exists(file), "missing " + file);
        Set<String> out = new TreeSet<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String t = line.strip();
            if (!t.isEmpty() && !t.startsWith("#")) {
                out.add(t);
            }
        }
        return out;
    }

    /** The root, written in {@code not-maps.txt} where a path would go. */
    static final String ROOT = "(root)";

    /**
     * D19: {@code not-maps.txt}, one {@code <route> <path> -- <reason>} per line ({@code (root)} for the root).
     * Gives route to the exact paths that stay typed objects past the 32-key rule. A line with no reason fails.
     */
    static Map<String, Set<String>> loadNotMaps(Path file) throws IOException {
        assertTrue(Files.exists(file), "missing " + file);
        Map<String, Set<String>> out = new TreeMap<>();
        int n = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            n++;
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            int cut = t.indexOf(" -- ");
            String reason = cut < 0 ? "" : t.substring(cut + 4).strip();
            String[] head = (cut < 0 ? t : t.substring(0, cut)).strip().split("\\s+");
            if (reason.isEmpty() || head.length != 2 || !head[0].startsWith("/")) {
                throw new IllegalArgumentException(file.getFileName() + ":" + n
                        + " needs '<route> <path> -- <reason>': " + t);
            }
            out.computeIfAbsent(head[0], k -> new TreeSet<>()).add(ROOT.equals(head[1]) ? "" : head[1]);
        }
        return out;
    }

    // ---- where things live ----

    /** The repo root: the first folder up from the test's working folder that holds settings.gradle. */
    static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null) {
            if (Files.exists(p.resolve("settings.gradle")) || Files.exists(p.resolve("settings.gradle.kts"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new IllegalStateException("No settings.gradle above " + Path.of("").toAbsolutePath());
    }

    static Path contractDir() {
        return repoRoot().resolve("contracts").resolve("wire");
    }

    /**
     * Rulebook fact-check B7: the slow-disk card needs write latency over the limit, and no sample is slow enough, so the
     * recorder adds the card as DiskIoLagAlign.card writes it. Without it the wire shape would lose summary,
     * co_occur_minutes and high_mspt_minutes, which the jar still sends on that card.
     */
    private static void addSlowDiskCard(JsonElement json) {
        if (json != null && json.isJsonObject() && json.getAsJsonObject().has("insights")
                && json.getAsJsonObject().get("insights").isJsonArray()) {
            JsonObject card = new JsonObject();
            card.addProperty("id", "disk_io_lag_align");
            card.addProperty("severity", "warning");
            card.addProperty("title", "Disk writes were slow while the server lagged");
            card.addProperty("summary", "Slow disk writes and high tick time overlapped.");
            card.addProperty("detail", "Slow disk writes and high tick time overlapped.");
            card.addProperty("tab", "performance");
            card.addProperty("co_occur_minutes", 4);
            card.addProperty("high_mspt_minutes", 6);
            json.getAsJsonObject().getAsJsonArray("insights").add(card);
        }
    }

    /**
     * Runs one request with Modrinth lookup on and a cache hit for the create jar, then puts the conf back and
     * removes the cache, so no other route sees either.
     */
    private static Answer withCachedModrinthText(Path dir, Path conf, java.util.function.Supplier<Answer> request)
            throws Exception {
        String confBefore = Files.readString(conf, StandardCharsets.UTF_8);
        Path cache = WatchtowerFiles.modrinthCache(dir);
        Path jar = dir.resolve("mods").resolve("create-6.0.10.jar");
        JsonObject entry = new JsonObject();
        entry.addProperty("project_id", "LNytGWDc");
        entry.addProperty("slug", "create");
        entry.addProperty("client_side", "required");
        entry.addProperty("server_side", "required");
        entry.addProperty("title", "Create");
        entry.addProperty("fetched_at", java.time.Instant.now().toString());
        entry.addProperty("body", "## Create\nBuild contraptions with rotating parts.\n");
        JsonObject entries = new JsonObject();
        entries.add(dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.sha512Hex(jar), entry);
        JsonObject root = new JsonObject();
        root.addProperty("schema", 3);
        root.add("entries", entries);
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, root.toString(), StandardCharsets.UTF_8);
        Files.writeString(conf, confBefore + "\nMODRINTH_LOOKUP=true\n", StandardCharsets.UTF_8);
        try {
            return request.get();
        } finally {
            Files.writeString(conf, confBefore, StandardCharsets.UTF_8);
            Files.deleteIfExists(cache);
        }
    }

    /**
     * Beta.5 code review: a row whose lines point at more than 50 mods carries points_at_more. No sample log names that
     * many, so the recorder writes such a list on the first row with points_at, through ModLogCause.putPointsAt as
     * the scan does. Without it the wire shape would lose points_at_more, which the jar still sends.
     */
    private static void capPointsAt(JsonElement json) {
        if (json == null || !json.isJsonObject()) {
            return;
        }
        JsonObject root = json.getAsJsonObject();
        JsonElement rows = null;
        if (root.has("mod_log_errors") && root.get("mod_log_errors").isJsonObject()) {
            rows = root.getAsJsonObject("mod_log_errors").get("entries");
        } else if (root.has("facts") && root.get("facts").isJsonObject()
                && root.getAsJsonObject("facts").has("optional")) {
            rows = root.getAsJsonObject("facts").getAsJsonObject("optional").get("mod_log_errors");
        }
        if (rows == null || !rows.isJsonArray()) {
            return;
        }
        for (JsonElement el : rows.getAsJsonArray()) {
            if (el.isJsonObject() && el.getAsJsonObject().has("points_at")) {
                Map<String, Integer> lines = new java.util.LinkedHashMap<>();
                for (int i = 0; i < 52; i++) {
                    lines.put(String.format("addon_%02d", i), 52 - i);
                }
                dev.mcstatus.watchtower.core.analyze.ModLogCause.putPointsAt(el.getAsJsonObject(), lines,
                        dev.mcstatus.watchtower.core.collect.mods.KnownModIds.NONE);
                return;
            }
        }
    }

    private static void dropPlayersOnlineNow(JsonElement json) {
        if (json != null && json.isJsonObject() && json.getAsJsonObject().has("facts")
                && json.getAsJsonObject().get("facts").isJsonObject()) {
            JsonObject facts = json.getAsJsonObject().getAsJsonObject("facts");
            if (facts.has("minecraft") && facts.get("minecraft").isJsonObject()) {
                facts.getAsJsonObject("minecraft").remove("players_online_now");
            }
        }
    }

    static Path samplesDir() {
        return repoRoot().resolve("samples").resolve("fixtures").resolve("wire-servers");
    }

    /** {@code /api/overview/meta} gives {@code overview-meta}. */
    static String slug(String route) {
        String s = route.startsWith("/api/") ? route.substring("/api/".length()) : route.replaceFirst("^/", "");
        return s.replace('/', '-');
    }

    private static List<String> staleShapes(Path dir, Set<String> wanted) throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".shape.json") && !wanted.contains(n))
                    .sorted()
                    .map(n -> n + ": no request recorded it")
                    .toList();
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        assertTrue(Files.isDirectory(from), "missing sample " + from);
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : walk.sorted().toList()) {
                Path dest = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else {
                    Files.copy(p, dest, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    // ---- host disk and history times (T5b) ----

    /**
     * The disk each sample reports, as {@code HostMetricsCollector.readDiskSpaceGb} gives it: use %, free GB,
     * total GB. The jar reads it with {@code df}, which Git Bash has and PowerShell has not, so the recorded
     * {@code disk_nudge} changed with the shell. The recorder pins the reading; the jar's own code still builds
     * every answer from it. busy: 82 % as its facts, brief, rollups and {@code disk_jump} say, and less free than
     * the newest backup (14.6 GB), so the {@code disk_low} nudge is recorded (T5b fix round 2). small: 31 % as its
     * facts say.
     */
    private static final Map<String, double[]> HOST_DISK = Map.of(
            "small", new double[] {31, 110.4, 160.0},
            "busy", new double[] {82, 14.09, 78.24},
            "fresh", new double[] {16, 33.6, 40.0});

    static JsonObject pinnedDisk(String sample) {
        JsonObject disk = new JsonObject();
        double[] d = HOST_DISK.get(sample);
        disk.addProperty("disk_available", d != null);
        if (d != null) {
            disk.addProperty("disk_use_pct", (int) d[0]);
            disk.addProperty("disk_free_gb", d[1]);
            disk.addProperty("disk_total_gb", d[2]);
        }
        return disk;
    }

    /** The history files whose readers keep only rows inside a window that ends now. */
    static final List<String> HISTORY_FILES = List.of(WatchtowerFiles.LIVE_HISTORY_FILENAME,
            WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME);

    /**
     * Whole seconds to add to every history time so the newest one lands on the last whole minute before
     * {@code now}. A whole number of minutes, so minute rollup rows stay on the minute. 0 with no times.
     */
    static long historyShift(List<JsonObject> docs, java.time.Instant now) {
        long newest = Long.MIN_VALUE;
        for (JsonObject doc : docs) {
            for (JsonObject point : historyPoints(doc)) {
                newest = Math.max(newest, java.time.Instant.parse(timeOf(point).getAsString()).getEpochSecond());
            }
        }
        if (newest == Long.MIN_VALUE) {
            return 0;
        }
        long target = now.getEpochSecond() - Math.floorMod(now.getEpochSecond(), 60) - 60;
        return Math.floorDiv(target - newest, 60) * 60;
    }

    /**
     * Board data carry-over: a bin with no readings sends null for {@code mspt_p95}, {@code heap_avg_gb} and
     * {@code cpu_avg_pct}. The copy of the busiest band (6 players and up in the busy sample) loses those three
     * minute values, so the recorder sees a bin where they are null and the shape says number or null.
     */
    static void thinBusiestBand(JsonObject doc) {
        if (!doc.has("rows") || !doc.get("rows").isJsonArray()) {
            return;
        }
        for (JsonElement el : doc.getAsJsonArray("rows")) {
            if (el.isJsonObject() && el.getAsJsonObject().has("players_max")
                    && el.getAsJsonObject().get("players_max").getAsInt() >= 6) {
                JsonObject row = el.getAsJsonObject();
                row.remove("mspt_p95");
                row.remove("heap_used_gb_avg");
                row.remove("cpu_pct_avg");
            }
        }
    }

    /** Moves every {@code rows[].ts} (rollups) and {@code series.*[].t} (live history) by {@code deltaSec}. */
    static void shiftHistory(JsonObject doc, long deltaSec) {
        for (JsonObject point : historyPoints(doc)) {
            String key = point.has("ts") ? "ts" : "t";
            point.addProperty(key, java.time.Instant.parse(point.get(key).getAsString()).plusSeconds(deltaSec).toString());
        }
    }

    /**
     * Moves every ops-cache {@code activity.events[].time} by {@code deltaSec} (T6, D27): {@code /api/activity}
     * keeps only events inside a window that ends now, so the events move with the history. Nothing else moves.
     */
    static void shiftActivity(JsonObject opsCache, long deltaSec) {
        if (!opsCache.has("activity") || !opsCache.get("activity").isJsonObject()) {
            return;
        }
        JsonObject activity = opsCache.getAsJsonObject("activity");
        if (!activity.has("events") || !activity.get("events").isJsonArray()) {
            return;
        }
        for (JsonElement el : activity.getAsJsonArray("events")) {
            if (el.isJsonObject() && el.getAsJsonObject().has("time")) {
                JsonObject ev = el.getAsJsonObject();
                ev.addProperty("time", java.time.Instant.parse(ev.get("time").getAsString()).plusSeconds(deltaSec).toString());
            }
        }
    }

    /** Moves ops-cache {@code crashes} timestamps with the history so live pre-crash context hits live points. */
    static void shiftCrashes(JsonObject opsCache, long deltaSec) {
        if (!opsCache.has("crashes") || !opsCache.get("crashes").isJsonObject()) {
            return;
        }
        JsonObject crashes = opsCache.getAsJsonObject("crashes");
        shiftCrashRow(crashes.has("latest") && crashes.get("latest").isJsonObject() ? crashes.getAsJsonObject("latest") : null, deltaSec);
        shiftCrashRow(crashes.has("latest_unreviewed") && crashes.get("latest_unreviewed").isJsonObject() ? crashes.getAsJsonObject("latest_unreviewed") : null, deltaSec);
        if (crashes.has("entries") && crashes.get("entries").isJsonArray()) {
            for (JsonElement el : crashes.getAsJsonArray("entries")) {
                if (el.isJsonObject()) {
                    shiftCrashRow(el.getAsJsonObject(), deltaSec);
                }
            }
        }
    }

    private static void shiftCrashRow(JsonObject row, long deltaSec) {
        if (row == null) {
            return;
        }
        if (row.has("time") && row.get("time").isJsonPrimitive()) {
            try {
                row.addProperty("time", java.time.Instant.parse(row.get("time").getAsString()).plusSeconds(deltaSec).toString());
            } catch (RuntimeException ignored) {
            }
        }
        if (row.has("mtime") && row.get("mtime").isJsonPrimitive() && row.get("mtime").getAsJsonPrimitive().isNumber()) {
            long m = row.get("mtime").getAsLong();
            if (m > 0) {
                row.addProperty("mtime", m > 1_000_000_000_000L ? m + deltaSec * 1000L : m + deltaSec);
            }
        }
    }

    /**
     * The recorded shape doc plus the {@code "source": "live"} entries of the file on disk that the samples do
     * not record (D3, D-50: {@code tools/record-wire-live.mjs} writes them from a live jar). A path the samples
     * record wins. Fields stay in path order, as {@link WireShape#toJson} writes them.
     */
    static JsonObject withLiveFields(JsonObject recorded, JsonObject onDisk) {
        if (onDisk == null || !onDisk.has("fields") || !onDisk.get("fields").isJsonObject()) {
            return recorded;
        }
        JsonObject recordedFields = recorded.getAsJsonObject("fields");
        TreeMap<String, JsonElement> merged = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : recordedFields.entrySet()) {
            merged.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, JsonElement> e : onDisk.getAsJsonObject("fields").entrySet()) {
            JsonElement v = e.getValue();
            boolean live = v.isJsonObject() && v.getAsJsonObject().has("source")
                    && "live".equals(v.getAsJsonObject().get("source").getAsString());
            if (live && !merged.containsKey(e.getKey())) {
                merged.put(e.getKey(), v.deepCopy());
            }
        }
        if (merged.size() == recordedFields.size()) {
            return recorded;
        }
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> e : recorded.entrySet()) {
            if (!"fields".equals(e.getKey())) {
                out.add(e.getKey(), e.getValue());
            }
        }
        JsonObject fields = new JsonObject();
        merged.forEach(fields::add);
        out.add("fields", fields);
        return out;
    }

    private static List<JsonObject> historyPoints(JsonObject doc) {
        List<JsonObject> out = new ArrayList<>();
        if (doc.has("rows") && doc.get("rows").isJsonArray()) {
            for (JsonElement row : doc.getAsJsonArray("rows")) {
                if (row.isJsonObject() && row.getAsJsonObject().has("ts")) {
                    out.add(row.getAsJsonObject());
                }
            }
        }
        if (doc.has("series") && doc.get("series").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : doc.getAsJsonObject("series").entrySet()) {
                if (!e.getValue().isJsonArray()) {
                    continue;
                }
                for (JsonElement p : e.getValue().getAsJsonArray()) {
                    if (p.isJsonObject() && p.getAsJsonObject().has("t")) {
                        out.add(p.getAsJsonObject());
                    }
                }
            }
        }
        return out;
    }

    private static JsonElement timeOf(JsonObject point) {
        return point.has("ts") ? point.get("ts") : point.get("t");
    }

    /**
     * The sample's history files hold the snapshot's times; the jar's readers keep only rows inside a window
     * that ends now. Moves the copies (never the sample) so the newest point is a minute old.
     */
    private static void moveHistoryToNow(Path serverDir) throws IOException {
        Path root = WatchtowerFiles.root(serverDir);
        Map<Path, JsonObject> docs = new LinkedHashMap<>();
        for (String name : HISTORY_FILES) {
            Path file = root.resolve(name);
            if (Files.isRegularFile(file)) {
                docs.put(file, JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject());
            }
        }
        long delta = historyShift(new ArrayList<>(docs.values()), java.time.Instant.now());
        for (Map.Entry<Path, JsonObject> e : docs.entrySet()) {
            shiftHistory(e.getValue(), delta);
            thinBusiestBand(e.getValue());
            Files.writeString(e.getKey(), GSON.toJson(e.getValue()) + "\n", StandardCharsets.UTF_8);
        }
        Path ops = root.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        if (delta != 0 && Files.isRegularFile(ops)) {
            JsonObject doc = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
            shiftActivity(doc, delta);
            shiftCrashes(doc, delta);
            // GSON here does not serialize nulls, so this rewrite drops the copy's null members on purpose: the jar
            // drops them the same way on the wire and when it saves ops-cache (JsonOpsStore), so the answers match.
            Files.writeString(ops, GSON.toJson(doc) + "\n", StandardCharsets.UTF_8);
        }
    }

    // ---- sample names (D8) ----

    private static final Pattern MOD_ID = Pattern.compile("modId\\s*=\\s*\"([^\"]+)\"");
    private static final Set<String> NAME_KEYS = Set.of("player", "player_name", "username", "players_online_names");

    /** Every player name, mod id and file name in the sample servers. */
    static Set<String> sampleNames() throws IOException {
        Set<String> out = new TreeSet<>();
        try (Stream<Path> walk = Files.walk(samplesDir())) {
            for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                String name = p.getFileName().toString();
                out.add(name);
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".jar")) {
                    readModIds(p, out);
                } else if (lower.endsWith(".json")) {
                    try {
                        collectNames(JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)), null, out);
                    } catch (RuntimeException ignored) {
                        // not JSON after all: its file name is enough
                    }
                }
            }
        }
        return out;
    }

    private static void readModIds(Path jar, Set<String> out) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (String entryName : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml")) {
                ZipEntry entry = zip.getEntry(entryName);
                if (entry == null) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Matcher m = MOD_ID.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    while (m.find()) {
                        out.add(m.group(1));
                    }
                }
            }
        }
    }

    /** Player names sit under name-like keys or in players[] rows; mod ids sit in mods[] rows. */
    private static void collectNames(JsonElement el, String key, Set<String> out) {
        if (el == null || el.isJsonNull()) {
            return;
        }
        if (el.isJsonPrimitive()) {
            if (key != null && NAME_KEYS.contains(key) && el.getAsJsonPrimitive().isString()) {
                out.add(el.getAsString());
            }
            return;
        }
        if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                if (item.isJsonObject() && key != null) {
                    JsonObject row = item.getAsJsonObject();
                    if (key.equals("players")) {
                        addString(row, "name", out);
                    } else if (key.equals("mods")) {
                        addString(row, "id", out);
                        addString(row, "mod_id", out);
                    }
                }
                collectNames(item, key, out);
            }
            return;
        }
        for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
            collectNames(e.getValue(), e.getKey(), out);
        }
    }

    private static void addString(JsonObject row, String field, Set<String> out) {
        JsonElement v = row.get(field);
        if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
            out.add(v.getAsString());
        }
    }

    /**
     * Fixed field names, written as literals by a Java writer, that happen to equal a sample mod id. Each is one
     * exact route and path, so the same word anywhere else still fails the check.
     */
    static final Map<String, String> FIELD_NAMES = Map.ofEntries(
            Map.entry("/api/reports/latest facts.minecraft", "FactsBuilder.java:798 facts.add(\"minecraft\", ...)"),
            Map.entry("/api/spark/profile spark_profile.platform", "SparkParser.java:112 out.add(\"platform\", ...)"),
            Map.entry("/api/spark/profile spark_profile.platform.minecraft",
                    "SparkParser.java:580 addProperty(\"minecraft\", ...)"),
            Map.entry("/api/reports/latest facts.optional.spark_profile.platform",
                    "SparkParser.java:112 out.add(\"platform\", ...), stored by StagingBuilder.java:514"),
            Map.entry("/api/reports/latest facts.optional.spark_profile.platform.minecraft",
                    "SparkParser.java:580 addProperty(\"minecraft\", ...), stored by StagingBuilder.java:514"),
            Map.entry("/api/ops-cache join_clinic.entries[].platform",
                    "JoinClinicAnalyzer.java:270 addProperty(\"platform\", ...)"),
            Map.entry("/api/support/catalog spark", "SupportBundleCatalog.java:52 out.add(\"spark\", ...)"),
            Map.entry("/api/support/catalog spark[]", "SupportBundleCatalog.java:52 out.add(\"spark\", ...)"),
            Map.entry("/api/server-facts minecraft", "ServerFactsRoutes.build out.addProperty(\"minecraft\", ...)"),
            Map.entry("/api/server-facts spark", "ServerFactsRoutes.build out.add(\"spark\", ...)"),
            Map.entry("/api/server-facts watchtower", "ServerFactsRoutes.build out.addProperty(\"watchtower\", ...)"));

    /**
     * One line, {@code route path}, per recorded path whose own key (the last part, {@code []} marks off) is one
     * of {@code names}, unless {@link #FIELD_NAMES} lists that exact route and path.
     */
    static List<String> leaks(String route, WireShape shape, Set<String> names) {
        List<String> out = new ArrayList<>();
        for (String path : shape.fields().keySet()) {
            String last = path.substring(path.lastIndexOf('.') + 1);
            while (last.endsWith(WireShape.ITEMS)) {
                last = last.substring(0, last.length() - WireShape.ITEMS.length());
            }
            String where = route + " " + path;
            if (!last.isEmpty() && names.contains(last) && !FIELD_NAMES.containsKey(where)) {
                out.add(where);
            }
        }
        return out;
    }

    // ---- rendering ----

    /** One field per line, so a review diff shows the field that moved. */
    static String renderShape(JsonObject doc) {
        StringBuilder sb = new StringBuilder("{\n");
        sb.append("  \"route\": ").append(GSON.toJson(doc.get("route"))).append(",\n");
        if (doc.has("root")) {
            sb.append("  \"root\": ").append(GSON.toJson(doc.get("root"))).append(",\n");
        }
        JsonObject fields = doc.getAsJsonObject("fields");
        if (fields.size() == 0) {
            sb.append("  \"fields\": {}\n}\n");
            return sb.toString();
        }
        sb.append("  \"fields\": {\n");
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : fields.entrySet()) {
            lines.add("    " + GSON.toJson(e.getKey()) + ": " + GSON.toJson(e.getValue()));
        }
        sb.append(String.join(",\n", lines)).append("\n  }\n}\n");
        return sb.toString();
    }

    /** D13: the live route list, not the frozen routes-before.json. */
    static List<Route> liveRoutes() {
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        return new ArrayList<>(DashboardHttpServer.dashboardRoutes(deps));
    }

    /** R65 T12 (WIRE-07): the JSON keys each POST and PUT handler reads. */
    static String renderWrites() throws IOException {
        return WireWrites.render(WireWrites.build(repoRoot(), liveRoutes()).writes());
    }

    static String renderRoutes() {
        List<Route> routes = liveRoutes();
        routes.sort(Comparator.comparing(Route::path).thenComparing(r -> String.join(",", new TreeSet<>(r.methods()))));
        List<String> lines = new ArrayList<>();
        for (Route route : routes) {
            JsonObject row = new JsonObject();
            row.addProperty("path", route.path());
            JsonArray methods = new JsonArray();
            new TreeSet<>(route.methods()).forEach(methods::add);
            row.add("methods", methods);
            row.addProperty("access", route.access().name());
            if (route.access() == dev.mcstatus.watchtower.http.Access.CAPABILITY) {
                row.addProperty("capability", route.capability());
            }
            lines.add("    " + GSON.toJson(row));
        }
        return "{\n  \"note\": \"R45 D13. The dashboard route table as DashboardHttpServer.dashboardRoutes builds it."
                + " Written by WireShapeRecorder.\",\n  \"count\": " + routes.size() + ",\n  \"routes\": [\n"
                + String.join(",\n", lines) + "\n  ]\n}\n";
    }

    private static JsonObject skippedRow(String target, String sample, Answer answer, JsonElement json) {
        JsonObject row = new JsonObject();
        row.addProperty("route", target);
        row.addProperty("method", "GET");
        row.addProperty("sample", sample);
        row.addProperty("status", answer.status);
        if (answer.status / 100 == 2) {
            row.addProperty("reason", "not JSON (" + answer.contentType + ")");
        } else if (json != null && json.isJsonObject() && json.getAsJsonObject().has("error")
                && json.getAsJsonObject().get("error").isJsonPrimitive()) {
            row.addProperty("error", json.getAsJsonObject().get("error").getAsString());
        }
        return row;
    }

    static String renderSkipped(List<JsonObject> rows) {
        List<JsonObject> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((JsonObject r) -> r.get("route").getAsString())
                .thenComparing(r -> r.get("method").getAsString())
                .thenComparing(r -> r.has("sample") ? SAMPLES.indexOf(r.get("sample").getAsString()) : -1));
        StringBuilder sb = new StringBuilder("{\n  \"note\": \"R45 D4. Requests that did not answer 2xx JSON on a"
                + " sample, and (R65 T12) the POST and PUT routes that read no JSON body, which carry a reason. Every row has a"
                + " route and a method; a GET row also has a sample and a status. Written by WireShapeRecorder; compare mode fails when this list changes.\",\n");
        if (sorted.isEmpty()) {
            return sb.append("  \"skipped\": []\n}\n").toString();
        }
        List<String> lines = new ArrayList<>();
        for (JsonObject r : sorted) {
            lines.add("    " + GSON.toJson(r));
        }
        return sb.append("  \"skipped\": [\n").append(String.join(",\n", lines)).append("\n  ]\n}\n").toString();
    }

    // ---- the server (setup copied from DashboardBootTest) ----

    record Answer(int status, String contentType, String body) {
        JsonElement json() {
            String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
            if (!type.contains("json") || body == null || body.isBlank()) {
                return null;
            }
            try {
                return JsonParser.parseString(body);
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    static final class Server implements AutoCloseable {
        private final DashboardHttpServer dashboard;
        private final int port;
        private final String cookie;
        private final Path rollups;

        private Server(DashboardHttpServer dashboard, int port, String cookie, Path rollups) {
            this.dashboard = dashboard;
            this.port = port;
            this.cookie = cookie;
            this.rollups = rollups;
        }

        /** Recorder input that a running jar holds in memory: {@code wire-runtime/} in the sample (T5b). */
        static final String RUNTIME_DIR = "wire-runtime";

        /**
         * D21: the active mutate job, in {@code ModMutateJob.toJson} form, started the way a mutate route does.
         * The file carries no actor: the job belongs to the owner account this boot creates, as a route sets it.
         */
        private static void startMutateJob(Path serverDir, WatchtowerRuntimeState runtime, DashboardAuthRecord actor)
                throws IOException {
            Path file = serverDir.resolve(RUNTIME_DIR).resolve("active-mutate-job.json");
            if (!Files.isRegularFile(file)) {
                return;
            }
            ModMutateJob job = ModMutateJob.fromJson(Files.readString(file, StandardCharsets.UTF_8));
            assertTrue(job != null, "mutate job in " + file);
            assertTrue(job.actor_id == null && job.actor_name == null, "mutate job file names no actor: " + file);
            job.actor_id = actor.id;
            job.actor_name = actor.username;
            assertTrue(runtime.tryBeginMutate(job), "mutate job in " + file);
        }

        /** The extra dashboard accounts, made through the store the way the accounts routes do. */
        private static void addAccounts(Path serverDir, String ownerId) throws IOException {
            Path file = serverDir.resolve(RUNTIME_DIR).resolve("accounts.json");
            if (!Files.isRegularFile(file)) {
                return;
            }
            var store = DashboardAuthServices.store();
            JsonObject doc = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement el : doc.getAsJsonArray("accounts")) {
                JsonObject row = el.getAsJsonObject();
                String username = row.get("username").getAsString();
                store.createAccount(username, AccountRole.fromWire(row.get("role").getAsString()), ownerId);
                DashboardAuthRecord account = store.findByUsername(username);
                assertTrue(account != null, "account " + username);
                store.setCapabilities(account.id, strings(row.getAsJsonArray("capabilities")));
                if (row.has("signed_in") && row.get("signed_in").getAsBoolean()) {
                    store.recordLogin(account.id);
                }
            }
        }

        /**
         * The sample's history files, loaded into the live store the way {@code LiveMetricsService.bindServer}
         * loads them (live history, then rollups, and the rollups path bound to the store). The host sampler is
         * not started: live host readings are D3's live capture, not this fake server's.
         */
        private static Path bindHistory(FakeServerContext context, Path serverDir) throws IOException {
            ReportConfig config = ModReportConfig.forServer(context);
            JsonMetricsStore store = new JsonMetricsStore();
            store.configureLive(1, 2160, 30, WatchtowerPaths.liveHistoryPath(serverDir));
            Path rollups = WatchtowerPaths.performanceRollupsPath(serverDir);
            store.configureRollups(rollups, config.l1RetentionDays(), config.l1RollupEnabled());
            store.loadLive();
            store.loadRollups();
            setField(LiveMetricsService.class, LiveMetricsService.get(), "metrics", store);
            MetricsStores.bind(rollups, store);
            return rollups;
        }

        /** The df reading, pinned per sample (see {@link #HOST_DISK}); the jar's cache code still runs. */
        private static void pinHostDisk(boolean pin) {
            try {
                if (pin) {
                    java.lang.reflect.Method m = HostMetricsCollector.class.getDeclaredMethod("useDiskCacheHooksForTests",
                            java.util.function.Function.class, java.util.function.LongSupplier.class,
                            java.util.concurrent.Executor.class);
                    m.setAccessible(true);
                    java.util.function.Function<String, JsonObject> reader =
                            dir -> pinnedDisk(Path.of(dir).getFileName().toString());
                    java.util.function.LongSupplier clock = System::nanoTime;
                    java.util.concurrent.Executor inline = Runnable::run;
                    m.invoke(null, reader, clock, inline);
                } else {
                    java.lang.reflect.Method m = HostMetricsCollector.class.getDeclaredMethod("resetDiskCacheHooksForTests");
                    m.setAccessible(true);
                    m.invoke(null);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("HostMetricsCollector disk hooks are gone; update the recorder", e);
            }
        }

        static Server boot(Path serverDir) throws Exception {
            resetCaches();
            pinHostDisk(true);
            // bare metal on every OS: a VM or container host adds notes and labels to host_cpu_pct and mem_available_gb
            dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector.setProbesForTest(new boolean[] {false, false, false});
            installInternetFake();
            FakeServerContext context = new FakeServerContext(serverDir);
            ModRuntime.set(context, null);
            // DashboardBootTest binds no runtime state or scheduler; several GET routes need them (they answer 500).
            WatchtowerRuntimeState runtime = new WatchtowerRuntimeState();
            ModRuntime.bindServices(runtime, new WatchtowerScheduler());
            DashboardAuthServices.init(context);
            DashboardAuthRecord owner = DashboardAuthServices.store()
                    .findByUsername(DashboardAuthRecord.DEFAULT_USERNAME);
            assertTrue(owner != null, "default owner");
            DashboardAuthServices.store().setPassword(owner.id, OWNER_PASSWORD.toCharArray());
            SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                    owner.id, owner.username, AccountRole.OWNER, false, false, false,
                    SessionManager.DEFAULT_TTL_SECONDS);
            String cookie = DashboardAuthServices.sessions().cookieValue(state);
            addAccounts(serverDir, owner.id);
            startMutateJob(serverDir, runtime, owner);
            Path rollups = bindHistory(context, serverDir);
            // D4: the built-in book, installed the way boot does it (keyed load of current/, R15 D25).
            WatchtowerStorage.startRulebook(serverDir, context.logger(), FakeServerContext.MOD_VERSION);
            DashboardHttpServer dashboard = new DashboardHttpServer();
            dashboard.start(context, "127.0.0.1", 0);
            int port = dashboard.boundPort();
            assertTrue(port > 0, "dashboard did not bind");
            seedJobs();
            return new Server(dashboard, port, cookie, rollups);
        }

        /**
         * R49 T6: the health route lists what {@code Jobs} holds. The dashboard's own pool is there already; one
         * job that finished and one that failed make every field of a job line appear in the recording.
         */
        private static void seedJobs() throws Exception {
            dev.mcstatus.watchtower.runtime.Jobs jobs = WatchtowerRuntimeState.jobsOf(ModRuntime.state());
            runSeed(jobs, "wire-seed-ok", false);
            runSeed(jobs, "wire-seed-failed", true);
        }

        private static void runSeed(dev.mcstatus.watchtower.runtime.Jobs jobs, String name, boolean fail)
                throws Exception {
            var flight = jobs.<String>singleFlight(name, dev.mcstatus.watchtower.runtime.Owner.WORLD);
            var start = (dev.mcstatus.watchtower.runtime.SingleFlight.Started<String>) flight.start(() -> {
                if (fail) {
                    throw new IllegalStateException("seeded failure");
                }
                return "ok";
            });
            try {
                start.result().join();
            } catch (java.util.concurrent.CompletionException expected) {
                // counted before the future ends
            }
        }

        @Override
        public void close() {
            dashboard.stop();
            MetricsStores.unbind(rollups);
            DashboardAuthServices.shutdown();
            RulebookRuntime.clearForTest();
            ModRuntime.clear();
            resetCaches();
            pinHostDisk(false);
            dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector.setProbesForTest(null);
            removeInternetFake();
        }

        /**
         * R52 T6a: the two answers that need the internet (the update check and the Modrinth version list) are
         * recorded offline. The real {@code Outbound} door still runs, with its call switch, https and host checks;
         * only the HTTP client under it is replaced, so no packet leaves the test. The writers in
         * {@code ReleaseVersionChecker} and {@code ModMutateHttp} build every answer from the canned bodies.
         */
        private static void installInternetFake() {
            setField(dev.mcstatus.watchtower.core.net.Outbound.class,
                    dev.mcstatus.watchtower.core.net.Internet.outbound(), "client", new CannedInternet());
        }

        private static void removeInternetFake() {
            setField(dev.mcstatus.watchtower.core.net.Outbound.class,
                    dev.mcstatus.watchtower.core.net.Internet.outbound(), "client", null);
        }

        /**
         * The JVM-wide state a new server process starts with. The full suite leaves live host readings, a SQLite
         * probe result and live samples in singletons; without this the recorded shapes depend on test order.
         * Live collectors (host, thermal, CPU) are D3's live capture, not this fake server's.
         */
        private static void freshProcessState() {
            LiveHostSampler.resetAllReadingsForTest();
            LiveMetricsService live = LiveMetricsService.get();
            setField(LiveMetricsService.class, live, "metrics", new dev.mcstatus.watchtower.core.live.JsonMetricsStore());
            // The host readings live in LiveEnvironmentScans since R65 task 19; reach it through the service.
            Object scans = staticOwner(LiveMetricsService.class, live, "environment");
            setField(scans.getClass(), scans, "cachedHostEnvironment", null);
            setAtomic(scans.getClass(), scans, "cachedStorage", new JsonObject());
            setAtomic(scans.getClass(), scans, "cachedThermal", new JsonObject());
            setAtomic(scans.getClass(), scans, "cachedSystemBasics", new JsonObject());
            WatchtowerStorage.resetAvailabilityForTest();
            WatchtowerStorage.resetHealthForTest();
            assertTrue(WatchtowerStorage.engine() == null, "another test left the database open");
        }

        private static java.lang.reflect.Field field(Class<?> type, String name) {
            try {
                java.lang.reflect.Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException(type.getSimpleName() + "." + name + " is gone; update the recorder", e);
            }
        }

        private static Object staticOwner(Class<?> type, Object owner, String name) {
            try {
                return field(type, name).get(owner);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        private static Object staticField(Class<?> type, String name) {
            try {
                return field(type, name).get(null);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        private static void setField(Class<?> type, Object owner, String name, Object value) {
            try {
                field(type, name).set(owner, value);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        @SuppressWarnings("unchecked")
        private static void setAtomic(Class<?> type, Object owner, String name, Object value) {
            try {
                ((java.util.concurrent.atomic.AtomicReference<Object>) field(type, name).get(owner)).set(value);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * R59: the real first /api/players after boot has no window stats, because the scan starts on that call and
         * runs apart. Small and fresh hold every scan, so they record the absent case. Busy answers from a finished
         * scan, so it records the present case. The merge across samples then makes both fields optional, every run.
         */
        private static void installPlayerWindow(String sample) {
            // Busy: a finished scan with a peak time and two sessions, one closed and one open. Small: a finished
            // scan of an empty window, so peak_at and the session fields are optional. Fresh: no scan finished yet.
            boolean finished = !"fresh".equals(sample);
            boolean rich = "busy".equals(sample);
            com.google.gson.JsonObject stats = new com.google.gson.JsonObject();
            stats.addProperty("unique_players", rich ? 3 : 0);
            stats.addProperty("peak_concurrent", rich ? 2 : 0);
            stats.addProperty("player_hours", rich ? 5.5 : 0.0);
            com.google.gson.JsonArray sessions = new com.google.gson.JsonArray();
            if (rich) {
                stats.addProperty("peak_at", "2026-06-20T06:30:00+00:00");
                com.google.gson.JsonObject closed = new com.google.gson.JsonObject();
                closed.addProperty("player", "Alex");
                closed.addProperty("join", "2026-06-20T06:00:00+00:00");
                closed.addProperty("leave", "2026-06-20T06:45:00+00:00");
                closed.addProperty("minutes", 45.0);
                closed.addProperty("end_reason", "left");
                sessions.add(closed);
                com.google.gson.JsonObject open = new com.google.gson.JsonObject();
                open.addProperty("player", "Steve");
                open.addProperty("join", "2026-06-20T06:50:00+00:00");
                open.addProperty("minutes", 9.0);
                sessions.add(open);
            }
            stats.add("sessions", sessions);
            PlayerWindowService.installForTest(new PlayerWindowService(
                    s -> stats, java.time.Instant::now, finished ? Runnable::run : task -> { }));
        }

        /**
         * The player history: busy has Alex (two closed visits), Steve (an open one), Dave (turned away) and a roster
         * with two known players. Small and fresh have none, so the week answer shows the empty case too.
         */
        private static void installPlayerHistory(Path dir, boolean seeded) {
            Path state = WatchtowerPaths.statePath(dir);
            dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore store =
                    new dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore(state, 90, System::currentTimeMillis);
            if (seeded) {
                long now = java.time.Instant.now().getEpochSecond();
                store.record("Alex", now - 172_800, now - 169_200, "left");
                store.record("Alex", now - 86_400, now - 84_600, "timed_out");
                store.record("Steve", now - 1_200, null, null);
                store.record("Dave", now - 10_800, now - 10_800, "turned_away");
                com.google.gson.JsonObject roster = new com.google.gson.JsonObject();
                com.google.gson.JsonArray players = new com.google.gson.JsonArray();
                com.google.gson.JsonObject alex = new com.google.gson.JsonObject();
                alex.addProperty("name", "Alex");
                alex.addProperty("uuid", "6ba7b8109dad11d180b400c04fd430c8");
                alex.addProperty("online", false);
                alex.addProperty("playtime_hours", 12.5);
                players.add(alex);
                com.google.gson.JsonObject sam = new com.google.gson.JsonObject();
                sam.addProperty("name", "Sam");
                sam.addProperty("uuid", "550e8400e29b41d4a716446655440000");
                sam.addProperty("online", false);
                players.add(sam);
                roster.add("players", players);
                PlayerRosterService.get().publish(roster);
            }
            PlayerSessionService.get().installStoreForTest(state, store);
        }

        private static void resetCaches() {
            freshProcessState();
            PlayerRosterService.clearForTest(); // R49 T5: the kept roster is static; another test must not leak it here
            FactsCache.resetForTests();
            ActivityScanCache.resetForTests();
            BackupScanCache.resetForTests();
            ConfigHealthScanCache.resetForTests();
            CorruptJarScanCache.resetForTests();
            CrashScanCache.resetForTests();
            ForensicsIndexCache.resetForTests();
            ModsScanCache.resetForTests();
            ReportIndex.resetForTests();
            dev.mcstatus.watchtower.core.update.ReleaseVersionChecker.resetCacheForTests();
            UpdateCheckCache.resetForTests();
        }

        Answer get(String target) {
            StringBuilder headers = new StringBuilder();
            headers.append("GET ").append(target).append(" HTTP/1.1\r\n");
            headers.append("Host: 127.0.0.1\r\n");
            headers.append("Connection: close\r\n");
            headers.append("Cookie: ").append(SessionManager.COOKIE_NAME).append('=').append(cookie).append("\r\n");
            headers.append("\r\n");
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
                socket.setSoTimeout(60_000);
                OutputStream out = socket.getOutputStream();
                out.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
                out.flush();
                InputStream in = socket.getInputStream();
                ByteArrayOutputStream raw = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    raw.write(buf, 0, n);
                }
                return parse(raw.toByteArray());
            } catch (IOException | RuntimeException e) {
                return new Answer(-1, null, e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }

        private static Answer parse(byte[] bytes) {
            int split = -1;
            for (int i = 0; i + 3 < bytes.length; i++) {
                if (bytes[i] == '\r' && bytes[i + 1] == '\n' && bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                    split = i;
                    break;
                }
            }
            if (split < 0) {
                return new Answer(-1, null, "");
            }
            String head = new String(bytes, 0, split, StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\r\n");
            String[] parts = lines[0].split(" ");
            int status = parts.length < 2 ? -1 : Integer.parseInt(parts[1]);
            String type = null;
            boolean chunked = false;
            for (String line : lines) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (name.equals("content-type")) {
                    type = value;
                } else if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                }
            }
            byte[] body = java.util.Arrays.copyOfRange(bytes, split + 4, bytes.length);
            if (chunked) {
                body = unchunk(body);
            }
            return new Answer(status, type, new String(body, StandardCharsets.UTF_8));
        }

        private static byte[] unchunk(byte[] data) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int i = 0;
            while (i < data.length) {
                int lineEnd = i;
                while (lineEnd + 1 < data.length && !(data[lineEnd] == '\r' && data[lineEnd + 1] == '\n')) {
                    lineEnd++;
                }
                String sizeText = new String(data, i, lineEnd - i, StandardCharsets.US_ASCII).trim();
                int semi = sizeText.indexOf(';');
                int size = Integer.parseInt(semi < 0 ? sizeText : sizeText.substring(0, semi), 16);
                if (size == 0) {
                    break;
                }
                int start = lineEnd + 2;
                out.write(data, start, Math.min(size, data.length - start));
                i = start + size + 2;
            }
            return out.toByteArray();
        }
    }
}
