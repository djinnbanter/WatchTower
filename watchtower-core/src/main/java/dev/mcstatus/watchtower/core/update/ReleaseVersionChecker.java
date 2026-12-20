package dev.mcstatus.watchtower.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks GitHub Releases for a newer Watchtower NeoForge 1.21.x artifact.
 */
public final class ReleaseVersionChecker {

    private static final Pattern TAG_VERSION = Pattern.compile("v?(\\d+(?:\\.\\d+)*[a-z]?(?:-[0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*)?)");
    private static final Pattern NEOFORGE_JAR = Pattern.compile(
            "watchtower-neoforge-(\\d+(?:\\.\\d+)*[a-z]?)\\+mc1\\.21\\.jar",
            Pattern.CASE_INSENSITIVE);
    private static final String GITHUB_RELEASES =
            "https://api.github.com/repos/djinnbanter/WatchTower/releases?per_page=10";
    private static final String MODRINTH_PROJECT = "https://modrinth.com/mod/watchtower";

    private static volatile JsonObject cached;
    private static volatile Instant cachedAt;
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final Duration FAILURE_TTL = Duration.ofMinutes(10);
    private static volatile String failedError;
    private static volatile Instant failedAt;
    private static final Object LOOKUP_LOCK = new Object();
    private static volatile Fetcher fetcher = () -> fetchLatestRelease(Internet.outbound());

    private ReleaseVersionChecker() {
    }

    public static JsonObject check(String currentVersion, boolean enabled) {
        JsonObject out = new JsonObject();
        out.addProperty("enabled", enabled);
        out.addProperty("current", currentVersion != null ? currentVersion : "unknown");
        out.addProperty("modrinth_url", MODRINTH_PROJECT);
        if (!enabled) {
            out.addProperty("update_available", false);
            return out;
        }
        JsonObject hit = cachedAnswer(out);
        if (hit != null) {
            return hit;
        }
        // One lookup at a time: on a cold start with no network, every tab's first poll would otherwise wait
        // on its own timeout. The others wait for the first and then read what it stored.
        synchronized (LOOKUP_LOCK) {
            hit = cachedAnswer(out);
            return hit != null ? hit : lookup(out, currentVersion);
        }
    }

    /** The reusable answer (a fresh success or a recent failure), or null when a lookup is due. */
    private static JsonObject cachedAnswer(JsonObject out) {
        if (cached != null && cachedAt != null && Instant.now().isBefore(cachedAt.plus(CACHE_TTL))) {
            return cached.deepCopy();
        }
        // A failed lookup is not retried on every poll, because the failure window is 10 minutes and a
        // success is reused for 24 hours.
        String recentError = failedError;
        Instant recentAt = failedAt;
        if (recentError != null && recentAt != null && Instant.now().isBefore(recentAt.plus(FAILURE_TTL))) {
            out.addProperty("update_available", false);
            out.addProperty("error", recentError);
            return out;
        }
        return null;
    }

    private static JsonObject lookup(JsonObject out, String currentVersion) {
        try {
            JsonObject latest = fetcher.fetch();
            if (latest == null) {
                failedError = "no_release";
                failedAt = Instant.now();
                out.addProperty("update_available", false);
                out.addProperty("error", "no_release");
                return out;
            }
            String latestVersion = latest.get("version").getAsString();
            boolean newer = compareWatchtowerVersions(latestVersion, currentVersion) > 0;
            out.addProperty("update_available", newer);
            out.addProperty("latest_version", latestVersion);
            out.addProperty("published_at", latest.get("published_at").getAsString());
            out.add("urls", latest.getAsJsonObject("urls"));
            cached = out.deepCopy();
            cachedAt = Instant.now();
            return out;
        } catch (OutboundRefused e) {
            String error = Internet.plainReason(e);
            if (e.reason() != OutboundRefused.Reason.OFF) {
                // Any refusal except "turned off" backs off like other errors, so each poll does not retry it.
                failedError = error;
                failedAt = Instant.now();
            }
            // "Turned off" is not remembered, so turning the switch on takes effect on the next poll.
            out.addProperty("update_available", false);
            out.addProperty("error", error);
            return out;
        } catch (Exception e) {
            String error = e.getMessage() != null ? e.getMessage() : "check_failed";
            failedError = error;
            failedAt = Instant.now();
            out.addProperty("update_available", false);
            out.addProperty("error", error);
            return out;
        }
    }

    /** Orders by {@link VersionCompare}: a pre-release is older than its release. Unknown reads as equal. */
    static int compareWatchtowerVersions(String a, String b) {
        if (a == null || b == null) {
            return 0;
        }
        return switch (VersionCompare.compare(normalizeVersion(a), normalizeVersion(b))) {
            case LESS -> -1;
            case GREATER -> 1;
            case EQUAL, INCOMPARABLE -> 0;
        };
    }

    private static String normalizeVersion(String v) {
        Matcher m = TAG_VERSION.matcher(v);
        return m.find() ? m.group(1) : v;
    }

    /** The newest release, read through {@code outbound} as the "update-check" call. */
    static JsonObject fetchLatestRelease(Outbound outbound) throws IOException {
        HttpResponse<byte[]> response = outbound.get(OutboundCalls.UPDATE_CHECK.name(), URI.create(GITHUB_RELEASES),
                Map.of("Accept", "application/vnd.github+json", "User-Agent", "Watchtower-UpdateChecker"));
        if (response.statusCode() != 200) {
            throw new IOException("GitHub API HTTP " + response.statusCode());
        }
        JsonArray releases = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonArray();
        for (JsonElement el : releases) {
            JsonObject release = el.getAsJsonObject();
            if (release.has("draft") && release.get("draft").getAsBoolean()) {
                continue;
            }
            JsonObject parsed = parseRelease(release);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private static JsonObject parseRelease(JsonObject release) {
        JsonArray assets = release.getAsJsonArray("assets");
        if (assets == null) {
            return null;
        }
        for (JsonElement el : assets) {
            JsonObject asset = el.getAsJsonObject();
            String name = asset.get("name").getAsString();
            Matcher m = NEOFORGE_JAR.matcher(name);
            if (!m.find()) {
                continue;
            }
            JsonObject out = new JsonObject();
            out.addProperty("version", m.group(1));
            out.addProperty("published_at", release.get("published_at").getAsString());
            JsonObject urls = new JsonObject();
            urls.addProperty("github", asset.get("browser_download_url").getAsString());
            urls.addProperty("release_page", release.get("html_url").getAsString());
            urls.addProperty("modrinth", MODRINTH_PROJECT);
            out.add("urls", urls);
            return out;
        }
        return null;
    }

    /** Test hook — inject cached response without network. */
    public static void resetCacheForTests() {
        cached = null;
        cachedAt = null;
        failedError = null;
        failedAt = null;
        fetcher = () -> fetchLatestRelease(Internet.outbound());
    }

    interface Fetcher {
        JsonObject fetch() throws Exception;
    }

    static void setFetcherForTests(Fetcher f) {
        fetcher = f;
    }

    public static void seedCacheForTests(JsonObject value) {
        cached = value.deepCopy();
        cachedAt = Instant.now();
    }
}
