package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.util.Json;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opt-in Modrinth Layer-2 lookup by jar SHA-512. Resolves project identity, installed version,
 * and optional loader/MC-compatible update links. Zero network when disabled or in DR mode.
 * Never downloads jars.
 */
public final class ModrinthLookupService {

    private static final String VERSION_FILES_URL = "https://api.modrinth.com/v2/version_files";
    private static final String PROJECTS_URL = "https://api.modrinth.com/v2/projects?ids=";
    private static final String PROJECT_VERSIONS_URL = "https://api.modrinth.com/v2/project/";
    private static final String VERSION_URL = "https://api.modrinth.com/v2/version/";
    private static final String VERSIONS_URL = "https://api.modrinth.com/v2/versions?ids=";
    private static final String USER_AGENT = "djinnbanter/WatchTower (mod side lookup)";
    private static final int SCHEMA = 3;
    private static final int MAX_CACHE_ENTRIES = 5000;
    private static final int MAX_JARS_PER_REPORT = 512;
    private static final int MAX_COMPAT_FETCHES = 256;
    private static final int HASH_CHUNK_SIZE = 128;
    private static final int PROJECT_ID_CHUNK_SIZE = 100;
    private static final int DESCRIPTION_MAX_CHARS = 800;
    /**
     * The longest project text kept per mod (the long "About" text of the Modrinth page). It rides in the ops cache and
     * the facts on every poll, so it stays capped: 20,000 characters holds most mod pages whole (beta.6). A longer
     * page is cut at a line end with no marker; the Desk links the full page on Modrinth under the text.
     */
    public static final int BODY_MAX_CHARS = 20_000;
    /** Cap Modrinth version changelogs stored on mods / update rows. */
    private static final int CHANGELOG_MAX_CHARS = 4000;
    private static final long HIT_TTL_SECONDS = 30L * 24 * 3600;
    private static final long MISS_RETRY_SECONDS = 7L * 24 * 3600;

    /** Dependency declared on a Modrinth version (candidate update). */
    public record VersionDependency(
            String projectId,
            String versionId,
            String dependencyType,
            String title,
            String slug,
            String versionNumber) {

        public VersionDependency(String projectId, String versionId, String dependencyType) {
            this(projectId, versionId, dependencyType, null, null, null);
        }

        public VersionDependency(
                String projectId,
                String versionId,
                String dependencyType,
                String title,
                String slug) {
            this(projectId, versionId, dependencyType, title, slug, null);
        }

        public VersionDependency withIdentity(String title, String slug) {
            return new VersionDependency(projectId, versionId, dependencyType, title, slug, versionNumber);
        }

        public VersionDependency withResolvedVersion(String projectId, String versionNumber) {
            String nextProject = (this.projectId == null || this.projectId.isBlank()) ? projectId : this.projectId;
            String nextVersion = (this.versionNumber == null || this.versionNumber.isBlank())
                    ? versionNumber
                    : this.versionNumber;
            return new VersionDependency(nextProject, versionId, dependencyType, title, slug, nextVersion);
        }

        /** Prefer Modrinth title, then slug, then project id. */
        public String displayName() {
            if (title != null && !title.isBlank()) {
                return title;
            }
            if (slug != null && !slug.isBlank()) {
                return slug;
            }
            return projectId;
        }
    }

    /** Test seam — when non-null, used instead of live HTTP. */
    static volatile HttpTransport transportForTests;
    static final AtomicInteger httpClientCreationsForTests = new AtomicInteger();

    public record Candidate(String modId, Path jarPath) {
    }

    /**
     * What the second try by mod id needs: the server's loader and Minecraft version, and each mod's display name
     * by mod id (may be empty). Null context: no second try.
     */
    public record MatchContext(String loader, String minecraftVersion, Map<String, String> displayNameByModId) {
        public MatchContext {
            displayNameByModId = displayNameByModId == null ? Map.of() : Map.copyOf(displayNameByModId);
        }
    }

    /**
     * Project side metadata plus optional installed-version, links, and compatible-update fields.
     * Compact constructors preserved for existing callers/tests.
     * {@code fetchedAt} lives on the record so compat enrichment preserves TTL across persist/reload.
     */
    public record SideInfo(
            String projectId,
            String slug,
            String clientSide,
            String serverSide,
            String title,
            boolean miss,
            String versionId,
            String versionNumber,
            boolean outdated,
            String compatibleVersionId,
            String compatibleVersionNumber,
            String compatibleUrl,
            String wikiUrl,
            String sourceUrl,
            String issuesUrl,
            String discordUrl,
            String iconUrl,
            String description,
            List<String> categories,
            List<VersionDependency> compatibleDependencies,
            String compatibleChangelog,
            Instant fetchedAt,
            String dependencyState,
            String body,
            String match) {

        /** How Modrinth knows this jar: by its file hash. */
        public static final String MATCH_FILE = "file";
        /** Modrinth knows the project (found by mod id or name) but not this exact jar. */
        public static final String MATCH_ID = "id";
        /** Found by a name search and confirmed by the exact jar file name. */
        public static final String MATCH_NAME = "name";

        public SideInfo {
            categories = categories == null ? List.of() : List.copyOf(categories);
            compatibleDependencies = compatibleDependencies == null
                    ? List.of()
                    : List.copyOf(compatibleDependencies);
        }

        /** 24-arg form: matched by file hash (every entry before beta.6). */
        public SideInfo(
                String projectId, String slug, String clientSide, String serverSide, String title, boolean miss,
                String versionId, String versionNumber, boolean outdated,
                String compatibleVersionId, String compatibleVersionNumber, String compatibleUrl,
                String wikiUrl, String sourceUrl, String issuesUrl, String discordUrl, String iconUrl,
                String description, List<String> categories, List<VersionDependency> compatibleDependencies,
                String compatibleChangelog, Instant fetchedAt, String dependencyState, String body) {
            this(projectId, slug, clientSide, serverSide, title, miss, versionId, versionNumber, outdated,
                    compatibleVersionId, compatibleVersionNumber, compatibleUrl, wikiUrl, sourceUrl, issuesUrl,
                    discordUrl, iconUrl, description, categories, compatibleDependencies, compatibleChangelog,
                    fetchedAt, dependencyState, body, null);
        }

        /** 23-arg form: no long project text (cache written before beta.4). */
        public SideInfo(
                String projectId, String slug, String clientSide, String serverSide, String title, boolean miss,
                String versionId, String versionNumber, boolean outdated,
                String compatibleVersionId, String compatibleVersionNumber, String compatibleUrl,
                String wikiUrl, String sourceUrl, String issuesUrl, String discordUrl, String iconUrl,
                String description, List<String> categories, List<VersionDependency> compatibleDependencies,
                String compatibleChangelog, Instant fetchedAt, String dependencyState) {
            this(projectId, slug, clientSide, serverSide, title, miss, versionId, versionNumber, outdated,
                    compatibleVersionId, compatibleVersionNumber, compatibleUrl, wikiUrl, sourceUrl, issuesUrl,
                    discordUrl, iconUrl, description, categories, compatibleDependencies, compatibleChangelog,
                    fetchedAt, dependencyState, null);
        }

        /** 22-arg form: no dependency state recorded (cache written before beta.3). */
        public SideInfo(
                String projectId, String slug, String clientSide, String serverSide, String title, boolean miss,
                String versionId, String versionNumber, boolean outdated,
                String compatibleVersionId, String compatibleVersionNumber, String compatibleUrl,
                String wikiUrl, String sourceUrl, String issuesUrl, String discordUrl, String iconUrl,
                String description, List<String> categories, List<VersionDependency> compatibleDependencies,
                String compatibleChangelog, Instant fetchedAt) {
            this(projectId, slug, clientSide, serverSide, title, miss, versionId, versionNumber, outdated,
                    compatibleVersionId, compatibleVersionNumber, compatibleUrl, wikiUrl, sourceUrl, issuesUrl,
                    discordUrl, iconUrl, description, categories, compatibleDependencies, compatibleChangelog,
                    fetchedAt, null);
        }

        public SideInfo(
                String projectId,
                String slug,
                String clientSide,
                String serverSide,
                String title,
                boolean miss) {
            this(projectId, slug, clientSide, serverSide, title, miss,
                    null, null, false, null, null, null,
                    null, null, null, null, null, null, List.of(), List.of(), null, null);
        }

        /** 12-arg form used by tests and crash-suspect rebuild. */
        public SideInfo(
                String projectId,
                String slug,
                String clientSide,
                String serverSide,
                String title,
                boolean miss,
                String versionId,
                String versionNumber,
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl) {
            this(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    null, null, null, null, null, null, List.of(), List.of(), null, null);
        }

        /** 18-arg form without deps (cache load / project fetch). */
        public SideInfo(
                String projectId,
                String slug,
                String clientSide,
                String serverSide,
                String title,
                boolean miss,
                String versionId,
                String versionNumber,
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl,
                String wikiUrl,
                String sourceUrl,
                String issuesUrl,
                String discordUrl,
                String iconUrl,
                String description) {
            this(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, List.of(), List.of(), null, null);
        }

        /** 19-arg form with deps but no fetchedAt (categories empty). */
        public SideInfo(
                String projectId,
                String slug,
                String clientSide,
                String serverSide,
                String title,
                boolean miss,
                String versionId,
                String versionNumber,
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl,
                String wikiUrl,
                String sourceUrl,
                String issuesUrl,
                String discordUrl,
                String iconUrl,
                String description,
                List<VersionDependency> compatibleDependencies) {
            this(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, List.of(), compatibleDependencies,
                    null, null);
        }

        public static SideInfo missInfo() {
            return new SideInfo(null, null, "unknown", "unknown", null, true);
        }

        public SideInfo withFetchedAt(Instant at) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, at, dependencyState, body, match);
        }

        /** How the candidate's dependency list was got: listed, none_listed, fetch_failed, unreadable. Null: not recorded. */
        public SideInfo withDependencyState(String state) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, state, body, match);
        }

        /** The long project text, already cut to {@link #BODY_MAX_CHARS}. */
        public SideInfo withBody(String text) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, dependencyState, text, match);
        }

        /** {@link #MATCH_ID} when found by mod id or name; anything else counts as a file-hash match. */
        public SideInfo withMatch(String how) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, dependencyState, body, MATCH_ID.equals(how) ? MATCH_ID : MATCH_NAME.equals(how) ? MATCH_NAME : null);
        }

        /** True when Modrinth knows the project but not this exact jar. */
        public boolean matchedById() {
            return MATCH_ID.equals(match);
        }

        /** {@code "file"} or {@code "id"}; null for a miss. */
        public String matchKind() {
            return miss ? null : matchedById() ? MATCH_ID : MATCH_NAME.equals(match) ? MATCH_NAME : MATCH_FILE;
        }

        public Instant fetchedAtOrEpoch() {
            return fetchedAt != null ? fetchedAt : Instant.EPOCH;
        }

        public SideInfo withVersion(String versionId, String versionNumber) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, dependencyState, body, match);
        }

        public SideInfo withCompatibleUpdate(
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl) {
            return withCompatibleUpdate(outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    compatibleDependencies, compatibleChangelog);
        }

        public SideInfo withCompatibleUpdate(
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl,
                List<VersionDependency> compatibleDependencies) {
            return withCompatibleUpdate(outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    compatibleDependencies, compatibleChangelog);
        }

        public SideInfo withCompatibleUpdate(
                boolean outdated,
                String compatibleVersionId,
                String compatibleVersionNumber,
                String compatibleUrl,
                List<VersionDependency> compatibleDependencies,
                String compatibleChangelog) {
            List<VersionDependency> deps = compatibleDependencies == null
                    ? List.of()
                    : List.copyOf(compatibleDependencies);
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, deps,
                    compatibleChangelog, fetchedAt, dependencyState, body, match);
        }

        public SideInfo withDependencies(List<VersionDependency> dependencies) {
            return withCompatibleUpdate(outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    dependencies, compatibleChangelog);
        }

        public SideInfo withCategories(List<String> categories) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, dependencyState, body, match);
        }

        public SideInfo withLinks(
                String wikiUrl,
                String sourceUrl,
                String issuesUrl,
                String discordUrl,
                String iconUrl,
                String description) {
            return new SideInfo(projectId, slug, clientSide, serverSide, title, miss,
                    versionId, versionNumber, outdated, compatibleVersionId, compatibleVersionNumber, compatibleUrl,
                    wikiUrl, sourceUrl, issuesUrl, discordUrl, iconUrl, description, categories, compatibleDependencies,
                    compatibleChangelog, fetchedAt, dependencyState, body, match);
        }

        public String projectUrl() {
            if (slug == null || slug.isBlank()) {
                return null;
            }
            return "https://modrinth.com/mod/" + slug;
        }

        public String versionUrl() {
            if (slug == null || slug.isBlank() || versionId == null || versionId.isBlank()) {
                return null;
            }
            return "https://modrinth.com/mod/" + slug + "/version/" + versionId;
        }

        public String bestCtaUrl() {
            if (outdated && compatibleUrl != null && !compatibleUrl.isBlank()) {
                return compatibleUrl;
            }
            String v = versionUrl();
            if (v != null) {
                return v;
            }
            return projectUrl();
        }
    }

    /** Counters for the most recent network scan (lookup + compat). */
    public record ScanStats(int apiRequests, int rateLimitWaits, int hashBatches, int projectBatches) {
        static final ScanStats EMPTY = new ScanStats(0, 0, 0, 0);
    }

    private static final class ScanSession {
        final HttpTransport transport;
        final Map<Path, String> hashByPath;
        int apiRequests;
        int rateLimitWaits;
        int hashBatches;
        int projectBatches;

        ScanSession(HttpTransport transport, Map<Path, String> hashByPath) {
            this.transport = transport;
            this.hashByPath = hashByPath != null ? hashByPath : new HashMap<>();
        }

        ScanStats toStats() {
            return new ScanStats(apiRequests, rateLimitWaits, hashBatches, projectBatches);
        }

        String hashOf(Path jar) throws Exception {
            String cached = hashByPath.get(jar);
            if (cached != null) {
                return cached;
            }
            String hash = sha512Hex(jar);
            hashByPath.put(jar, hash);
            return hash;
        }
    }

    private static volatile ScanStats lastScanStats = ScanStats.EMPTY;

    public interface HttpTransport {
        String postJson(String url, String body) throws IOException, InterruptedException;

        String getJson(String url) throws IOException, InterruptedException;
    }

    private ModrinthLookupService() {
    }

    public static int maxJarsPerReport() {
        return MAX_JARS_PER_REPORT;
    }

    private static String scanSay(String name, Object... values) {
        return dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                "text.mods.scan." + name, dev.mcstatus.watchtower.core.rulebook.RulebookText.values(values));
    }

    /** Stats from the most recent {@link #lookup} / {@link #enrichCompatibleUpdates} network work. */
    public static ScanStats lastScanStats() {
        return lastScanStats != null ? lastScanStats : ScanStats.EMPTY;
    }

    /**
     * Hash each candidate jar once. Mutates and returns {@code hashByPath} (creates one when null).
     */
    public static Map<Path, String> hashCandidates(
            List<Candidate> candidates, Map<Path, String> hashByPath, ModrinthScanProgress progress) {
        Map<Path, String> out = hashByPath != null ? hashByPath : new HashMap<>();
        if (candidates == null || candidates.isEmpty()) {
            return out;
        }
        ModrinthScanProgress observer = progress != null ? progress : ModrinthScanProgress.NOOP;
        int hashed = 0;
        int hashTotal = Math.min(candidates.size(), MAX_JARS_PER_REPORT);
        observer.stage("hash", scanSay("stage_hash"));
        for (Candidate c : candidates) {
            if (c == null || c.jarPath() == null || !Files.isRegularFile(c.jarPath())) {
                continue;
            }
            if (out.size() >= MAX_JARS_PER_REPORT && !out.containsKey(c.jarPath())) {
                break;
            }
            if (out.containsKey(c.jarPath())) {
                hashed++;
                observer.progress(Math.min(hashed, hashTotal), hashTotal);
                continue;
            }
            try {
                out.put(c.jarPath(), sha512Hex(c.jarPath()));
                hashed++;
                observer.progress(Math.min(hashed, hashTotal), hashTotal);
            } catch (Exception ignored) {
                // skip unreadable jars
            }
        }
        return out;
    }

    public static Map<String, SideInfo> lookup(List<Candidate> candidates, Path cacheFile, ReportConfig config) {
        return lookup(candidates, cacheFile, config, ModrinthScanProgress.NOOP, null);
    }

    /** Performs the network lookup used exclusively by the dedicated Modrinth scan. */
    public static Map<String, SideInfo> lookup(
            List<Candidate> candidates, Path cacheFile, ReportConfig config, ModrinthScanProgress progress) {
        return lookup(candidates, cacheFile, config, progress, null);
    }

    /**
     * Network lookup with optional precomputed jar hashes (avoids re-hashing within the same scan).
     */
    public static Map<String, SideInfo> lookup(
            List<Candidate> candidates,
            Path cacheFile,
            ReportConfig config,
            ModrinthScanProgress progress,
            Map<Path, String> hashByPath) {
        return lookup(candidates, cacheFile, config, progress, hashByPath, null);
    }

    /**
     * Network lookup with a second try by mod id for jars whose file hash Modrinth does not know
     * ({@link #matchMissesById}). A null {@code context} skips the second try.
     */
    public static Map<String, SideInfo> lookup(
            List<Candidate> candidates,
            Path cacheFile,
            ReportConfig config,
            ModrinthScanProgress progress,
            Map<Path, String> hashByPath,
            MatchContext context) {
        if (config == null || !config.modrinthLookup() || config.disasterRecovery()) {
            lastScanStats = ScanStats.EMPTY;
            return Map.of();
        }
        if (candidates == null || candidates.isEmpty()) {
            lastScanStats = ScanStats.EMPTY;
            return Map.of();
        }
        ModrinthScanProgress observer = progress != null ? progress : ModrinthScanProgress.NOOP;
        Map<Path, String> hashes = hashByPath != null ? hashByPath : new HashMap<>();
        hashCandidates(candidates, hashes, observer);

        String jarVersion = config.watchtowerVersion();
        Map<String, SideInfo> cache = loadCache(cacheFile, jarVersion);
        Instant now = Instant.now();
        Map<String, SideInfo> result = new LinkedHashMap<>();
        List<Candidate> needFetch = new ArrayList<>();
        Set<String> seenHashes = new HashSet<>();

        for (Candidate c : candidates) {
            if (c == null || c.jarPath() == null || !Files.isRegularFile(c.jarPath())) {
                continue;
            }
            if (result.size() + needFetch.size() >= MAX_JARS_PER_REPORT) {
                break;
            }
            String hash = hashes.get(c.jarPath());
            if (hash == null) {
                continue;
            }
            if (!seenHashes.add(hash)) {
                continue;
            }
            SideInfo cached = cache.get(hash);
            if (cached != null && isFresh(cached, now)) {
                result.put(hash, cached);
            } else {
                needFetch.add(c);
            }
        }

        observer.stage("cache", scanSay("stage_cache"));
        observer.detail(scanSay("detail_need_lookup", "count", String.valueOf(needFetch.size())));
        if (!needFetch.isEmpty()) {
            ScanSession session = new ScanSession(resolveTransport(), hashes);
            try {
                Map<String, SideInfo> fetched = fetchBatch(session, needFetch, config.modrinthRateLimit(), observer);
                if (context != null) {
                    fetched = withIdFallback(session, fetched, namesByHash(candidates, hashes, context),
                            context, config.modrinthRateLimit(), observer);
                }
                if (context != null) {
                    fetched = withNameFallback(session, fetched, candidates, hashes, context,
                            config.modrinthRateLimit(), observer);
                }
                result.putAll(fetched);
                cache.putAll(fetched);
                saveCache(cacheFile, cache, jarVersion);
            } catch (RateLimitExceeded ignored) {
                // Keep partial results; never break a report
                saveCache(cacheFile, cache, jarVersion);
            } catch (Exception ignored) {
                // never break a report
            }
            lastScanStats = session.toStats();
        } else {
            lastScanStats = ScanStats.EMPTY;
        }
        return result;
    }

    /** Every mod id and display name that shares one jar hash, in candidate order. */
    private static Map<String, List<String>> namesByHash(
            List<Candidate> candidates, Map<Path, String> hashes, MatchContext context) {
        Map<String, List<String>> out = new HashMap<>();
        for (Candidate c : candidates) {
            if (c == null || c.jarPath() == null || c.modId() == null) {
                continue;
            }
            String hash = hashes.get(c.jarPath());
            if (hash == null) {
                continue;
            }
            List<String> names = out.computeIfAbsent(hash, k -> new ArrayList<>());
            names.add(c.modId());
            String display = context.displayNameByModId().get(c.modId());
            if (display != null && !display.isBlank()) {
                names.add(display);
            }
        }
        return out;
    }

    /** Hashes local jars and returns existing cache entries only. This method never creates HTTP. */
    public static Map<String, SideInfo> lookupCacheOnly(List<Candidate> candidates, Path cacheFile) {
        return lookupCacheOnly(candidates, cacheFile, null);
    }

    public static Map<String, SideInfo> lookupCacheOnly(
            List<Candidate> candidates, Path cacheFile, Map<Path, String> hashByPath) {
        return lookupCacheOnly(candidates, cacheFile, hashByPath, null);
    }

    /** Cache-only lookup that treats a cache from another jar version as empty, like {@link #lookup}. */
    public static Map<String, SideInfo> lookupCacheOnly(
            List<Candidate> candidates, Path cacheFile, Map<Path, String> hashByPath, String jarVersion) {
        if (candidates == null || candidates.isEmpty()) {
            return Map.of();
        }
        Map<Path, String> hashes = hashByPath != null ? hashByPath : new HashMap<>();
        if (hashByPath == null) {
            hashCandidates(candidates, hashes, ModrinthScanProgress.NOOP);
        }
        Map<String, SideInfo> cache = loadCache(cacheFile, jarVersion);
        Map<String, SideInfo> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (Candidate candidate : candidates) {
            if (candidate == null || candidate.jarPath() == null || !Files.isRegularFile(candidate.jarPath())) {
                continue;
            }
            String hash = hashes.get(candidate.jarPath());
            if (hash == null) {
                continue;
            }
            if (seen.add(hash) && cache.containsKey(hash)) {
                result.put(hash, cache.get(hash));
            }
        }
        return result;
    }

    /**
     * For resolved projects, fetch newest loader/MC-compatible version and mark outdated when
     * the installed jar hash differs. Mutates values in {@code byModId}.
     *
     * @param installedHashByModId SHA-512 of the installed jar per mod id
     * @param priorityModIds       checked first (crash suspects, create/flywheel, …)
     */
    public static void enrichCompatibleUpdates(
            Map<String, SideInfo> byModId,
            Map<String, String> installedHashByModId,
            Set<String> priorityModIds,
            String loader,
            String minecraftVersion,
            int rateLimit) {
        enrichCompatibleUpdates(byModId, installedHashByModId, priorityModIds, loader, minecraftVersion,
                rateLimit, ModrinthScanProgress.NOOP);
    }

    static final class CompatScanContext {
        final Map<String, CompatFileMeta> compatFilesByVersionId = new LinkedHashMap<>();
        final Map<String, List<JsonObject>> projectVersionsByProjectId = new LinkedHashMap<>();
    }

    record CompatFileMeta(
            String projectId,
            String versionId,
            String versionNumber,
            String fileUrl,
            String filename) {
    }

    public static void enrichCompatibleUpdates(
            Map<String, SideInfo> byModId,
            Map<String, String> installedHashByModId,
            Set<String> priorityModIds,
            String loader,
            String minecraftVersion,
            int rateLimit,
            ModrinthScanProgress progress) {
        enrichCompatibleUpdates(byModId, installedHashByModId, priorityModIds, loader, minecraftVersion,
                rateLimit, progress, null);
    }

    static void enrichCompatibleUpdates(
            Map<String, SideInfo> byModId,
            Map<String, String> installedHashByModId,
            Set<String> priorityModIds,
            String loader,
            String minecraftVersion,
            int rateLimit,
            ModrinthScanProgress progress,
            CompatScanContext compatContext) {
        if (byModId == null || byModId.isEmpty()) {
            return;
        }
        ModrinthScanProgress observer = progress != null ? progress : ModrinthScanProgress.NOOP;
        String mrLoader = normalizeLoader(loader);
        // Loader always normalizes; MC may be blank — then fetchCompatible uses loader-only queries.
        String mc = minecraftVersion != null ? minecraftVersion.trim() : "";
        if (mrLoader.isBlank()) {
            return;
        }

        List<String> order = new ArrayList<>();
        if (priorityModIds != null) {
            for (String id : priorityModIds) {
                if (byModId.containsKey(id) && !order.contains(id)) {
                    order.add(id);
                }
            }
        }
        for (String id : byModId.keySet()) {
            if (!order.contains(id)) {
                order.add(id);
            }
        }

        ScanSession session = new ScanSession(resolveTransport(), null);
        // Preserve prior lookup counters when enrich runs in the same scan.
        ScanStats prior = lastScanStats != null ? lastScanStats : ScanStats.EMPTY;
        session.apiRequests = prior.apiRequests();
        session.rateLimitWaits = prior.rateLimitWaits();
        session.hashBatches = prior.hashBatches();
        session.projectBatches = prior.projectBatches();

        int fetched = 0;
        int total = Math.min(MAX_COMPAT_FETCHES, order.size());
        for (String modId : order) {
            if (fetched >= MAX_COMPAT_FETCHES) {
                break;
            }
            SideInfo info = byModId.get(modId);
            if (info == null || info.miss() || info.projectId() == null) {
                continue;
            }
            if (info.matchedById()) {
                // Modrinth does not know this jar, so which build is installed is unknown: no update claim.
                continue;
            }
            String installedHash = installedHashByModId != null ? installedHashByModId.get(modId) : null;
            try {
                SideInfo updated = fetchCompatible(session, info, installedHash, mrLoader, mc, rateLimit, compatContext);
                if (updated != null) {
                    byModId.put(modId, updated);
                    fetched++;
                    observer.progress(fetched, total);
                }
            } catch (RateLimitExceeded ignored) {
                // Second 429 after Retry-After — skip remaining Modrinth work for this report.
                break;
            } catch (Exception ignored) {
                // never break a report
            }
        }
        try {
            resolveDependencyTitles(byModId, session, rateLimit);
        } catch (Exception ignored) {
            // titles are display-only — never fail the scan
        }
        lastScanStats = session.toStats();
    }

    /** Write Modrinth identity / update fields onto matching mods[] rows. */
    public static void applyIdentityToMods(JsonArray mods, Map<String, SideInfo> byModId) {
        applyIdentityToMods(mods, byModId, null);
    }

    public static void applyIdentityToMods(JsonArray mods, Map<String, SideInfo> byModId, String loader) {
        if (mods == null || byModId == null || byModId.isEmpty()) {
            return;
        }
        String loaderLabel = loaderDisplayName(normalizeLoader(loader));
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null) {
                continue;
            }
            SideInfo info = byModId.get(id);
            if (info == null) {
                // Case-insensitive fallback for mixed-case mod ids.
                for (Map.Entry<String, SideInfo> e : byModId.entrySet()) {
                    if (id.equalsIgnoreCase(e.getKey())) {
                        info = e.getValue();
                        break;
                    }
                }
            }
            if (info == null || info.miss()) {
                continue;
            }
            if (info.projectId() != null) {
                mod.addProperty("modrinth_project_id", info.projectId());
            }
            if (info.slug() != null) {
                mod.addProperty("modrinth_slug", info.slug());
            }
            if (info.title() != null) {
                mod.addProperty("modrinth_title", info.title());
            }
            String projectUrl = info.projectUrl();
            if (projectUrl != null) {
                mod.addProperty("modrinth_url", projectUrl);
            }
            String how = info.matchKind();
            if (how != null) {
                mod.addProperty("modrinth_match", how);
            }
            if (info.versionId() != null) {
                mod.addProperty("modrinth_version_id", info.versionId());
            }
            if (info.versionNumber() != null) {
                mod.addProperty("modrinth_version_number", info.versionNumber());
            }
            String versionUrl = info.versionUrl();
            if (versionUrl != null) {
                mod.addProperty("modrinth_version_url", versionUrl);
            }
            // Found by mod id: Modrinth does not know this jar, so whether it is out of date is unknown.
            if (!info.matchedById()) {
                mod.addProperty("modrinth_outdated", info.outdated());
            }
            if (info.compatibleVersionId() != null) {
                mod.addProperty("modrinth_compatible_version_id", info.compatibleVersionId());
            }
            if (info.compatibleVersionNumber() != null) {
                mod.addProperty("modrinth_compatible_version_number", info.compatibleVersionNumber());
            }
            if (info.compatibleUrl() != null) {
                mod.addProperty("modrinth_compatible_url", info.compatibleUrl());
            }
            if (info.compatibleChangelog() != null && !info.compatibleChangelog().isBlank()) {
                mod.addProperty("modrinth_compatible_changelog", info.compatibleChangelog());
            }
            if (info.outdated() && info.compatibleVersionNumber() != null) {
                mod.addProperty("modrinth_update_label",
                        loaderLabel + " build " + info.compatibleVersionNumber() + " available");
            }
            String cta = info.bestCtaUrl();
            if (cta != null) {
                mod.addProperty("modrinth_cta_url", cta);
            }
            if (info.wikiUrl() != null && !info.wikiUrl().isBlank()) {
                mod.addProperty("modrinth_wiki_url", info.wikiUrl());
            }
            if (info.sourceUrl() != null && !info.sourceUrl().isBlank()) {
                mod.addProperty("modrinth_source_url", info.sourceUrl());
            }
            if (info.issuesUrl() != null && !info.issuesUrl().isBlank()) {
                mod.addProperty("modrinth_issues_url", info.issuesUrl());
            }
            if (info.discordUrl() != null && !info.discordUrl().isBlank()) {
                mod.addProperty("modrinth_discord_url", info.discordUrl());
            }
            if (info.iconUrl() != null && !info.iconUrl().isBlank()) {
                mod.addProperty("modrinth_icon_url", info.iconUrl());
            }
            if (info.description() != null && !info.description().isBlank()) {
                mod.addProperty("modrinth_description", info.description());
            }
            // beta.6: the page text is not copied into mod rows; GET /api/mods/modrinth-text reads it from the cache.
            mod.remove("modrinth_body");
            if (info.categories() != null && !info.categories().isEmpty()) {
                JsonArray cats = new JsonArray();
                for (String c : info.categories()) {
                    cats.add(c);
                }
                mod.add("modrinth_categories", cats);
            }
        }
    }

    /** Build {@code optional.modrinth_updates[]} from mods that are outdated. */
    public static JsonArray buildUpdatesSummary(JsonArray mods) {
        JsonArray out = new JsonArray();
        if (mods == null) {
            return out;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            if (!mod.has("modrinth_outdated") || !mod.get("modrinth_outdated").getAsBoolean()) {
                continue;
            }
            JsonObject row = new JsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null) {
                continue;
            }
            row.addProperty("mod_id", id);
            if (mod.has("modrinth_title")) {
                row.addProperty("title", mod.get("modrinth_title").getAsString());
            } else if (mod.has("display_name")) {
                row.addProperty("title", mod.get("display_name").getAsString());
            } else {
                row.addProperty("title", id);
            }
            if (mod.has("version")) {
                row.addProperty("current_version", mod.get("version").getAsString());
            }
            if (mod.has("modrinth_compatible_version_number")) {
                row.addProperty("latest_compatible",
                        mod.get("modrinth_compatible_version_number").getAsString());
            }
            // The row names the version it offers, so its impact fingerprint binds that version: the Desk sends this
            // id with the fingerprint, and ModMutateHttp checks the pair. Without it the row's fingerprint used "".
            if (mod.has("modrinth_compatible_version_id") && !mod.get("modrinth_compatible_version_id").isJsonNull()) {
                row.addProperty("compatible_version_id", mod.get("modrinth_compatible_version_id").getAsString());
            }
            if (mod.has("modrinth_compatible_url")) {
                row.addProperty("modrinth_compatible_url",
                        mod.get("modrinth_compatible_url").getAsString());
            } else if (mod.has("modrinth_cta_url")) {
                row.addProperty("modrinth_compatible_url", mod.get("modrinth_cta_url").getAsString());
            }
            if (mod.has("modrinth_compatible_changelog")) {
                row.addProperty("changelog", mod.get("modrinth_compatible_changelog").getAsString());
            }
            if (mod.has("modrinth_update_label")) {
                row.addProperty("label", mod.get("modrinth_update_label").getAsString());
            }
            // Create/Flywheel pairing hint
            if ("create".equals(id) || "flywheel".equals(id)) {
                row.addProperty("related_pair", "create".equals(id) ? "flywheel" : "create");
            }
            out.add(row);
        }
        return out;
    }

    /**
     * Second-pass after crash_summaries exist: ensure crash suspects get Modrinth identity
     * and compatible-update links. No-op when lookup disabled or DR.
     */
    public static void enrichCrashSuspects(JsonObject optional, ReportConfig config, String serverDir) {
        Map<String, ModVersionRequirementsCache.Entry> reqCache =
                (serverDir != null && !serverDir.isBlank())
                        ? ModVersionRequirementsCache.load(WatchtowerFiles.root(Path.of(serverDir)))
                        : Map.of();
        applyCrashSuspects(optional, gatherCrashSuspectInfo(optional, config, serverDir), reqCache);
    }

    /**
     * The disk half of {@link #enrichCrashSuspects}: hashes the listed jars and reads the Modrinth cache file.
     * Returns what is known per mod id, empty when lookup is off or nothing is cached.
     */
    public static Map<String, SideInfo> gatherCrashSuspectInfo(
            JsonObject optional, ReportConfig config, String serverDir) {
        if (optional == null || !optional.has("mods") || !optional.get("mods").isJsonArray()) {
            return Map.of();
        }
        Map<String, SideInfo> byId = Map.of();
        if (config != null && config.modrinthLookup() && serverDir != null && !serverDir.isBlank()) {
            List<Candidate> candidates = ModrinthScanJob.buildCandidates(optional, serverDir);
            Path cacheFile = WatchtowerFiles.modrinthCache(Path.of(serverDir));
            Map<Path, String> hashByPath = new HashMap<>();
            hashCandidates(candidates, hashByPath, ModrinthScanProgress.NOOP);
            Map<String, SideInfo> byHash = lookupCacheOnly(candidates, cacheFile, hashByPath);
            Map<String, SideInfo> loaded = new HashMap<>();
            for (Candidate c : candidates) {
                String hash = hashByPath.get(c.jarPath());
                if (hash == null) {
                    continue;
                }
                SideInfo info = byHash.get(hash);
                if (info != null && !info.miss()) {
                    loaded.put(c.modId(), info);
                }
            }
            byId = loaded;
        }
        return byId;
    }

    /** One mod's Modrinth page text and project link as the cache holds them; {@code why} says what is missing. */
    public record CachedText(String body, String url, String why) {
        static CachedText none(String why) {
            return new CachedText(null, null, why);
        }
    }

    /** The mod id to jar hash index the last scan wrote ({@code by_mod}); null when the cache has none. */
    static Map<String, String> loadModIndex(Path cacheFile) {
        try {
            if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
                return null;
            }
            JsonObject root = JsonParser.parseString(Files.readString(cacheFile)).getAsJsonObject();
            if (!root.has("by_mod") || !root.get("by_mod").isJsonObject()) {
                return null;
            }
            Map<String, String> out = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("by_mod").entrySet()) {
                if (e.getValue().isJsonPrimitive()) {
                    out.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().getAsString());
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes {@code by_mod} into the cache file root, keeping everything else. */
    public static void saveModIndex(Path cacheFile, Map<String, String> hashByModId) {
        try {
            if (cacheFile == null || hashByModId == null || !Files.isRegularFile(cacheFile)) {
                return;
            }
            JsonObject root = JsonParser.parseString(Files.readString(cacheFile)).getAsJsonObject();
            JsonObject idx = new JsonObject();
            hashByModId.forEach((k, v) -> idx.addProperty(k.toLowerCase(Locale.ROOT), v));
            root.add("by_mod", idx);
            SafeFiles.writeString(cacheFile, root.toString(), Durability.NO_SYNC);
        } catch (Exception ignored) {
            // best effort
        }
    }

    /**
     * The Modrinth page text of one installed mod, read from the cache file only (GET /api/mods/modrinth-text).
     * Never asks Modrinth. The text keeps the {@link #BODY_MAX_CHARS} cut at a line end.
     */
    public static CachedText cachedText(String modId, ReportConfig config, String serverDir) {
        if (modId == null || modId.isBlank() || config == null || !config.modrinthLookup()
                || serverDir == null || serverDir.isBlank()) {
            return CachedText.none("lookup_off");
        }
        String dir = Path.of(serverDir).toAbsolutePath().normalize().toString();
        Path cacheFile = WatchtowerFiles.modrinthCache(Path.of(dir));
        Map<String, String> index = loadModIndex(cacheFile);
        SideInfo info = null;
        if (index != null) {
            String hash = index.get(modId.toLowerCase(Locale.ROOT));
            if (hash == null) {
                return CachedText.none("not_in_scan");
            }
            info = loadCache(cacheFile, null).get(hash);
        } else {
            Path jar = ModrinthScanJob.jarFor(InstalledModIds.rowsForServer(dir), modId, dir);
            if (jar != null) {
                for (SideInfo i : lookupCacheOnly(List.of(new Candidate(modId, jar)), cacheFile, null).values()) {
                    if (i != null && !i.miss()) {
                        info = i;
                        break;
                    }
                }
            }
            if (info == null) {
                return CachedText.none("no_scan");
            }
        }
        if (info == null || info.miss()) {
            return CachedText.none("no_text");
        }
        String body = truncateBody(info.body());
        if (body == null || body.isBlank()) {
            return new CachedText(null, info.projectUrl(), "no_text");
        }
        return new CachedText(body, info.projectUrl(), null);
    }

    /**
     * Drops {@code modrinth_body} from the mod rows under {@code holder.mods}. Documents saved before beta.6 still carry
     * the page text; the answers that send mod rows drop it so they stay small. Changes the object it is given.
     */
    public static void dropPageText(JsonObject holder) {
        if (holder == null || !holder.has("mods") || !holder.get("mods").isJsonArray()) {
            return;
        }
        for (JsonElement el : holder.getAsJsonArray("mods")) {
            if (el.isJsonObject()) {
                el.getAsJsonObject().remove("modrinth_body");
            }
        }
    }

    /** The in-memory half of {@link #enrichCrashSuspects}. No file access. */
    public static void applyCrashSuspects(JsonObject optional, Map<String, SideInfo> byId) {
        applyCrashSuspects(optional, byId, Map.of());
    }

    /** The in-memory half of {@link #enrichCrashSuspects}, with optional preloaded requirements cache. */
    public static void applyCrashSuspects(
            JsonObject optional,
            Map<String, SideInfo> byId,
            Map<String, ModVersionRequirementsCache.Entry> reqCache) {
        if (optional == null || !optional.has("mods") || !optional.get("mods").isJsonArray()) {
            return;
        }
        JsonArray mods = optional.getAsJsonArray("mods");

        JsonArray summary = buildUpdatesSummary(mods);
        if (byId.isEmpty()) {
            mergeUpdateIdentityPreservingImpact(optional, summary);
            ModUpdateBriefing.sync(optional);
            return;
        }
        JsonArray updates = ModUpdateImpactAnalyzer.enrich(mods, summary, byId, reqCache != null ? reqCache : Map.of());
        if (updates.isEmpty()) {
            optional.remove("modrinth_updates");
        } else {
            optional.add("modrinth_updates", updates);
        }
        ModUpdateBriefing.sync(optional);
    }

    private static void mergeUpdateIdentityPreservingImpact(JsonObject optional, JsonArray summary) {
        JsonArray prior = optional.has("modrinth_updates") && optional.get("modrinth_updates").isJsonArray()
                ? optional.getAsJsonArray("modrinth_updates") : new JsonArray();
        Map<String, JsonObject> priorByMod = new HashMap<>();
        for (JsonElement el : prior) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId != null) {
                priorByMod.put(modId, row);
            }
        }
        JsonArray merged = new JsonArray();
        for (JsonElement el : summary) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject().deepCopy();
            String modId = Json.str(row, "mod_id", null);
            JsonObject old = modId != null ? priorByMod.get(modId) : null;
            if (old != null) {
                for (String key : List.of("impact_verdict", "impact_summary", "blockers", "co_updates", "dependents",
                        "impact_reason", "impact_label", "impact_checks", "impact_inconclusive", "dependency_state",
                        "confidence_why")) {
                    if (old.has(key) && !old.get(key).isJsonNull()) {
                        row.add(key, old.get(key).deepCopy());
                    }
                }
                // The fingerprint binds the version this row suggests now, so it is worked out again, not carried.
                if (row.has("impact_verdict") && !row.get("impact_verdict").isJsonNull()) {
                    row.addProperty("impact_fingerprint", ModUpdateImpactAnalyzer.fingerprintFor(modId, row));
                }
            }
            merged.add(row);
        }
        if (merged.isEmpty()) {
            optional.remove("modrinth_updates");
        } else {
            optional.add("modrinth_updates", merged);
        }
    }

    private static JsonObject findMod(JsonArray mods, String id) {
        if (mods == null || id == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            if (id.equalsIgnoreCase(Json.str(mod, "id", null))) {
                return mod;
            }
        }
        return null;
    }

    public static String sha512Hex(Path jar) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-512");
        try (InputStream in = Files.newInputStream(jar)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public static String normalizeLoader(String loader) {
        if (loader == null || loader.isBlank()) {
            return "neoforge";
        }
        String l = loader.trim().toLowerCase(Locale.ROOT);
        if (l.contains("fabric")) {
            return "fabric";
        }
        if (l.contains("quilt")) {
            return "quilt";
        }
        // Plain Forge (not NeoForge) stays forge for Modrinth loader filters.
        if (l.contains("neoforge")) {
            return "neoforge";
        }
        if (l.equals("forge") || (l.contains("forge") && !l.contains("neo"))) {
            return "forge";
        }
        // unknown → neoforge (1.21 primary line)
        return "neoforge";
    }

    /** Human label for update copy (e.g. "NeoForge build 1.2.3 available"). */
    public static String loaderDisplayName(String normalizedLoader) {
        String l = normalizeLoader(normalizedLoader);
        return switch (l) {
            case "fabric" -> "Fabric";
            case "quilt" -> "Quilt";
            case "forge" -> "Forge";
            default -> "NeoForge";
        };
    }

    public static String minecraftVersionFromMods(JsonArray mods) {
        if (mods == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            if ("minecraft".equalsIgnoreCase(Json.str(mod, "id", null))) {
                String v = Json.str(mod, "version", null);
                if (v != null && !v.isBlank() && !"?".equals(v)) {
                    // Same rule as the version list: -rc / -pre and snapshot ids stay whole, other suffixes are cut.
                    return normalizeMcVersion(v);
                }
            }
        }
        return null;
    }

    /**
     * Live-aware MC version: facts authoritative fields, then snapshot/platform, then jar heuristics.
     */
    public static String resolveMinecraftVersion(JsonObject facts, String serverDir) {
        String fromFacts = minecraftVersionFromFactsAuthoritative(facts);
        if (fromFacts != null && !fromFacts.isBlank()) {
            return fromFacts;
        }
        String fromServer = minecraftVersionFromServerDir(serverDir);
        if (fromServer != null && !fromServer.isBlank()) {
            return fromServer;
        }
        return minecraftVersionFromFactsHeuristics(facts);
    }

    /** Meta / native / spark / minecraft mod row only — no jar-suffix heuristics. */
    public static String minecraftVersionFromFactsAuthoritative(JsonObject facts) {
        if (facts == null) {
            return null;
        }
        JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional") : null;
        if (facts.has("meta") && facts.get("meta").isJsonObject()) {
            String explicit = normalizeMcVersion(Json.str(facts.getAsJsonObject("meta"), "minecraft_version", null));
            if (explicit != null) {
                return explicit;
            }
        }
        if (optional != null) {
            if (optional.has("watchtower_native") && optional.get("watchtower_native").isJsonObject()) {
                String fromNative = normalizeMcVersion(
                        Json.str(optional.getAsJsonObject("watchtower_native"), "minecraft_version", null));
                if (fromNative != null) {
                    return fromNative;
                }
            }
            String fromPlatform = platformMinecraft(optional.get("spark_profile"));
            if (fromPlatform == null) {
                fromPlatform = platformMinecraft(optional.get("spark"));
            }
            if (fromPlatform == null) {
                fromPlatform = platformMinecraft(optional.get("startup_profile"));
            }
            if (fromPlatform != null) {
                return fromPlatform;
            }
            if (optional.has("mods") && optional.get("mods").isJsonArray()) {
                String fromMods = minecraftVersionFromMods(optional.getAsJsonArray("mods"));
                if (fromMods != null) {
                    return fromMods;
                }
            }
        }
        return null;
    }

    /** Jar-suffix majority votes and NeoForge mod version mapping. */
    public static String minecraftVersionFromFactsHeuristics(JsonObject facts) {
        if (facts == null) {
            return null;
        }
        JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional") : null;
        if (optional != null && optional.has("mods") && optional.get("mods").isJsonArray()) {
            String fromSuffix = minecraftFromModVersionSuffixes(optional.getAsJsonArray("mods"));
            if (fromSuffix != null) {
                return fromSuffix;
            }
            return minecraftFromNeoForgeMod(optional.getAsJsonArray("mods"));
        }
        return null;
    }

    /**
     * Resolve Minecraft version for Modrinth compatible-update queries.
     * Live NeoForge facts omit a {@code minecraft} mod row from {@code optional.mods}, so we also
     * read spark / startup platform blocks, jar/version MC hints (majority + patch-level preferred),
     * and NeoForge version mapping.
     */
    public static String minecraftVersionFromFacts(JsonObject facts) {
        String authoritative = minecraftVersionFromFactsAuthoritative(facts);
        if (authoritative != null) {
            return authoritative;
        }
        return minecraftVersionFromFactsHeuristics(facts);
    }

    /**
     * Authoritative live-server MC version from {@code watchtower/snapshot.json} or
     * {@code watchtower/platform.json}. Prefer this over jar-string heuristics when the mod is running.
     */
    public static String minecraftVersionFromServerDir(String serverDir) {
        if (serverDir == null || serverDir.isBlank()) {
            return null;
        }
        Path watchtowerRoot = WatchtowerFiles.root(Path.of(serverDir));
        String fromSnapshot = readMinecraftVersionFromStore(watchtowerRoot, "snapshot");
        if (fromSnapshot != null) {
            return fromSnapshot;
        }
        return readMinecraftVersionFromStore(watchtowerRoot, "platform");
    }

    private static String readMinecraftVersionFromStore(Path watchtowerRoot, String name) {
        String raw;
        try {
            raw = StorageHandles.snapshotStore(watchtowerRoot).read(name);
        } catch (IOException e) {
            return null;
        } catch (IllegalStateException e) { // a stopped world reads as no snapshot (D34)
            dev.mcstatus.watchtower.core.storage.StorageStoppedState.rethrowUnlessStopped(e);
            return null;
        }
        if (raw == null) {
            return null;
        }
        try {
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            return normalizeMcVersion(Json.str(obj, "minecraft_version", null));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String platformMinecraft(JsonElement blockEl) {
        if (blockEl == null || !blockEl.isJsonObject()) {
            return null;
        }
        JsonObject block = blockEl.getAsJsonObject();
        if (!block.has("platform") || !block.get("platform").isJsonObject()) {
            return null;
        }
        return normalizeMcVersion(Json.str(block.getAsJsonObject("platform"), "minecraft", null));
    }

    /**
     * Infer Minecraft from jar/version strings across the pack.
     * Votes all hits and prefers a patch-level version ({@code 1.21.1}) over a parent
     * ({@code 1.21}) so one AppleSkin-style {@code +mc1.21} tag cannot poison updates.
     */
    private static String minecraftFromModVersionSuffixes(JsonArray mods) {
        if (mods == null) {
            return null;
        }
        Map<String, Integer> votes = new HashMap<>();
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            collectMinecraftHints(votes, Json.str(mod, "version", null));
            collectMinecraftHints(votes, Json.str(mod, "jar_file", null));
            collectMinecraftHints(votes, Json.str(mod, "modrinth_version_number", null));
        }
        return pickBestMinecraftVote(votes);
    }

    private static final java.util.regex.Pattern MC_EXPLICIT = java.util.regex.Pattern.compile(
            "(?i)(?:^|[^A-Za-z0-9])mc(\\d+\\.\\d+(?:\\.\\d+)?)");
    private static final java.util.regex.Pattern MC_PLUS_MINUS = java.util.regex.Pattern.compile(
            "(?i)[+-]mc(\\d+\\.\\d+(?:\\.\\d+)?)");
    /** {@code 1.21.1-1.3.2}, {@code 1.21.1-NeoForge-…}, jar {@code Foo-1.21.1-1.3.2.jar} */
    private static final java.util.regex.Pattern MC_LEADING = java.util.regex.Pattern.compile(
            "(?i)(?:^|[^0-9])(1\\.(?:1[6-9]|2[0-9])(?:\\.\\d+)?)(?=[-_+]|$)");

    static void collectMinecraftHints(Map<String, Integer> votes, String raw) {
        if (votes == null || raw == null || raw.isBlank()) {
            return;
        }
        String s = raw.strip();
        addMinecraftVotes(votes, MC_PLUS_MINUS.matcher(s));
        addMinecraftVotes(votes, MC_EXPLICIT.matcher(s));
        addMinecraftVotes(votes, MC_LEADING.matcher(s));
    }

    private static void addMinecraftVotes(Map<String, Integer> votes, java.util.regex.Matcher m) {
        while (m.find()) {
            String mc = normalizeMcVersion(m.group(1));
            if (mc == null || !looksLikeMinecraftRelease(mc)) {
                continue;
            }
            votes.merge(mc, 1, Integer::sum);
        }
    }

    /** Minecraft releases are {@code 1.16+} — reject mod versions like {@code 1.3.2}. */
    static boolean looksLikeMinecraftRelease(String mc) {
        if (mc == null || mc.isBlank()) {
            return false;
        }
        String[] parts = mc.split("\\.");
        if (parts.length < 2 || !"1".equals(parts[0])) {
            return false;
        }
        try {
            int minor = Integer.parseInt(parts[1]);
            return minor >= 16 && minor <= 99;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Prefer patch-level MC ({@code 1.21.1}) over parent ({@code 1.21}) when both appear;
     * among the same specificity, pick the highest vote count.
     */
    static String pickBestMinecraftVote(Map<String, Integer> votes) {
        if (votes == null || votes.isEmpty()) {
            return null;
        }
        return votes.entrySet().stream()
                .max(Comparator
                        .comparingInt((Map.Entry<String, Integer> e) -> minecraftSpecificity(e.getKey()))
                        .thenComparingInt(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private static int minecraftSpecificity(String mc) {
        if (mc == null || mc.isBlank()) {
            return 0;
        }
        return mc.split("\\.").length;
    }

    private static String minecraftFromNeoForgeMod(JsonArray mods) {
        if (mods == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null || (!"neoforge".equalsIgnoreCase(id) && !"forge".equalsIgnoreCase(id))) {
                continue;
            }
            String mapped = neoForgeVersionToMinecraft(Json.str(mod, "version", null));
            if (mapped != null) {
                return mapped;
            }
        }
        return null;
    }

    /** Map NeoForge {@code 21.1.x} → Minecraft {@code 1.21.1}. */
    static String neoForgeVersionToMinecraft(String neoVersion) {
        if (neoVersion == null || neoVersion.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d+)\\.(\\d+)(?:\\.\\d+)?")
                .matcher(neoVersion.trim());
        if (!m.find()) {
            return null;
        }
        return "1." + m.group(1) + "." + m.group(2);
    }

    /**
     * The version string Modrinth is asked for. Release candidates ({@code 1.21.1-rc1}), pre-releases
     * ({@code 1.21-pre2}) and snapshot weeks ({@code 25w14a}) stay whole: Modrinth tags them that way
     * and a file built for another game version is never offered (Q3). Any other suffix is cut off.
     */
    private static String normalizeMcVersion(String v) {
        if (v == null || v.isBlank() || "?".equals(v)) {
            return null;
        }
        String t = v.trim();
        if (t.matches("\\d+\\.\\d+(?:\\.\\d+)?-(?:rc|pre)\\d+") || t.matches("\\d{2}w\\d{2}[a-z]")) {
            return t;
        }
        int dash = t.indexOf('-');
        if (dash > 0) {
            t = t.substring(0, dash);
        }
        return t.matches("\\d+\\.\\d+(?:\\.\\d+)?") ? t : null;
    }

    /** Test hook. */
    public static void resetForTests() {
        transportForTests = null;
        httpClientCreationsForTests.set(0);
        lastScanStats = ScanStats.EMPTY;
    }

    public static void seedTransportForTests(HttpTransport transport) {
        transportForTests = transport;
    }

    public static int httpClientCreationsForTests() {
        return httpClientCreationsForTests.get();
    }

    static boolean isFresh(SideInfo info, Instant now) {
        if (info == null) {
            return false;
        }
        Instant at = info.fetchedAtOrEpoch();
        long age = now.getEpochSecond() - at.getEpochSecond();
        if (info.miss()) {
            return age <= MISS_RETRY_SECONDS;
        }
        return age <= HIT_TTL_SECONDS;
    }

    private static HttpTransport resolveTransport() {
        return transportForTests != null ? transportForTests : liveTransport();
    }

    private static Map<String, SideInfo> fetchBatch(
            ScanSession session, List<Candidate> needFetch, int rateLimit, ModrinthScanProgress progress)
            throws IOException, InterruptedException {
        HttpTransport transport = session.transport;
        List<String> hashes = new ArrayList<>();
        for (Candidate c : needFetch) {
            try {
                String hash = session.hashOf(c.jarPath());
                if (!hashes.contains(hash)) {
                    hashes.add(hash);
                }
            } catch (Exception ignored) {
                // skip
            }
        }
        if (hashes.isEmpty()) {
            return Map.of();
        }

        Map<String, String> projectByHash = new HashMap<>();
        Map<String, String> versionIdByHash = new HashMap<>();
        Map<String, String> versionNumberByHash = new HashMap<>();
        Set<String> projectIds = new HashSet<>();
        // A chunk Modrinth did not answer is not a miss: nothing about it is cached, so the next scan asks again.
        Set<String> unansweredHashes = new HashSet<>();
        Set<String> unansweredProjects = new HashSet<>();

        for (int i = 0; i < hashes.size(); i += HASH_CHUNK_SIZE) {
            List<String> chunk = hashes.subList(i, Math.min(i + HASH_CHUNK_SIZE, hashes.size()));
            progress.batch(i / HASH_CHUNK_SIZE + 1, (hashes.size() + HASH_CHUNK_SIZE - 1) / HASH_CHUNK_SIZE,
                    chunk.size());
            session.hashBatches++;
            throttle(rateLimit);
            JsonObject body = new JsonObject();
            JsonArray hashArr = new JsonArray();
            chunk.forEach(hashArr::add);
            body.add("hashes", hashArr);
            body.addProperty("algorithm", "sha512");
            String versionBody = transportPost(session, transport, VERSION_FILES_URL, body.toString());
            if (versionBody == null || versionBody.isBlank()) {
                unansweredHashes.addAll(chunk);
                continue;
            }
            JsonObject versions = JsonParser.parseString(versionBody).getAsJsonObject();
            for (String hash : chunk) {
                if (!versions.has(hash) || versions.get(hash).isJsonNull()) {
                    continue;
                }
                JsonObject ver = versions.getAsJsonObject(hash);
                if (ver.has("project_id") && !ver.get("project_id").isJsonNull()) {
                    String projectId = ver.get("project_id").getAsString();
                    projectByHash.put(hash, projectId);
                    projectIds.add(projectId);
                }
                if (ver.has("id") && !ver.get("id").isJsonNull()) {
                    versionIdByHash.put(hash, ver.get("id").getAsString());
                }
                if (ver.has("version_number") && !ver.get("version_number").isJsonNull()) {
                    versionNumberByHash.put(hash, ver.get("version_number").getAsString());
                }
            }
        }

        Map<String, JsonObject> projects = new HashMap<>();
        if (!projectIds.isEmpty()) {
            List<String> idList = new ArrayList<>(projectIds);
            for (int i = 0; i < idList.size(); i += PROJECT_ID_CHUNK_SIZE) {
                List<String> chunk = idList.subList(i, Math.min(i + PROJECT_ID_CHUNK_SIZE, idList.size()));
                progress.batch(i / PROJECT_ID_CHUNK_SIZE + 1,
                        (idList.size() + PROJECT_ID_CHUNK_SIZE - 1) / PROJECT_ID_CHUNK_SIZE, chunk.size());
                session.projectBatches++;
                throttle(rateLimit);
                JsonArray ids = new JsonArray();
                chunk.forEach(ids::add);
                String url = PROJECTS_URL + encodeIds(ids);
                String projectsBody = transportGet(session, transport, url);
                if (projectsBody == null || projectsBody.isBlank()) {
                    unansweredProjects.addAll(chunk);
                    continue;
                }
                JsonArray arr = JsonParser.parseString(projectsBody).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject p = el.getAsJsonObject();
                    if (p.has("id")) {
                        projects.put(p.get("id").getAsString(), p);
                    }
                }
            }
        }

        Instant fetchedAt = Instant.now();
        Map<String, SideInfo> out = new LinkedHashMap<>();
        for (String hash : hashes) {
            if (unansweredHashes.contains(hash)) {
                continue;
            }
            String projectId = projectByHash.get(hash);
            if (projectId == null) {
                out.put(hash, SideInfo.missInfo().withFetchedAt(fetchedAt));
                continue;
            }
            if (unansweredProjects.contains(projectId)) {
                continue;
            }
            JsonObject p = projects.get(projectId);
            if (p == null) {
                out.put(hash, SideInfo.missInfo().withFetchedAt(fetchedAt));
                continue;
            }
            out.put(hash, projectInfo(projectId, p, versionIdByHash.get(hash), versionNumberByHash.get(hash),
                    fetchedAt));
        }
        return out;
    }

    /** Side info from one Modrinth project answer, with the installed version when the file hash told it. */
    private static SideInfo projectInfo(
            String projectId, JsonObject p, String versionId, String versionNumber, Instant fetchedAt) {
        return new SideInfo(
                projectId,
                Json.str(p, "slug", null),
                strOr(p, "client_side", "unknown"),
                strOr(p, "server_side", "unknown"),
                Json.str(p, "title", null),
                false,
                versionId,
                versionNumber,
                false,
                null,
                null,
                null,
                blankToNull(Json.str(p, "wiki_url", null)),
                blankToNull(Json.str(p, "source_url", null)),
                blankToNull(Json.str(p, "issues_url", null)),
                blankToNull(Json.str(p, "discord_url", null)),
                blankToNull(Json.str(p, "icon_url", null)),
                truncateDescription(Json.str(p, "description", null)))
                .withCategories(parseCategories(p))
                .withBody(truncateBody(Json.str(p, "body", null)))
                .withFetchedAt(fetchedAt);
    }

    /**
     * Second try for jars whose file hash Modrinth does not know (a CurseForge build, a rebuilt jar): look the
     * project up by slug. The slugs tried are the mod id, the mod id with {@code _} as {@code -}, and the mod name
     * written as a slug. A project counts only when its slug is one of those and it lists the server's loader and
     * Minecraft version, so a short common id ({@code core}, {@code lib}) does not land on an unrelated project.
     * Without a known Minecraft version nothing is tried. Matches come back with {@code match = id} and no installed
     * version; misses stay misses. When Modrinth does not answer, those misses are dropped so nothing is cached.
     */
    /**
     * {@link #matchMissesById}, but a failure there (no network, a 429, a bad answer) costs only the misses: the hash
     * answers already fetched are kept and cached, and the misses are left out so the next scan asks again.
     */
    static Map<String, SideInfo> withIdFallback(
            ScanSession session,
            Map<String, SideInfo> fetched,
            Map<String, List<String>> namesByHash,
            MatchContext context,
            int rateLimit,
            ModrinthScanProgress observer) {
        try {
            return matchMissesById(session, fetched, namesByHash, context, rateLimit, observer);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            Map<String, SideInfo> kept = new LinkedHashMap<>();
            fetched.forEach((hash, info) -> {
                if (info != null && !info.miss()) {
                    kept.put(hash, info);
                }
            });
            return kept;
        }
    }

    private static final int MAX_NAME_SEARCHES = 20;

    /** Third try, by name search confirmed by exact jar file name. A failure drops only these misses. */
    static Map<String, SideInfo> withNameFallback(
            ScanSession session,
            Map<String, SideInfo> fetched,
            List<Candidate> candidates,
            Map<Path, String> hashes,
            MatchContext context,
            int rateLimit,
            ModrinthScanProgress observer) {
        Map<String, SideInfo> out = new LinkedHashMap<>(fetched);
        try {
            String loader = normalizeLoader(context.loader());
            String mc = normalizeMcVersion(context.minecraftVersion());
            if (loader == null || mc == null) {
                return fetched;
            }
            int searches = 0;
            Set<String> done = new HashSet<>();
            for (Candidate c : candidates) {
                if (searches >= MAX_NAME_SEARCHES) {
                    break;
                }
                if (c == null || c.jarPath() == null || c.modId() == null) {
                    continue;
                }
                String hash = hashes.get(c.jarPath());
                SideInfo cur = hash != null ? out.get(hash) : null;
                if (cur == null || !cur.miss() || !done.add(hash)) {
                    continue;
                }
                String display = context.displayNameByModId().get(c.modId());
                String query = display != null && !display.isBlank() ? display : c.modId();
                String fileName = c.jarPath().getFileName().toString();
                searches++;
                SideInfo found = nameSearch(session, query, fileName, loader, mc, rateLimit, cur.fetchedAt());
                if (found != null) {
                    out.put(hash, found);
                }
            }
            return out;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return fetched;
        }
    }

    private static SideInfo nameSearch(
            ScanSession session, String query, String fileName, String loader, String mc, int rateLimit,
            Instant fetchedAt) throws IOException, InterruptedException {
        String facets = "[[\"project_type:mod\"],[\"categories:" + loader + "\"],[\"versions:" + mc + "\"]]";
        throttle(rateLimit);
        String answer = transportGet(session, session.transport, "https://api.modrinth.com/v2/search?query="
                + URLEncoder.encode(query, StandardCharsets.UTF_8) + "&facets="
                + URLEncoder.encode(facets, StandardCharsets.UTF_8) + "&limit=5");
        if (answer == null || answer.isBlank()) {
            return null;
        }
        JsonElement parsed = JsonParser.parseString(answer);
        if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("hits")
                || !parsed.getAsJsonObject().get("hits").isJsonArray()) {
            return null;
        }
        int tried = 0;
        for (JsonElement hit : parsed.getAsJsonObject().getAsJsonArray("hits")) {
            if (tried >= 5 || !hit.isJsonObject()) {
                continue;
            }
            tried++;
            String pid = Json.str(hit.getAsJsonObject(), "project_id", null);
            if (pid == null) {
                continue;
            }
            throttle(rateLimit);
            String versions = transportGet(session, session.transport, PROJECT_VERSIONS_URL + pid
                    + "/version?loaders=" + URLEncoder.encode("[\"" + loader + "\"]", StandardCharsets.UTF_8)
                    + "&game_versions=" + URLEncoder.encode("[\"" + mc + "\"]", StandardCharsets.UTF_8));
            if (versions == null || versions.isBlank()) {
                continue;
            }
            JsonElement vp = JsonParser.parseString(versions);
            if (!vp.isJsonArray()) {
                continue;
            }
            for (JsonElement ve : vp.getAsJsonArray()) {
                if (!ve.isJsonObject() || !ve.getAsJsonObject().has("files")
                        || !ve.getAsJsonObject().get("files").isJsonArray()) {
                    continue;
                }
                for (JsonElement fe : ve.getAsJsonObject().getAsJsonArray("files")) {
                    if (fe.isJsonObject() && fileName.equals(Json.str(fe.getAsJsonObject(), "filename", null))) {
                        throttle(rateLimit);
                        String proj = transportGet(session, session.transport, PROJECT_VERSIONS_URL + pid);
                        if (proj == null || proj.isBlank() || !JsonParser.parseString(proj).isJsonObject()) {
                            return null;
                        }
                        JsonObject v = ve.getAsJsonObject();
                        return projectInfo(pid, JsonParser.parseString(proj).getAsJsonObject(),
                                Json.str(v, "id", null), Json.str(v, "version_number", null), fetchedAt)
                                .withMatch(SideInfo.MATCH_NAME);
                    }
                }
            }
        }
        return null;
    }

    static Map<String, SideInfo> matchMissesById(
            ScanSession session,
            Map<String, SideInfo> fetched,
            Map<String, List<String>> namesByHash,
            MatchContext context,
            int rateLimit,
            ModrinthScanProgress progress) throws IOException, InterruptedException {
        if (fetched == null || fetched.isEmpty() || context == null || namesByHash == null) {
            return fetched;
        }
        String loader = normalizeLoader(context.loader());
        String mc = normalizeMcVersion(context.minecraftVersion());
        if (mc == null) {
            return fetched;
        }
        Map<String, Set<String>> slugsByHash = new LinkedHashMap<>();
        Set<String> allSlugs = new LinkedHashSet<>();
        for (Map.Entry<String, SideInfo> e : fetched.entrySet()) {
            if (e.getValue() == null || !e.getValue().miss()) {
                continue;
            }
            Set<String> slugs = new LinkedHashSet<>();
            for (String name : namesByHash.getOrDefault(e.getKey(), List.of())) {
                slugs.addAll(candidateSlugs(name));
            }
            if (!slugs.isEmpty()) {
                slugsByHash.put(e.getKey(), slugs);
                allSlugs.addAll(slugs);
            }
        }
        if (allSlugs.isEmpty()) {
            return fetched;
        }
        Map<String, JsonObject> bySlug = new HashMap<>();
        Set<String> unanswered = new HashSet<>();
        List<String> slugList = new ArrayList<>(allSlugs);
        int batches = (slugList.size() + PROJECT_ID_CHUNK_SIZE - 1) / PROJECT_ID_CHUNK_SIZE;
        for (int i = 0; i < slugList.size(); i += PROJECT_ID_CHUNK_SIZE) {
            List<String> chunk = slugList.subList(i, Math.min(i + PROJECT_ID_CHUNK_SIZE, slugList.size()));
            progress.batch(i / PROJECT_ID_CHUNK_SIZE + 1, batches, chunk.size());
            session.projectBatches++;
            throttle(rateLimit);
            JsonArray ids = new JsonArray();
            chunk.forEach(ids::add);
            String answer = transportGet(session, session.transport, PROJECTS_URL + encodeIds(ids));
            if (answer == null || answer.isBlank()) {
                unanswered.addAll(chunk);
                continue;
            }
            JsonElement parsed = JsonParser.parseString(answer);
            if (!parsed.isJsonArray()) {
                unanswered.addAll(chunk);
                continue;
            }
            for (JsonElement el : parsed.getAsJsonArray()) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject p = el.getAsJsonObject();
                String slug = Json.str(p, "slug", null);
                if (slug != null) {
                    bySlug.put(slug.toLowerCase(Locale.ROOT), p);
                }
            }
        }
        Map<String, SideInfo> out = new LinkedHashMap<>(fetched);
        for (Map.Entry<String, Set<String>> e : slugsByHash.entrySet()) {
            SideInfo found = null;
            boolean allAnswered = true;
            for (String slug : e.getValue()) {
                if (unanswered.contains(slug)) {
                    allAnswered = false;
                    continue;
                }
                JsonObject p = bySlug.get(slug);
                String projectId = p != null ? Json.str(p, "id", null) : null;
                if (projectId != null && slug.equalsIgnoreCase(Json.str(p, "slug", null))
                        && listsValue(p, "loaders", loader) && listsValue(p, "game_versions", mc)) {
                    found = projectInfo(projectId, p, null, null, out.get(e.getKey()).fetchedAt())
                            .withMatch(SideInfo.MATCH_ID);
                    break;
                }
            }
            if (found != null) {
                out.put(e.getKey(), found);
            } else if (!allAnswered) {
                out.remove(e.getKey());
            }
        }
        return out;
    }

    /** The slugs one mod id or name could have on Modrinth: as written, and with {@code _} or spaces as {@code -}. */
    static Set<String> candidateSlugs(String name) {
        Set<String> out = new LinkedHashSet<>();
        if (name == null || name.isBlank()) {
            return out;
        }
        String lower = name.trim().toLowerCase(Locale.ROOT);
        if (lower.matches("[a-z0-9_-]{2,64}")) {
            out.add(lower);
            out.add(lower.replace('_', '-'));
        }
        String slug = lower.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() >= 2 && slug.length() <= 64) {
            out.add(slug);
        }
        return out;
    }

    private static boolean listsValue(JsonObject p, String key, String wanted) {
        if (p == null || wanted == null || !p.has(key) || !p.get(key).isJsonArray()) {
            return false;
        }
        for (JsonElement el : p.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive() && wanted.equalsIgnoreCase(el.getAsString().trim())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> parseCategories(JsonObject project) {
        if (project == null || !project.has("categories") || !project.get("categories").isJsonArray()) {
            return List.of();
        }
        JsonArray arr = project.getAsJsonArray("categories");
        List<String> parsed = new ArrayList<>();
        for (JsonElement el : arr) {
            if (el != null && el.isJsonPrimitive()) {
                String c = el.getAsString().trim();
                if (!c.isEmpty()) {
                    parsed.add(c);
                }
            }
        }
        return List.copyOf(parsed);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    private static String truncateDescription(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String t = raw.strip();
        if (t.length() <= DESCRIPTION_MAX_CHARS) {
            return t;
        }
        return t.substring(0, DESCRIPTION_MAX_CHARS - 1) + "…";
    }

    /** At most {@link #BODY_MAX_CHARS}, cut at the end of a line so no line is left half written. */
    static String truncateBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String t = raw.strip().replace("\r\n", "\n");
        if (t.length() <= BODY_MAX_CHARS) {
            return t;
        }
        int cut = t.lastIndexOf('\n', BODY_MAX_CHARS);
        if (cut <= 0) {
            // No line end to cut at: cut at the limit, but never between the two halves of one character.
            cut = Character.isLowSurrogate(t.charAt(BODY_MAX_CHARS)) ? BODY_MAX_CHARS - 1 : BODY_MAX_CHARS;
        }
        String head = t.substring(0, cut).stripTrailing();
        return head.isEmpty() ? null : head;
    }

    private static String truncateChangelog(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String t = raw.strip();
        if (t.length() <= CHANGELOG_MAX_CHARS) {
            return t;
        }
        return t.substring(0, CHANGELOG_MAX_CHARS - 1) + "…";
    }

    private static SideInfo fetchCompatible(
            ScanSession session,
            SideInfo info,
            String installedHash,
            String loader,
            String mcVersion,
            int rateLimit,
            CompatScanContext compatContext) throws IOException, InterruptedException {
        HttpTransport transport = session.transport;
        JsonArray arr = fetchProjectVersions(session, transport, info.projectId(), loader, mcVersion, rateLimit);
        // Exact MC filter sometimes returns empty (1.21 vs 1.21.1). Retry loader-only, then prefer MC match.
        if (arr.isEmpty() && mcVersion != null && !mcVersion.isBlank()) {
            arr = preferMatchingGameVersion(
                    fetchProjectVersions(session, transport, info.projectId(), loader, null, rateLimit),
                    mcVersion);
        }
        if (arr == null || arr.isEmpty()) {
            return info;
        }
        if (compatContext != null && info.projectId() != null) {
            List<JsonObject> verList = new ArrayList<>(arr.size());
            for (JsonElement el : arr) {
                if (el.isJsonObject()) {
                    verList.add(el.getAsJsonObject());
                }
            }
            compatContext.projectVersionsByProjectId.putIfAbsent(info.projectId(), List.copyOf(verList));
        }
        // API returns newest first — still guard against wrong-MC / older-line picks.
        JsonObject newest = selectNewerCompatible(arr, info);
        if (newest == null) {
            return info;
        }
        String compatId = Json.str(newest, "id", null);
        String compatNum = Json.str(newest, "version_number", null);
        if (compatContext != null && compatId != null && !compatId.isBlank()) {
            CompatFileMeta meta = primaryFileMeta(info.projectId(), newest);
            if (meta != null) {
                compatContext.compatFilesByVersionId.putIfAbsent(compatId, meta);
            }
        }
        String compatUrl = (info.slug() != null && compatId != null)
                ? "https://modrinth.com/mod/" + info.slug() + "/version/" + compatId
                : info.projectUrl();

        String newestHash = primaryFileSha512(newest);
        boolean outdated = false;
        if (installedHash != null && newestHash != null) {
            outdated = !installedHash.equalsIgnoreCase(newestHash);
        } else if (compatId != null && info.versionId() != null) {
            outdated = !compatId.equals(info.versionId());
        }
        if (outdated && !isNewerThanInstalled(info, newest)) {
            // Same jar line / older release (e.g. 1.21-1.2.4 vs installed 1.21.1-1.3.2).
            return info;
        }

        List<VersionDependency> deps = parseVersionDependencies(newest);
        String depState = deps.isEmpty() ? null : "listed";
        if (deps.isEmpty() && rawDependencyCount(newest) > 0) {
            depState = "unreadable";
        } else if (deps.isEmpty() && compatId != null) {
            try {
                JsonObject full = fetchVersionJson(session, transport, compatId, rateLimit);
                deps = parseVersionDependencies(full);
                depState = !deps.isEmpty() ? "listed" : rawDependencyCount(full) > 0 ? "unreadable" : "none_listed";
            } catch (OutboundRefused refused) {
                // A call that was refused is not "no dependencies": give up on this mod's update details.
                throw refused;
            } catch (Exception ignored) {
                // keep empty; the analyzer says the fetch failed
                depState = "fetch_failed";
            }
        } else if (deps.isEmpty()) {
            depState = "none_listed";
        }

        String changelog = truncateChangelog(Json.str(newest, "changelog", null));
        SideInfo updated = info.withCompatibleUpdate(outdated, compatId, compatNum, compatUrl, deps, changelog)
                .withDependencyState(depState);
        // Preserve existing timestamp; stamp now only when missing (compat-only path).
        if (updated.fetchedAt() == null) {
            updated = updated.withFetchedAt(Instant.now());
        }
        return updated;
    }

    /**
     * Pick the first Modrinth version that is actually newer than the installed build.
     * Skips parent-MC / older-line releases when the installed version number is known.
     */
    static JsonObject selectNewerCompatible(JsonArray versions, SideInfo installed) {
        if (versions == null || versions.isEmpty()) {
            return null;
        }
        for (JsonElement el : versions) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject candidate = el.getAsJsonObject();
            if (installed == null || isNewerThanInstalled(installed, candidate)) {
                return candidate;
            }
            String candId = Json.str(candidate, "id", null);
            if (candId != null && installed.versionId() != null && candId.equals(installed.versionId())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * True when {@code candidate} looks like a real upgrade vs the installed Modrinth version.
     * Rejects parent-line releases ({@code 1.21-*} when installed is {@code 1.21.1-*}) and
     * same-line downgrades by mod version number.
     */
    static boolean isNewerThanInstalled(SideInfo installed, JsonObject candidate) {
        if (installed == null || candidate == null) {
            return true;
        }
        String candId = Json.str(candidate, "id", null);
        if (candId != null && installed.versionId() != null && candId.equals(installed.versionId())) {
            return false;
        }
        String installedNum = installed.versionNumber();
        String candNum = Json.str(candidate, "version_number", null);
        if (installedNum != null && candNum != null) {
            int cmp = compareMcTaggedVersions(candNum, installedNum);
            if (cmp != 0) {
                return cmp > 0;
            }
            McTaggedVersion left = parseMcTaggedVersion(candNum);
            McTaggedVersion right = parseMcTaggedVersion(installedNum);
            if (left != null && right != null
                    && left.minecraft() != null && right.minecraft() != null) {
                // Both parsed and equal / incomparable across MC lines — not a newer install.
                return false;
            }
        }
        // No usable version numbers — allow hash/id difference to decide.
        return true;
    }

    /**
     * Compare Modrinth-style {@code MC-modver} strings.
     * @return positive if {@code a} is newer than {@code b}, negative if older, 0 if equal/unknown
     */
    static int compareMcTaggedVersions(String a, String b) {
        McTaggedVersion left = parseMcTaggedVersion(a);
        McTaggedVersion right = parseMcTaggedVersion(b);
        if (left == null || right == null) {
            return 0;
        }
        if (left.minecraft() != null && right.minecraft() != null) {
            if (isParentMinecraft(left.minecraft(), right.minecraft())) {
                // a is parent of b (1.21 vs 1.21.1) — older / wrong line for this pack
                return -1;
            }
            if (isParentMinecraft(right.minecraft(), left.minecraft())) {
                return 1;
            }
            int mcCmp = compareDotted(left.minecraft(), right.minecraft());
            if (mcCmp != 0) {
                // Different MC lines (1.20.1 vs 1.21.1) — not an in-place update
                return 0;
            }
        }
        if (left.modVersion() != null && right.modVersion() != null) {
            return compareDotted(left.modVersion(), right.modVersion());
        }
        return 0;
    }

    static boolean isParentMinecraft(String parent, String child) {
        if (parent == null || child == null || parent.equals(child)) {
            return false;
        }
        return child.startsWith(parent + ".");
    }

    static McTaggedVersion parseMcTaggedVersion(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(1\\.(?:1[6-9]|2[0-9])(?:\\.\\d+)?)[-_.+](.+)$")
                .matcher(s);
        if (m.matches()) {
            return new McTaggedVersion(m.group(1), m.group(2));
        }
        return new McTaggedVersion(null, s);
    }

    /** Orders by {@link VersionCompare}; a pair it cannot order reads as equal (R13 D12). */
    private static int compareDotted(String a, String b) {
        return switch (VersionCompare.compare(a, b)) {
            case LESS -> -1;
            case GREATER -> 1;
            case EQUAL, INCOMPARABLE -> 0;
        };
    }

    record McTaggedVersion(String minecraft, String modVersion) {
    }

    private static JsonArray fetchProjectVersions(
            ScanSession session,
            HttpTransport transport,
            String projectId,
            String loader,
            String mcVersion,
            int rateLimit) throws IOException, InterruptedException {
        throttle(rateLimit);
        String loaders = URLEncoder.encode("[\"%s\"]".formatted(loader), StandardCharsets.UTF_8);
        String url = PROJECT_VERSIONS_URL + projectId + "/version?loaders=" + loaders;
        if (mcVersion != null && !mcVersion.isBlank()) {
            String games = URLEncoder.encode("[\"%s\"]".formatted(mcVersion), StandardCharsets.UTF_8);
            url += "&game_versions=" + games;
        }
        String body = transportGet(session, transport, url);
        if (body == null || body.isBlank()) {
            return new JsonArray();
        }
        JsonElement parsed = JsonParser.parseString(body);
        return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
    }

    /** Prefer versions whose game_versions include {@code mc} (or its major.minor parent). */
    public static JsonArray preferMatchingGameVersion(JsonArray versions, String mc) {
        if (versions == null || versions.isEmpty() || mc == null || mc.isBlank()) {
            return versions == null ? new JsonArray() : versions;
        }
        JsonArray exact = new JsonArray();
        JsonArray parent = new JsonArray();
        String parentMc = parentMinecraftVersion(mc);
        for (JsonElement el : versions) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject v = el.getAsJsonObject();
            if (!v.has("game_versions") || !v.get("game_versions").isJsonArray()) {
                continue;
            }
            boolean hitExact = false;
            boolean hitParent = false;
            for (JsonElement gv : v.getAsJsonArray("game_versions")) {
                if (!gv.isJsonPrimitive()) {
                    continue;
                }
                String g = gv.getAsString();
                if (mc.equals(g)) {
                    hitExact = true;
                } else if (parentMc != null && parentMc.equals(g)) {
                    hitParent = true;
                }
            }
            if (hitExact) {
                exact.add(v);
            } else if (hitParent) {
                parent.add(v);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        if (!parent.isEmpty()) {
            return parent;
        }
        // No MC overlap — do not treat a different-game-version release as an update.
        return new JsonArray();
    }

    static String parentMinecraftVersion(String mc) {
        if (mc == null || mc.isBlank()) {
            return null;
        }
        String[] parts = mc.trim().split("\\.");
        // A release candidate or pre-release has no release line to fall back to (Q3).
        if (parts.length >= 3 && parts[2].matches("\\d+")) {
            return parts[0] + "." + parts[1];
        }
        return null;
    }

    static List<VersionDependency> parseVersionDependencies(JsonObject version) {
        List<VersionDependency> out = new ArrayList<>();
        if (version == null || !version.has("dependencies") || !version.get("dependencies").isJsonArray()) {
            return out;
        }
        for (JsonElement el : version.getAsJsonArray("dependencies")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            String type = Json.str(d, "dependency_type", null);
            if (type == null || type.isBlank()) {
                continue;
            }
            String projectId = Json.str(d, "project_id", null);
            String versionId = Json.str(d, "version_id", null);
            if ((projectId == null || projectId.isBlank()) && (versionId == null || versionId.isBlank())) {
                continue;
            }
            out.add(new VersionDependency(
                    projectId,
                    versionId,
                    type.toLowerCase(Locale.ROOT),
                    Json.str(d, "title", null),
                    Json.str(d, "slug", null),
                    Json.str(d, "version_number", null)));
        }
        return out;
    }

    /**
     * Attach Modrinth project titles/slugs and pinned version numbers to version dependencies so
     * impact analysis can show friendly names and check exact {@code version_id} requirements.
     */
    static void resolveDependencyTitles(
            Map<String, SideInfo> byModId,
            ScanSession session,
            int rateLimit) throws IOException, InterruptedException {
        if (byModId == null || byModId.isEmpty()) {
            return;
        }
        resolveDependencyVersions(byModId, session, rateLimit);

        Map<String, String> titles = new HashMap<>();
        Map<String, String> slugs = new HashMap<>();
        for (SideInfo info : byModId.values()) {
            if (info == null || info.projectId() == null) {
                continue;
            }
            if (info.title() != null && !info.title().isBlank()) {
                titles.put(info.projectId(), info.title());
            }
            if (info.slug() != null && !info.slug().isBlank()) {
                slugs.put(info.projectId(), info.slug());
            }
        }

        Set<String> needFetch = new LinkedHashSet<>();
        for (SideInfo info : byModId.values()) {
            if (info == null || info.compatibleDependencies() == null) {
                continue;
            }
            for (VersionDependency dep : info.compatibleDependencies()) {
                if (dep.projectId() == null || dep.projectId().isBlank()) {
                    continue;
                }
                if (dep.title() != null && !dep.title().isBlank()) {
                    titles.putIfAbsent(dep.projectId(), dep.title());
                }
                if (dep.slug() != null && !dep.slug().isBlank()) {
                    slugs.putIfAbsent(dep.projectId(), dep.slug());
                }
                if (!titles.containsKey(dep.projectId())) {
                    needFetch.add(dep.projectId());
                }
            }
        }

        if (!needFetch.isEmpty() && session != null) {
            List<String> idList = new ArrayList<>(needFetch);
            HttpTransport transport = session.transport;
            for (int i = 0; i < idList.size(); i += PROJECT_ID_CHUNK_SIZE) {
                List<String> chunk = idList.subList(i, Math.min(i + PROJECT_ID_CHUNK_SIZE, idList.size()));
                session.projectBatches++;
                throttle(rateLimit);
                JsonArray ids = new JsonArray();
                chunk.forEach(ids::add);
                String projectsBody = transportGet(session, transport, PROJECTS_URL + encodeIds(ids));
                if (projectsBody == null || projectsBody.isBlank()) {
                    continue;
                }
                JsonArray arr = JsonParser.parseString(projectsBody).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject p = el.getAsJsonObject();
                    String id = Json.str(p, "id", null);
                    if (id == null) {
                        continue;
                    }
                    String title = Json.str(p, "title", null);
                    String slug = Json.str(p, "slug", null);
                    if (title != null && !title.isBlank()) {
                        titles.put(id, title);
                    }
                    if (slug != null && !slug.isBlank()) {
                        slugs.put(id, slug);
                    }
                }
            }
        }

        for (Map.Entry<String, SideInfo> entry : byModId.entrySet()) {
            SideInfo info = entry.getValue();
            if (info == null || info.compatibleDependencies() == null || info.compatibleDependencies().isEmpty()) {
                continue;
            }
            boolean changed = false;
            List<VersionDependency> next = new ArrayList<>(info.compatibleDependencies().size());
            for (VersionDependency dep : info.compatibleDependencies()) {
                String title = dep.title();
                String slug = dep.slug();
                if ((title == null || title.isBlank()) && dep.projectId() != null) {
                    title = titles.get(dep.projectId());
                }
                if ((slug == null || slug.isBlank()) && dep.projectId() != null) {
                    slug = slugs.get(dep.projectId());
                }
                if (!Objects.equals(title, dep.title()) || !Objects.equals(slug, dep.slug())) {
                    changed = true;
                    next.add(dep.withIdentity(title, slug));
                } else {
                    next.add(dep);
                }
            }
            if (changed) {
                entry.setValue(info.withDependencies(next));
            }
        }
    }

    private static void resolveDependencyVersions(
            Map<String, SideInfo> byModId,
            ScanSession session,
            int rateLimit) throws IOException, InterruptedException {
        if (session == null) {
            return;
        }
        Set<String> needVersions = new LinkedHashSet<>();
        for (SideInfo info : byModId.values()) {
            if (info == null || info.compatibleDependencies() == null) {
                continue;
            }
            for (VersionDependency dep : info.compatibleDependencies()) {
                if ("required".equals(dep.dependencyType())
                        && dep.versionId() != null && !dep.versionId().isBlank()
                        && (dep.versionNumber() == null || dep.versionNumber().isBlank())) {
                    needVersions.add(dep.versionId().trim());
                }
            }
        }
        if (needVersions.isEmpty()) {
            return;
        }
        Map<String, String> versionNumbersById = new HashMap<>();
        Map<String, String> projectIdsByVersionId = new HashMap<>();
        List<String> idList = new ArrayList<>(needVersions);
        HttpTransport transport = session.transport;
        try {
            for (int i = 0; i < idList.size(); i += PROJECT_ID_CHUNK_SIZE) {
                List<String> chunk = idList.subList(i, Math.min(i + PROJECT_ID_CHUNK_SIZE, idList.size()));
                throttle(rateLimit);
                JsonArray ids = new JsonArray();
                chunk.forEach(ids::add);
                String body = transportGet(session, transport, VERSIONS_URL + encodeIds(ids));
                if (body == null || body.isBlank()) {
                    continue;
                }
                JsonElement parsed = JsonParser.parseString(body);
                if (!parsed.isJsonArray()) {
                    continue;
                }
                for (JsonElement el : parsed.getAsJsonArray()) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject v = el.getAsJsonObject();
                    String id = Json.str(v, "id", null);
                    if (id == null || id.isBlank()) {
                        continue;
                    }
                    String num = Json.str(v, "version_number", null);
                    if (num != null && !num.isBlank()) {
                        versionNumbersById.put(id, num);
                    }
                    String pid = Json.str(v, "project_id", null);
                    if (pid != null && !pid.isBlank()) {
                        projectIdsByVersionId.put(id, pid);
                    }
                }
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (OutboundRefused e) {
            throw e;
        } catch (Exception ignored) {
            // version numbers are best-effort; continue with project title lookup
        }

        if (versionNumbersById.isEmpty() && projectIdsByVersionId.isEmpty()) {
            return;
        }
        for (Map.Entry<String, SideInfo> entry : byModId.entrySet()) {
            SideInfo info = entry.getValue();
            if (info == null || info.compatibleDependencies() == null || info.compatibleDependencies().isEmpty()) {
                continue;
            }
            boolean changed = false;
            List<VersionDependency> next = new ArrayList<>(info.compatibleDependencies().size());
            for (VersionDependency dep : info.compatibleDependencies()) {
                String vid = dep.versionId() != null ? dep.versionId().trim() : null;
                if (vid != null && "required".equals(dep.dependencyType())) {
                    String pid = projectIdsByVersionId.get(vid);
                    String num = versionNumbersById.get(vid);
                    VersionDependency updated = dep.withResolvedVersion(pid, num);
                    if (!updated.equals(dep)) {
                        changed = true;
                        next.add(updated);
                        continue;
                    }
                }
                next.add(dep);
            }
            if (changed) {
                entry.setValue(info.withDependencies(next));
            }
        }
    }

    private static JsonObject fetchVersionJson(
            ScanSession session,
            HttpTransport transport,
            String versionId,
            int rateLimit) throws IOException, InterruptedException {
        throttle(rateLimit);
        String body = transportGet(session, transport, VERSION_URL + versionId);
        if (body == null || body.isBlank()) {
            throw new IOException("Modrinth sent an empty answer for version " + versionId);
        }
        return JsonParser.parseString(body).getAsJsonObject();
    }

    /** How many dependency entries the version lists, readable or not. */
    static int rawDependencyCount(JsonObject version) {
        if (version == null || !version.has("dependencies") || !version.get("dependencies").isJsonArray()) {
            return 0;
        }
        return version.getAsJsonArray("dependencies").size();
    }

    static List<JsonObject> fetchProjectVersionsForPlanner(
            String projectId,
            String loader,
            String mcVersion,
            int rateLimit) {
        if (projectId == null || projectId.isBlank()) {
            return List.of();
        }
        String mrLoader = normalizeLoader(loader);
        if (mrLoader.isBlank()) {
            return List.of();
        }
        ScanSession session = new ScanSession(resolveTransport(), null);
        try {
            JsonArray arr = fetchProjectVersions(session, session.transport, projectId, mrLoader, mcVersion, rateLimit);
            if (arr.isEmpty() && mcVersion != null && !mcVersion.isBlank()) {
                arr = preferMatchingGameVersion(
                        fetchProjectVersions(session, session.transport, projectId, mrLoader, null, rateLimit),
                        mcVersion);
            }
            List<JsonObject> out = new ArrayList<>(arr.size());
            for (JsonElement el : arr) {
                if (el.isJsonObject()) {
                    out.add(el.getAsJsonObject());
                }
            }
            return List.copyOf(out);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    static CompatFileMeta primaryFileMeta(String projectId, JsonObject version) {
        if (version == null || !version.has("files") || !version.get("files").isJsonArray()) {
            return null;
        }
        String verId = Json.str(version, "id", null);
        String verNum = Json.str(version, "version_number", null);
        JsonArray files = version.getAsJsonArray("files");
        JsonObject chosen = null;
        for (JsonElement el : files) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject f = el.getAsJsonObject();
            if (f.has("primary") && f.get("primary").getAsBoolean()) {
                chosen = f;
                break;
            }
            if (chosen == null) {
                chosen = f;
            }
        }
        if (chosen == null) {
            return null;
        }
        String url = Json.str(chosen, "url", null);
        String filename = Json.str(chosen, "filename", null);
        if (url == null || url.isBlank()) {
            return null;
        }
        return new CompatFileMeta(projectId, verId, verNum, url, filename);
    }

    private static String primaryFileSha512(JsonObject version) {
        if (version == null || !version.has("files") || !version.get("files").isJsonArray()) {
            return null;
        }
        for (JsonElement el : version.getAsJsonArray("files")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject f = el.getAsJsonObject();
            boolean primary = f.has("primary") && f.get("primary").getAsBoolean();
            if (!primary) {
                continue;
            }
            if (f.has("hashes") && f.get("hashes").isJsonObject()) {
                return Json.str(f.getAsJsonObject("hashes"), "sha512", null);
            }
        }
        // fallback first file
        JsonArray files = version.getAsJsonArray("files");
        if (files.size() > 0 && files.get(0).isJsonObject()) {
            JsonObject f = files.get(0).getAsJsonObject();
            if (f.has("hashes") && f.get("hashes").isJsonObject()) {
                return Json.str(f.getAsJsonObject("hashes"), "sha512", null);
            }
        }
        return null;
    }

    private static String transportPost(ScanSession session, HttpTransport transport, String url, String body)
            throws IOException, InterruptedException {
        if (session != null) {
            session.apiRequests++;
        }
        try {
            return transport.postJson(url, body);
        } catch (RateLimitExceeded e) {
            if (session != null) {
                session.rateLimitWaits++;
            }
            throw e;
        }
    }

    private static String transportGet(ScanSession session, HttpTransport transport, String url)
            throws IOException, InterruptedException {
        if (session != null) {
            session.apiRequests++;
        }
        try {
            return transport.getJson(url);
        } catch (RateLimitExceeded e) {
            if (session != null) {
                session.rateLimitWaits++;
            }
            throw e;
        }
    }

    private static HttpTransport liveTransport() {
        return liveTransport(Internet.outbound());
    }

    /** The live transport over {@code outbound}: every request is the "modrinth-lookup" call. */
    static HttpTransport liveTransport(Outbound outbound) {
        httpClientCreationsForTests.incrementAndGet();
        String call = OutboundCalls.MODRINTH_LOOKUP.name();
        return new HttpTransport() {
            @Override
            public String postJson(String url, String body) throws IOException, InterruptedException {
                return sendWithRetry(() -> outbound.post(call, URI.create(url),
                        body.getBytes(StandardCharsets.UTF_8),
                        Map.of("Accept", "application/json", "User-Agent", USER_AGENT,
                                "Content-Type", "application/json")));
            }

            @Override
            public String getJson(String url) throws IOException, InterruptedException {
                return sendWithRetry(() -> outbound.get(call, URI.create(url),
                        Map.of("Accept", "application/json", "User-Agent", USER_AGENT)));
            }
        };
    }

    @FunctionalInterface
    private interface Send {
        HttpResponse<byte[]> send() throws IOException;
    }

    private static String sendWithRetry(Send request) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = request.send();
        if (response.statusCode() == 429) {
            long waitSec = parseRetryAfterSeconds(response);
            Thread.sleep(Math.min(60_000L, Math.max(1000L, waitSec * 1000L)));
            response = request.send();
            if (response.statusCode() == 429) {
                throw new RateLimitExceeded(parseRetryAfterSeconds(response));
            }
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Modrinth HTTP " + response.statusCode());
        }
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static long parseRetryAfterSeconds(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After")
                .map(v -> {
                    try {
                        return Long.parseLong(v.trim());
                    } catch (NumberFormatException e) {
                        return 5L;
                    }
                })
                .orElse(5L);
    }

    /** Thrown when Modrinth returns 429 after one Retry-After wait. */
    static final class RateLimitExceeded extends IOException {
        RateLimitExceeded(long retryAfterSeconds) {
            super("Modrinth rate limited; retry after " + retryAfterSeconds + "s");
        }
    }

    private static void throttle(int rateLimit) throws InterruptedException {
        int rps = Math.max(1, rateLimit);
        Thread.sleep(Math.max(0, 1000L / rps));
    }

    private static String encodeIds(JsonArray ids) {
        return URLEncoder.encode(ids.toString(), StandardCharsets.UTF_8);
    }

    /**
     * The jar version a cache stamp compares by: the part before {@code +}, so every {@code +dev.<sha>} build of one
     * version shares the cache. Null when the version is unknown.
     */
    static String cacheVersion(String jarVersion) {
        if (jarVersion == null || jarVersion.isBlank()) {
            return null;
        }
        int plus = jarVersion.indexOf('+');
        String base = (plus >= 0 ? jarVersion.substring(0, plus) : jarVersion).trim();
        return base.isEmpty() ? null : base;
    }

    /**
     * Reads the cache. When {@code jarVersion} is known and differs from the version that wrote the cache (or the
     * cache carries no stamp, as every cache before beta.5 does), every entry counts as stale, so the next scan asks
     * Modrinth again once. An unknown version keeps the cache.
     */
    static Map<String, SideInfo> loadCache(Path cacheFile, String jarVersion) {
        Map<String, SideInfo> map = new LinkedHashMap<>();
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return map;
        }
        try {
            String raw = Files.readString(cacheFile);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            if (!root.has("entries") || !root.get("entries").isJsonObject()) {
                return map;
            }
            String current = cacheVersion(jarVersion);
            if (current != null && !current.equals(cacheVersion(Json.str(root, "jar_version", null)))) {
                return map;
            }
            Instant now = Instant.now();
            JsonObject entries = root.getAsJsonObject("entries");
            for (String hash : entries.keySet()) {
                JsonObject e = entries.getAsJsonObject(hash);
                Instant fetchedAt = Instant.parse(strOr(e, "fetched_at", Instant.EPOCH.toString()));
                boolean miss = e.has("miss") && e.get("miss").getAsBoolean();
                long age = now.getEpochSecond() - fetchedAt.getEpochSecond();
                if (miss && age > MISS_RETRY_SECONDS) {
                    continue;
                }
                if (!miss && age > HIT_TTL_SECONDS) {
                    continue;
                }
                boolean outdated = e.has("outdated") && e.get("outdated").getAsBoolean();
                List<VersionDependency> deps = List.of();
                if (e.has("compatible_dependencies") && e.get("compatible_dependencies").isJsonArray()) {
                    JsonObject fakeVersion = new JsonObject();
                    fakeVersion.add("dependencies", e.get("compatible_dependencies"));
                    deps = parseVersionDependencies(fakeVersion);
                }
                List<String> categories = List.of();
                if (e.has("categories") && e.get("categories").isJsonArray()) {
                    categories = parseCategories(e);
                }
                SideInfo info = new SideInfo(
                        Json.str(e, "project_id", null),
                        Json.str(e, "slug", null),
                        strOr(e, "client_side", "unknown"),
                        strOr(e, "server_side", "unknown"),
                        Json.str(e, "title", null),
                        miss,
                        Json.str(e, "version_id", null),
                        Json.str(e, "version_number", null),
                        outdated,
                        Json.str(e, "compatible_version_id", null),
                        Json.str(e, "compatible_version_number", null),
                        Json.str(e, "compatible_url", null),
                        Json.str(e, "wiki_url", null),
                        Json.str(e, "source_url", null),
                        Json.str(e, "issues_url", null),
                        Json.str(e, "discord_url", null),
                        Json.str(e, "icon_url", null),
                        Json.str(e, "description", null),
                        categories,
                        deps,
                        Json.str(e, "compatible_changelog", null),
                        fetchedAt,
                        Json.str(e, "dependency_state", null));
                info = info.withBody(truncateBody(Json.str(e, "body", null)))
                        .withMatch(Json.str(e, "match", null));
                map.put(hash, info);
            }
        } catch (Exception ignored) {
            return new LinkedHashMap<>();
        }
        return map;
    }

    /** Persist cache map to disk (used after compatible-update enrichment). */
    public static void persistCache(Path cacheFile, Map<String, SideInfo> cache) {
        saveCache(cacheFile, cache, null);
    }

    /** Persist the cache stamped with the jar version that wrote it; an unknown version keeps the stored stamp. */
    public static void persistCache(Path cacheFile, Map<String, SideInfo> cache, String jarVersion) {
        saveCache(cacheFile, cache, jarVersion);
    }

    private static String storedCacheVersion(Path cacheFile) {
        try {
            if (cacheFile != null && Files.isRegularFile(cacheFile)) {
                return cacheVersion(Json.str(JsonParser.parseString(Files.readString(cacheFile)).getAsJsonObject(),
                        "jar_version", null));
            }
        } catch (Exception ignored) {
            // an unreadable cache has no stamp
        }
        return null;
    }

    private static void saveCache(Path cacheFile, Map<String, SideInfo> cache, String jarVersion) {
        if (cacheFile == null) {
            return;
        }
        try {
            String stamp = cacheVersion(jarVersion);
            if (stamp == null) {
                stamp = storedCacheVersion(cacheFile);
            }
            Files.createDirectories(cacheFile.getParent());
            List<Map.Entry<String, SideInfo>> entries = new ArrayList<>(cache.entrySet());
            entries.sort(Comparator.comparing(e -> e.getValue().fetchedAtOrEpoch()));
            while (entries.size() > MAX_CACHE_ENTRIES) {
                Map.Entry<String, SideInfo> oldest = entries.remove(0);
                cache.remove(oldest.getKey());
            }
            JsonObject root = new JsonObject();
            root.addProperty("schema", SCHEMA);
            if (stamp != null) {
                root.addProperty("jar_version", stamp);
            }
            JsonObject entriesObj = new JsonObject();
            for (Map.Entry<String, SideInfo> e : cache.entrySet()) {
                SideInfo info = e.getValue();
                JsonObject row = new JsonObject();
                if (info.projectId() != null) {
                    row.addProperty("project_id", info.projectId());
                }
                if (info.slug() != null) {
                    row.addProperty("slug", info.slug());
                }
                row.addProperty("client_side", info.clientSide() != null ? info.clientSide() : "unknown");
                row.addProperty("server_side", info.serverSide() != null ? info.serverSide() : "unknown");
                if (info.title() != null) {
                    row.addProperty("title", info.title());
                }
                if (info.versionId() != null) {
                    row.addProperty("version_id", info.versionId());
                }
                if (info.versionNumber() != null) {
                    row.addProperty("version_number", info.versionNumber());
                }
                row.addProperty("outdated", info.outdated());
                if (info.compatibleVersionId() != null) {
                    row.addProperty("compatible_version_id", info.compatibleVersionId());
                }
                if (info.compatibleVersionNumber() != null) {
                    row.addProperty("compatible_version_number", info.compatibleVersionNumber());
                }
                if (info.compatibleUrl() != null) {
                    row.addProperty("compatible_url", info.compatibleUrl());
                }
                if (info.compatibleChangelog() != null) {
                    row.addProperty("compatible_changelog", info.compatibleChangelog());
                }
                if (info.wikiUrl() != null) {
                    row.addProperty("wiki_url", info.wikiUrl());
                }
                if (info.sourceUrl() != null) {
                    row.addProperty("source_url", info.sourceUrl());
                }
                if (info.issuesUrl() != null) {
                    row.addProperty("issues_url", info.issuesUrl());
                }
                if (info.discordUrl() != null) {
                    row.addProperty("discord_url", info.discordUrl());
                }
                if (info.iconUrl() != null) {
                    row.addProperty("icon_url", info.iconUrl());
                }
                if (info.description() != null) {
                    row.addProperty("description", info.description());
                }
                if (info.body() != null) {
                    row.addProperty("body", info.body());
                }
                if (info.categories() != null && !info.categories().isEmpty()) {
                    JsonArray cats = new JsonArray();
                    for (String c : info.categories()) {
                        cats.add(c);
                    }
                    row.add("categories", cats);
                }
                if (info.compatibleDependencies() != null && !info.compatibleDependencies().isEmpty()) {
                    JsonArray deps = new JsonArray();
                    for (VersionDependency d : info.compatibleDependencies()) {
                        JsonObject dep = new JsonObject();
                        if (d.projectId() != null) {
                            dep.addProperty("project_id", d.projectId());
                        }
                        if (d.versionId() != null) {
                            dep.addProperty("version_id", d.versionId());
                        }
                        if (d.dependencyType() != null) {
                            dep.addProperty("dependency_type", d.dependencyType());
                        }
                        if (d.title() != null) {
                            dep.addProperty("title", d.title());
                        }
                        if (d.slug() != null) {
                            dep.addProperty("slug", d.slug());
                        }
                        if (d.versionNumber() != null) {
                            dep.addProperty("version_number", d.versionNumber());
                        }
                        deps.add(dep);
                    }
                    row.add("compatible_dependencies", deps);
                }
                if (info.dependencyState() != null) {
                    row.addProperty("dependency_state", info.dependencyState());
                }
                if (info.matchedById()) {
                    row.addProperty("match", SideInfo.MATCH_ID);
                } else if (SideInfo.MATCH_NAME.equals(info.match())) {
                    row.addProperty("match", SideInfo.MATCH_NAME);
                }
                row.addProperty("miss", info.miss());
                row.addProperty("fetched_at", info.fetchedAtOrEpoch().toString());
                entriesObj.add(e.getKey(), row);
            }
            root.add("entries", entriesObj);
            try {
                if (Files.isRegularFile(cacheFile)) {
                    JsonObject old = JsonParser.parseString(Files.readString(cacheFile)).getAsJsonObject();
                    if (old.has("by_mod") && old.get("by_mod").isJsonObject()) {
                        root.add("by_mod", old.get("by_mod"));
                    }
                }
            } catch (Exception ignored) {
                // an unreadable old file has no index to keep
            }
            SafeFiles.writeString(cacheFile, root.toString(), Durability.NO_SYNC);
        } catch (Exception ignored) {
            // best effort
        }
    }

    private static String strOr(JsonObject o, String key, String def) {
        String v = Json.str(o, key, null);
        return v != null ? v : def;
    }
}
