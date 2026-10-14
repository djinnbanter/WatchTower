package dev.mcstatus.watchtower.core.intel;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class IntelligencePackUpdate {

    public static final String URL_KEY = "INTEL_PACK_URL";
    public static final int MAX_BYTES = 262144;
    public static final String SKIP_MESSAGE =
            "No pack address is set. This server is using the pack that shipped with the mod.";
    public static final String FAIL_MESSAGE =
            "The pack check failed. The previous pack is still in use.";

    private static final Pattern KEY_VALUE = Pattern.compile("^([A-Z_][A-Z0-9_]*)=(.*)$");
    private static final long DUE_INTERVAL_MS = 86400000L;

    public interface BodySource {
        byte[] read(String url) throws IOException;
    }

    public record Display(
            boolean urlConfigured,
            String source,
            String updatedAt,
            List<IntelligencePackSchema.LoadResult> packs) {}

    public record AttemptResult(boolean skipped, boolean applied, String message, Display display) {}

    private IntelligencePackUpdate() {}

    public static AttemptResult attempt(Path serverDir, Instant now, BodySource source) {
        String url = readUrl(serverDir);
        if (url == null || url.isBlank()) {
            IntelligencePackCatalog.clearActive();
            return new AttemptResult(true, false, SKIP_MESSAGE, display(serverDir));
        }

        long nowMs = now.toEpochMilli();
        IntelligencePackStore.Status previous = IntelligencePackStore.readStatus(serverDir);
        try {
            IntelligencePackStore.writeStatus(
                    serverDir, new IntelligencePackStore.Status(nowMs, previous.lastSuccessMs()));
        } catch (IOException e) {
            return failed(serverDir);
        }

        byte[] body;
        try {
            body = source.read(url);
        } catch (Exception e) {
            return failed(serverDir);
        }
        if (body == null || body.length > MAX_BYTES) {
            return failed(serverDir);
        }

        String rawJson = new String(body, StandardCharsets.UTF_8);
        IntelligencePackSchema.LoadResult parsed;
        try {
            parsed = IntelligencePackSchema.parse(rawJson);
        } catch (Exception e) {
            return failed(serverDir);
        }

        String previousActiveRaw = readActiveRaw(serverDir);
        try {
            IntelligencePackStore.writeActive(serverDir, rawJson);
        } catch (IOException e) {
            return failed(serverDir);
        }
        try {
            IntelligencePackStore.writeStatus(
                    serverDir, new IntelligencePackStore.Status(nowMs, nowMs));
        } catch (IOException e) {
            syncAfterActiveWithoutStatus(serverDir, previousActiveRaw, parsed);
            if (previousActiveRaw != null && activeRawMatches(serverDir, previousActiveRaw)) {
                return failed(serverDir);
            }
            Display d = display(serverDir);
            return new AttemptResult(false, true, "Pack updated.", d);
        }
        IntelligencePackCatalog.install(parsed);
        Display d = display(serverDir);
        return new AttemptResult(false, true, "Pack updated.", d);
    }

    private static void syncAfterActiveWithoutStatus(
            Path serverDir, String previousActiveRaw, IntelligencePackSchema.LoadResult parsed) {
        if (previousActiveRaw != null) {
            try {
                IntelligencePackStore.writeActive(serverDir, previousActiveRaw);
                return;
            } catch (IOException ignored) {
                // fall through — keep new active on disk and align memory
            }
        }
        IntelligencePackCatalog.install(parsed);
    }

    private static boolean activeRawMatches(Path serverDir, String expectedRaw) {
        String onDisk = readActiveRaw(serverDir);
        return expectedRaw.equals(onDisk);
    }

    private static String readActiveRaw(Path serverDir) {
        Path path = WatchtowerFiles.intelActive(serverDir);
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static AttemptResult failed(Path serverDir) {
        return new AttemptResult(false, false, FAIL_MESSAGE, display(serverDir));
    }

    public static Display display(Path serverDir) {
        String url = readUrl(serverDir);
        boolean urlConfigured = url != null && !url.isBlank();
        if (!urlConfigured) {
            return new Display(false, "builtin", null, IntelligencePackCatalog.loadBuiltin());
        }
        IntelligencePackSchema.LoadResult active = IntelligencePackStore.readActive(serverDir);
        if (active == null) {
            return new Display(true, "builtin", null, IntelligencePackCatalog.loadBuiltin());
        }
        IntelligencePackStore.Status status = IntelligencePackStore.readStatus(serverDir);
        String updatedAt = null;
        if (status.lastSuccessMs() != null) {
            updatedAt = Instant.ofEpochMilli(status.lastSuccessMs()).toString();
        }
        return new Display(true, "downloaded", updatedAt, List.of(active));
    }

    public static boolean due(Path serverDir, Instant now) {
        IntelligencePackStore.Status status = IntelligencePackStore.readStatus(serverDir);
        Long lastAttempt = status.lastAttemptMs();
        if (lastAttempt == null) {
            return true;
        }
        return now.toEpochMilli() - lastAttempt >= DUE_INTERVAL_MS;
    }

    public static void loadInstalled(Path serverDir) {
        String url = readUrl(serverDir);
        if (url == null || url.isBlank()) {
            IntelligencePackCatalog.clearActive();
            return;
        }
        try {
            IntelligencePackSchema.LoadResult active = IntelligencePackStore.readActive(serverDir);
            if (active == null) {
                IntelligencePackCatalog.clearActive();
                return;
            }
            IntelligencePackCatalog.install(active);
        } catch (Exception e) {
            IntelligencePackCatalog.clearActive();
        }
    }

    private static String readUrl(Path serverDir) {
        Path conf = WatchtowerFiles.conf(serverDir);
        if (!Files.isRegularFile(conf)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(conf, StandardCharsets.UTF_8)) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                Matcher m = KEY_VALUE.matcher(line);
                if (m.matches() && URL_KEY.equals(m.group(1))) {
                    return m.group(2).strip();
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }
}
