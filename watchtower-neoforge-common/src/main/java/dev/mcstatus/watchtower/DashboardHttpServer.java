package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.SingleFlight;
import dev.mcstatus.watchtower.http.ResponsePaths;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.RouteTable;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.AuthRoutes;
import dev.mcstatus.watchtower.http.routes.BackupSourceRoutes;
import dev.mcstatus.watchtower.http.routes.StaticRoutes;
import dev.mcstatus.watchtower.http.routes.OverviewRoutes;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.IssueRoutes;
import dev.mcstatus.watchtower.http.routes.FsRoutes;
import dev.mcstatus.watchtower.http.routes.LogsRoutes;
import dev.mcstatus.watchtower.http.routes.OnboardingRoutes;
import dev.mcstatus.watchtower.http.routes.IncidentRoutes;
import dev.mcstatus.watchtower.http.routes.WeeklyDigestRoutes;
import dev.mcstatus.watchtower.http.routes.DataSourcesRoutes;
import dev.mcstatus.watchtower.http.routes.UpdateCheckRoutes;
import dev.mcstatus.watchtower.http.routes.SoftHangRoutes;
import dev.mcstatus.watchtower.http.routes.HealthRoutes;
import dev.mcstatus.watchtower.http.routes.ModRoutes;
import dev.mcstatus.watchtower.http.routes.BackupRoutes;
import dev.mcstatus.watchtower.http.routes.ReportRoutes;
import dev.mcstatus.watchtower.http.routes.SparkRoutes;
import dev.mcstatus.watchtower.http.routes.ServerFactsRoutes;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rules.CrashRuleModels;
import dev.mcstatus.watchtower.core.analyze.CrashFingerprintGrouper;
import dev.mcstatus.watchtower.core.analyze.ConfigLaunchAdvisor;
import dev.mcstatus.watchtower.core.analyze.WorldRiskAnalyzer;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.ModConfigService;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.DetectorCheckCatalog;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.fs.BrowseRoots;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.report.SupportSources;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Stream;

/**
 * Embedded dashboard HTTP server (JDK HttpServer).
 */
public final class DashboardHttpServer {
    private static final Gson GSON = new GsonBuilder().create();
    private static final int FORENSICS_FIND_RATE_LIMIT = 10;
    private static final long FORENSICS_FIND_WINDOW_MS = 60_000L;
    private HttpServer server;
    private java.util.concurrent.ThreadPoolExecutor httpPool;
    /** Built once at bind from the interface names and {@code DASHBOARD_ALLOWED_HOSTS}; every route uses it. */
    private volatile HostAllowFilter hostAllow;
    private volatile ServerContext serverContext;
    /** IP to request timestamps in the last minute for find-class/package rate limit. */
    private final ConcurrentHashMap<String, List<Long>> forensicsFindRate = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<HttpServer, DashboardHttpServer> DASHBOARDS = new ConcurrentHashMap<>();
    /** Parsed Spark profiles, invalidated by normalized path + mtime + size. */
    private final ConcurrentHashMap<String, CachedSparkProfile> sparkProfileCache = new ConcurrentHashMap<>();

    private record CachedSparkProfile(String key, Object book, JsonObject profile, JsonObject fullCallTree) {
    }

    /**
     * The rulebook the running server reads now, or null before startup installs one. A swap makes a new
     * immutable book, so the same object means the same version and digest; the cache compares by identity.
     */
    private static Object liveBook() {
        return RulebookRuntime.isInstalled() ? RulebookRuntime.service().current() : null;
    }

    public void clearSparkProfileCache() {
        sparkProfileCache.clear();
    }

    public JsonObject cachedSparkProfile(String relativePath, String key) {
        CachedSparkProfile cached = sparkProfileCache.get(relativePath);
        if (cached != null && cached.key().equals(key) && cached.book() == liveBook()) {
            return cached.profile();
        }
        return null;
    }

    public JsonObject cachedSparkFullTree(String sourcePath) {
        CachedSparkProfile cached = sourcePath != null ? sparkProfileCache.get(sourcePath) : null;
        return cached == null || cached.book() != liveBook() ? null : cached.fullCallTree();
    }

    public void rememberSparkProfile(String relativePath, String key, JsonObject profile, JsonObject fullCallTree) {
        if (sparkProfileCache.size() >= 12) {
            sparkProfileCache.clear();
        }
        sparkProfileCache.put(relativePath, new CachedSparkProfile(key, liveBook(), profile, fullCallTree));
    }

    static HostAllowFilter buildHostAllow(String bindHost, ServerContext mcServer) {
        Set<String> names = HostAllowFilter.defaults(bindHost);
        try {
            // Read once, when the dashboard binds. A later edit to the list needs a restart.
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(mcServer.serverDirectory()).currentFresh();
            for (String item : conf.list(ConfKeys.DASHBOARD_ALLOWED_HOSTS)) {
                names.addAll(HostAllowFilter.fromConf(item));
            }
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("Dashboard host check: could not read {} from watchtower.conf; using the default names.",
                    HostAllowFilter.CONF_KEY);
        }
        return new HostAllowFilter(names);
    }

    /** Test hook: binds the server context without opening the dashboard port. */
    void bindServerContextForTest(ServerContext context) {
        this.serverContext = context;
    }

    /** The port the running server bound, or -1 when it is not running. */
    int boundPort() {
        HttpServer running = server;
        return running == null ? -1 : running.getAddress().getPort();
    }

    static List<Route> dashboardRoutes(Deps deps) {
        List<Route> routes = new ArrayList<>();
        routes.addAll(StaticRoutes.routes(deps));
        routes.addAll(AuthRoutes.routes(deps));
        routes.addAll(SettingsRoutes.routes(deps));
        routes.addAll(ServerFactsRoutes.routes(deps));
        routes.addAll(OverviewRoutes.routes(deps));
        routes.addAll(CrashRoutes.routes(deps));
        routes.addAll(IssueRoutes.routes(deps));
        routes.addAll(ModRoutes.routes(deps));
        routes.addAll(BackupRoutes.routes(deps));
        routes.addAll(BackupSourceRoutes.routes(deps));
        routes.addAll(ReportRoutes.routes(deps));
        routes.addAll(SparkRoutes.routes(deps));
        routes.addAll(StorageRoutes.routes(deps));
        routes.addAll(RulebookRoutes.routes(deps));
        routes.addAll(RulesRoutes.routes(deps));
        routes.addAll(FsRoutes.routes(deps));
        routes.addAll(LogsRoutes.routes(deps));
        routes.addAll(OnboardingRoutes.routes(deps));
        routes.addAll(IncidentRoutes.routes(deps));
        routes.addAll(WeeklyDigestRoutes.routes(deps));
        routes.addAll(DataSourcesRoutes.routes(deps));
        routes.addAll(UpdateCheckRoutes.routes(deps));
        routes.addAll(dev.mcstatus.watchtower.http.routes.OutboundRoutes.routes(deps));
        routes.addAll(SoftHangRoutes.routes(deps));
        routes.addAll(HealthRoutes.routes(deps));
        return List.copyOf(routes);
    }

    public void start(ServerContext mcServer) {
        if (!ModRuntime.config().dashboardEnabled()) {
            return;
        }
        start(mcServer, ModRuntime.config().dashboardBindHost(), ModRuntime.config().dashboardPort());
    }

    /**
     * Bind on {@code host} and {@code port}. Port 0 lets the OS pick a port.
     * {@link #start(ServerContext)} passes the config host and port.
     */
    /** Test hook: runs after the port is bound and before the server starts. */
    static volatile Runnable beforeStartForTests;

    void start(ServerContext mcServer, String host, int port) {
        // Not stop(): a scan or mutate begun at boot before the dashboard keeps its lock (R49 D12).
        stopServer();
        overviewMetaCache.reopen();
        this.serverContext = mcServer;
        this.browseRoots = null;
        this.browseRoots = takeBrowseRootsAtBoot(mcServer);
        // The pool first: if Jobs refuses it, no port is bound. Any failure undoes what was made, so neither a
        // bound-but-unstarted server nor a throw into server start is left (R49 D9 M6).
        java.util.concurrent.ThreadPoolExecutor pool = null;
        HttpServer created = null;
        try {
            Jobs jobs = WatchtowerRuntimeState.jobsOf(ModRuntime.state());
            pool = jobs.poolExecutor(HTTP_POOL, BoundedHttpPool.create(
                    jobs.poolThreadFactory(HTTP_POOL), jobs.poolThreadFactory(HTTP_POOL + "-busy")));
            created = HttpServer.create(new InetSocketAddress(host, port), 0);
            server = created;
            DASHBOARDS.put(created, this);
            hostAllow = buildHostAllow(host, mcServer);
            Deps deps = new Deps(hostAllow.allowed(), () -> serverContext,
                    overviewMetaCache::invalidate, DashboardAudit::record,
                    overviewMetaCache::get);
            new RouteTable(dashboardRoutes(deps)).bind(created, deps);
            httpPool = pool;
            created.setExecutor(pool);
            Runnable beforeStart = beforeStartForTests;
            if (beforeStart != null) {
                beforeStart.run();
            }
            created.start();
            ModRuntime.logger().info("Watchtower dashboard: http://{}:{}", host, port);
        } catch (IOException | RuntimeException e) {
            ModRuntime.logger().error("Failed to start dashboard HTTP server", e);
            if (created != null) {
                DASHBOARDS.remove(created);
                letGo(created);
            }
            server = null;
            if (pool != null) {
                pool.shutdownNow();
            }
            httpPool = null;
        }
    }

    /**
     * Stops a server that may be bound but never started. Its port is only let go once its dispatcher has run,
     * so an unstarted server is started and stopped at once. A failure here never skips the rest of the undo.
     */
    private static void letGo(HttpServer created) {
        try {
            try {
                created.start();
            } catch (IllegalStateException alreadyStarted) {
                // started before the failure: stop is enough
            }
            created.stop(0);
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("Dashboard HTTP server could not be stopped after a failed start", e);
        }
    }

    public void stop() {
        stopServer();
        WatchtowerRuntimeState state = ModRuntime.state();
        if (state != null) {
            state.releaseRunningLocksOnStop();
        }
    }

    private void stopServer() {
        overviewMetaCache.close();
        if (server != null) {
            HttpServer stopping = server;
            server.stop(0);
            DASHBOARDS.remove(stopping);
            server = null;
        }
        if (httpPool != null) {
            httpPool.shutdownNow();
            httpPool = null;
        }
        clearSparkProfileCache();
        serverContext = null;
    }

    JsonObject buildSettingsJson() throws IOException {
        return buildSettingsJson(serverContext);
    }

    public static JsonObject buildSettingsJson(ServerContext serverContext) throws IOException {
        return SettingsRoutes.buildSettingsJson(serverContext);
    }

    private final OverviewMetaCache overviewMetaCache = new OverviewMetaCache(
            () -> OverviewRoutes.buildOverviewMeta(this.serverContext),
            System::nanoTime,
            DashboardHttpServer::refreshOverviewMeta,
            5_000_000_000L,
            60_000_000_000L,
            e -> ModRuntime.logger().warn("Overview meta build failed; the page keeps its last answer until a build works: {}", e.toString()));

    /** The HTTP pool's job name; its threads are {@code watchtower-http} and {@code watchtower-http-busy}. */
    static final String HTTP_POOL = "http";
    /** The Overview meta background refresh (D11): a server single-flight job, stopped with the server's jobs. */
    static final String OVERVIEW_META_JOB = "overview-meta";

    /**
     * Runs one Overview meta refresh as the {@link #OVERVIEW_META_JOB} job. Throws when Jobs refuses it (stopped,
     * or a refresh still running), so the cache answers "not refreshing" and keeps its answer.
     */
    static void refreshOverviewMeta(Runnable refresh) {
        SingleFlight<Void> flight = WatchtowerRuntimeState.jobsOf(ModRuntime.state())
                .singleFlight(OVERVIEW_META_JOB, Owner.SERVER);
        if (!(flight.start(() -> {
            refresh.run();
            return null;
        }) instanceof SingleFlight.Started<Void>)) {
            throw new RejectedExecutionException("overview meta refresh still running");
        }
    }

    /** Null when the report has no brief: the SQLite and in-memory stores give a null brief name then. */
    public static Path briefFile(Path reportDir, ReportRef ref) {
        return ref.briefName() == null ? null : reportDir.resolve(ref.briefName());
    }

    private String resolveHostname() {
        return resolveHostname(serverContext);
    }

    public static String resolveHostname(ServerContext serverContext) {
        if (serverContext == null) {
            return "server";
        }
        try {
            Path reportDir = WatchtowerPaths.reportDir(serverContext);
            Optional<JsonObject> facts = FactsCache.latest(reportDir);
            if (facts.isPresent()) {
                JsonObject meta = facts.get().getAsJsonObject("meta");
                if (meta != null && meta.has("hostname") && !meta.get("hostname").isJsonNull()) {
                    return meta.get("hostname").getAsString();
                }
            }
        } catch (IOException ignored) {
        }
        return serverContext.serverDirectory().getFileName().toString();
    }

public static DashboardHttpServer hosting(HttpExchange ex) {
        HttpServer http = ex.getHttpContext() == null ? null : ex.getHttpContext().getServer();
        return http == null ? null : DASHBOARDS.get(http);
    }

    public boolean allowForensicsFind(HttpExchange ex) {
        String ip = "unknown";
        try {
            if (ex.getRemoteAddress() != null && ex.getRemoteAddress().getAddress() != null) {
                ip = ex.getRemoteAddress().getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
            // keep unknown
        }
        long now = System.currentTimeMillis();
        List<Long> times = forensicsFindRate.computeIfAbsent(ip, k -> new ArrayList<>());
        synchronized (times) {
            times.removeIf(t -> now - t > FORENSICS_FIND_WINDOW_MS);
            if (times.size() >= FORENSICS_FIND_RATE_LIMIT) {
                return false;
            }
            times.add(now);
            return true;
        }
    }

/** Same rule as Support compose: an ops document with content, or any rollup row. Both engines. */
    public static boolean reportsRunHasData(OpsStore ops, RollupSource rollups) throws IOException {
        return SupportSources.hasData(ops, rollups);
    }

public static JsonObject buildGroupedCrashesResponse(ServerContext serverContext) throws IOException {
        Path statePath = WatchtowerPaths.statePath(serverContext);
        JsonObject acks = StateManager.getAcknowledgedCrashes(statePath);

        String scannedAt = null;
        JsonArray entries = new JsonArray();
        JsonObject opsCache = null;
        try {
            opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            if (opsCache.has(OpsCacheSchema.CRASHES)) {
                JsonObject crashes = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
                for (String key : new String[] {OpsCacheSchema.CRASHES_SCANNED_AT, OpsCacheSchema.CRASHES_UPDATED_AT}) {
                    if (scannedAt == null && crashes.has(key) && !crashes.get(key).isJsonNull()) {
                        scannedAt = crashes.get(key).getAsString();
                    }
                }
                if (crashes.has(OpsCacheSchema.CRASHES_ENTRIES)
                        && crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                    entries = crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES);
                }
            }
            CrashRoutes.appendExternalKillRows(opsCache, entries);
        } catch (IOException ignored) {
        }

        JsonArray mods = liveModsFromOps(opsCache);
        JsonObject out = assembleGroupedCrashes(new JsonArray(), entries, scannedAt, acks, mods, crashFamilies(),
                dev.mcstatus.watchtower.HostSetup.hostMemorySteps(serverContext));
        addPageFiles(out, serverContext.serverDirectory().resolve("crash-reports"));
        addRuntimeFacts(out, WatchtowerPaths.statePath(serverContext));
        return out;
    }

    /**
     * Live mod list for {@code CrashFixPlan}: starts from {@code ops.running_mods.mods} and overlays
     * {@code modrinth_*} (and missing {@code dependencies}) from {@code ops.modrinth_scan.mods} by mod id.
     */
    static JsonArray liveModsFromOps(JsonObject opsCache) {
        if (opsCache == null) {
            return null;
        }
        Map<String, JsonObject> modrinthById = new HashMap<>();
        if (opsCache.has(OpsCacheSchema.MODRINTH_SCAN) && opsCache.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            JsonObject scan = opsCache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
            if (scan.has("mods") && scan.get("mods").isJsonArray()) {
                for (JsonElement el : scan.getAsJsonArray("mods")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject m = el.getAsJsonObject();
                    String id = modRowId(m);
                    if (id != null) {
                        modrinthById.put(id, m);
                    }
                }
            }
        }
        JsonArray running = null;
        if (opsCache.has(OpsCacheSchema.RUNNING_MODS) && opsCache.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            JsonObject rm = opsCache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_MODS) && rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()) {
                running = rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS);
            }
        }
        if (running == null || running.isEmpty()) {
            if (modrinthById.isEmpty()) {
                return null;
            }
            JsonArray out = new JsonArray();
            for (JsonObject m : modrinthById.values()) {
                out.add(m.deepCopy());
            }
            return out;
        }
        JsonArray merged = new JsonArray();
        for (JsonElement el : running) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject().deepCopy();
            String id = modRowId(row);
            JsonObject mr = id != null ? modrinthById.get(id) : null;
            if (mr != null) {
                for (String key : mr.keySet()) {
                    if (key.startsWith("modrinth_") || ("dependencies".equals(key) && !row.has("dependencies"))) {
                        row.add(key, mr.get(key).deepCopy());
                    }
                }
            }
            merged.add(row);
        }
        return merged;
    }

    private static String modRowId(JsonObject row) {
        for (String key : new String[] {"id", "mod_id"}) {
            if (row.has(key) && row.get(key).isJsonPrimitive()) {
                String v = row.get(key).getAsString().trim();
                if (!v.isEmpty()) {
                    return v.toLowerCase(Locale.ROOT);
                }
            }
        }
        return null;
    }

    /** B16 and B18: the heap-raised marker and the boot stage, from the state file. Never throws. */
    static void addRuntimeFacts(JsonObject grouped, Path statePath) {
        try {
            JsonObject doc = dev.mcstatus.watchtower.core.report.state.StateManager.loadStateObject(statePath);
            if (doc == null) {
                return;
            }
            if (doc.has(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION)
                    && doc.get(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION).isJsonObject()) {
                dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.applyHeapRaised(grouped,
                        doc.getAsJsonObject(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION));
            }
            if (doc.has(dev.mcstatus.watchtower.core.collect.BootStage.SECTION)
                    && doc.get(dev.mcstatus.watchtower.core.collect.BootStage.SECTION).isJsonObject()) {
                dev.mcstatus.watchtower.core.collect.BootStage.applyToGroups(grouped,
                        doc.getAsJsonObject(dev.mcstatus.watchtower.core.collect.BootStage.SECTION));
            }
        } catch (IOException | RuntimeException e) {
            // A group without these two facts is still a complete group.
        }
    }

    /** Adds page_file to each member whose HTML page sits beside its crash text. */
    static void addPageFiles(JsonObject grouped, Path crashDir) {
        if (!grouped.has("groups") || !grouped.get("groups").isJsonArray()) {
            return;
        }
        for (JsonElement g : grouped.getAsJsonArray("groups")) {
            if (!g.isJsonObject() || !g.getAsJsonObject().has("members")
                    || !g.getAsJsonObject().get("members").isJsonArray()) {
                continue;
            }
            for (JsonElement m : g.getAsJsonObject().getAsJsonArray("members")) {
                if (!m.isJsonObject() || !m.getAsJsonObject().has("file")
                        || !m.getAsJsonObject().get("file").isJsonPrimitive()) {
                    continue;
                }
                String file = m.getAsJsonObject().get("file").getAsString();
                String bare = file.startsWith("crash-reports/") ? file.substring("crash-reports/".length()) : file;
                if (!bare.endsWith(".txt")) {
                    continue;
                }
                Path txt = dev.mcstatus.watchtower.core.report.SupportSafePaths.resolveBasename(crashDir, bare);
                if (txt != null && dev.mcstatus.watchtower.core.report.crashpage.CrashPageWriter.hasPage(txt)) {
                    m.getAsJsonObject().addProperty("page_file", dev.mcstatus.watchtower.core.report.crashpage.CrashPageFiles.pagePathFor(txt).getFileName().toString());
                }
            }
        }
    }

    /** Crash kind to family from the live rulebook, rebuilt only when a swap puts a new book in the service. */
    private record FamilyCache(Object book, java.util.Map<String, String> families) {
    }

    private static volatile FamilyCache familyCache = new FamilyCache(null, java.util.Map.of());

    public static java.util.Map<String, String> crashFamilies() {
        dev.mcstatus.watchtower.core.rulebook.Rulebook live = RulebookRuntime.isInstalled()
                ? RulebookRuntime.service().current() : null;
        FamilyCache c = familyCache;
        if (c.book() != live) {
            c = new FamilyCache(live, dev.mcstatus.watchtower.core.analyze.CrashFixPlan.familyByKind(live));
            familyCache = c;
        }
        return c.families();
    }

    /** Merge, word-fill and group crash rows exactly as GET /api/crashes returns them. */
    static JsonObject assembleGroupedCrashes(JsonArray summaries, JsonArray entries, String scannedAt,
                                             JsonObject acks) {
        return assembleGroupedCrashes(summaries, entries, scannedAt, acks, null, crashFamilies());
    }

    static JsonObject assembleGroupedCrashes(JsonArray summaries, JsonArray entries, String scannedAt,
                                             JsonObject acks, JsonArray mods,
                                             java.util.Map<String, String> familyByKind) {
        return assembleGroupedCrashes(summaries, entries, scannedAt, acks, mods, familyByKind, null);
    }

    static JsonObject assembleGroupedCrashes(JsonArray summaries, JsonArray entries, String scannedAt,
                                             JsonObject acks, JsonArray mods,
                                             java.util.Map<String, String> familyByKind,
                                             java.util.List<String> hostMemorySteps) {
        JsonArray merged = CrashRoutes.mergeCrashRows(summaries, entries);
        CrashRoutes.fillMissingCrashWords(merged, mods, familyByKind, hostMemorySteps);
        JsonObject grouped = CrashFingerprintGrouper.group(merged, acks);
        JsonObject out = grouped != null ? grouped.deepCopy() : new JsonObject();
        attachMemberLiveExtras(out, merged);
        addGroupCopyCommands(out);
        if (scannedAt != null) {
            out.addProperty("scanned_at", scannedAt);
        }
        if (!out.has("count") && out.has("groups") && out.get("groups").isJsonArray()) {
            int count = 0;
            int unreviewed = 0;
            for (JsonElement gel : out.getAsJsonArray("groups")) {
                JsonObject g = gel.getAsJsonObject();
                count += g.has("count") ? g.get("count").getAsInt() : 0;
                unreviewed += g.has("unreviewed") ? g.get("unreviewed").getAsInt() : 0;
            }
            out.addProperty("count", count);
            if (!out.has("unreviewed")) {
                out.addProperty("unreviewed", unreviewed);
            }
        }
        return out;
    }

    /** Carries live stack_frames and mod_file onto grouped crash members without touching CrashFingerprintGrouper. */
    private static void attachMemberLiveExtras(JsonObject grouped, JsonArray merged) {
        if (grouped == null || !grouped.has("groups") || !grouped.get("groups").isJsonArray() || merged == null) {
            return;
        }
        Map<String, JsonObject> byFile = new HashMap<>();
        for (JsonElement el : merged) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String file = Json.str(row, "file", null);
            if (file != null && !file.isBlank()) {
                byFile.put(file, row);
            }
        }
        for (JsonElement g : grouped.getAsJsonArray("groups")) {
            if (!g.isJsonObject() || !g.getAsJsonObject().has("members")
                    || !g.getAsJsonObject().get("members").isJsonArray()) {
                continue;
            }
            for (JsonElement m : g.getAsJsonObject().getAsJsonArray("members")) {
                if (!m.isJsonObject()) {
                    continue;
                }
                JsonObject member = m.getAsJsonObject();
                String file = Json.str(member, "file", null);
                JsonObject src = file != null ? byFile.get(file) : null;
                if (src == null) {
                    continue;
                }
                if (!member.has("mod_file") && src.has("mod_file") && !src.get("mod_file").isJsonNull()) {
                    member.add("mod_file", src.get("mod_file"));
                }
                if (!member.has("stack_frames") && src.has("stack_frames") && src.get("stack_frames").isJsonArray()) {
                    member.add("stack_frames", src.get("stack_frames").deepCopy());
                }
            }
        }
    }

    /** Adds copy_commands to each group: a /tp to the newest member that names a ticking spot. */
    private static void addGroupCopyCommands(JsonObject grouped) {
        if (!grouped.has("groups") || !grouped.get("groups").isJsonArray()) {
            return;
        }
        for (JsonElement g : grouped.getAsJsonArray("groups")) {
            if (!g.isJsonObject() || !g.getAsJsonObject().has("members")
                    || !g.getAsJsonObject().get("members").isJsonArray()) {
                continue;
            }
            for (JsonElement m : g.getAsJsonObject().getAsJsonArray("members")) {
                if (!m.isJsonObject() || !m.getAsJsonObject().has("ticking")
                        || !m.getAsJsonObject().get("ticking").isJsonObject()) {
                    continue;
                }
                JsonArray cmds = dev.mcstatus.watchtower.core.ops.IssueCopyCommands.fromTicking(
                        m.getAsJsonObject().getAsJsonObject("ticking"));
                if (!cmds.isEmpty()) {
                    g.getAsJsonObject().add("copy_commands", cmds);
                    break;
                }
            }
        }
    }

    /** Folders the file browser may open: the server folder and the backup folders as they stood at boot. */
    private volatile BrowseRoots browseRoots;

    public BrowseRoots browseRootsFor(ServerContext mcServer) {
        BrowseRoots roots = browseRoots;
        if (roots == null) {
            // start() always sets the roots; a request before that gets the server folder only, never a lazy conf read.
            roots = BrowseRoots.serverFolderOnly(mcServer.serverDirectory().toAbsolutePath().toString());
            browseRoots = roots;
        }
        return roots;
    }

    /**
     * Reads the file-browser roots once, at boot. If that fails, the roots are the server folder alone until the
     * next restart, so a later BACKUP_DIRS edit can never widen what the browser may open.
     */
    static BrowseRoots takeBrowseRootsAtBoot(ServerContext mcServer) {
        try {
            ReportConfig config = ModReportConfig.forServer(mcServer);
            return BrowseRoots.atBoot(config.serverDir(), config);
        } catch (IOException | RuntimeException e) {
            ModRuntime.logger().warn("Dashboard file browser: could not read the backup folders at boot; "
                    + "it will open the server folder only until the next restart.");
            return BrowseRoots.serverFolderOnly(mcServer.serverDirectory().toAbsolutePath().toString());
        }
    }

public static ReportRef latestReportRef(Path reportDir) throws IOException {
        List<ReportRef> refs = StorageHandles.reportStore(reportDir).listReports();
        return refs.isEmpty() ? null : refs.get(0);
    }

    public static JsonObject latestFactsObject(Path reportDir) throws IOException {
        return FactsCache.deepCopy(reportDir);
    }

    public static void sendJson(HttpExchange ex, int code, JsonObject json) throws IOException {
        byte[] bytes = GSON.toJson(ResponsePaths.forResponse(json)).getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    public static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", type);
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
