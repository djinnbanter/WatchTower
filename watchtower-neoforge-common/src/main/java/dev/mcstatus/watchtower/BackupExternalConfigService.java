package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Persists external backup tracking settings in watchtower.conf.
 */
public final class BackupExternalConfigService {

    public static final String KEY_MARKER = ConfKeys.BACKUP_EXTERNAL_MARKER.name();
    public static final String KEY_WEBHOOK_TOKEN = ConfKeys.BACKUP_WEBHOOK_TOKEN.name();
    public static final String KEY_SUPPRESS_LOCAL_MISSING = ConfKeys.BACKUP_SUPPRESS_LOCAL_MISSING.name();
    public static final String KEY_TRACKING_ENABLED = ConfKeys.BACKUP_TRACKING_ENABLED.name();

    public static final String MODE_OFF = "off";
    public static final String MODE_WEBHOOK = "webhook";
    public static final String MODE_MARKER = "marker";
    public static final String MODE_BOTH = "both";

    private static final SecureRandom RANDOM = new SecureRandom();

    private BackupExternalConfigService() {
    }

    public record ApplyResult(String generatedToken) {
        public boolean hasGeneratedToken() {
            return generatedToken != null && !generatedToken.isBlank();
        }
    }

    public static String deriveTrackingMode(ReportConfig config) {
        if (config == null) {
            return MODE_OFF;
        }
        boolean webhook = config.backupWebhookToken() != null && !config.backupWebhookToken().isBlank();
        boolean marker = config.backupExternalMarker() != null && !config.backupExternalMarker().isBlank();
        if (!webhook && !marker) {
            return MODE_OFF;
        }
        if (webhook && marker) {
            return MODE_BOTH;
        }
        if (webhook) {
            return MODE_WEBHOOK;
        }
        return MODE_MARKER;
    }

    public static String generateWebhookToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Applies the request as one conf update, so a refused or failed request leaves the file as it was. */
    public static ApplyResult apply(Path conf, JsonObject json) throws IOException {
        if (json.has("backupExternalMarker") && !json.get("backupExternalMarker").isJsonNull()) {
            String marker = json.get("backupExternalMarker").getAsString();
            if (marker.indexOf('\n') >= 0 || marker.indexOf('\r') >= 0) {
                throw new WatchtowerConfWriter.ConfValueRefused("value has a line break");
            }
        }
        String[] generated = new String[1];
        WatchtowerConfStore.forConfFile(conf).update(text -> {
            generated[0] = null;
            return applyTo(text, json, generated);
        });
        return new ApplyResult(generated[0]);
    }

    private static String applyTo(String text, JsonObject requested, String[] generated) {
        JsonObject json = requested;

        if (json.has("trackingEnabled") && !json.get("trackingEnabled").isJsonNull()) {
            boolean enabled = json.get("trackingEnabled").getAsBoolean();
            text = set(text, KEY_TRACKING_ENABLED, enabled ? "true" : "false");
            if (!enabled) {
                // Silence panel/cloud listening; leave BACKUP_DIRS untouched for easy re-enable.
                json = json.deepCopy();
                json.addProperty("trackingMode", MODE_OFF);
            }
        }

        if (json.has("trackingMode") && !json.get("trackingMode").isJsonNull()) {
            String mode = json.get("trackingMode").getAsString().trim().toLowerCase(Locale.ROOT);
            switch (mode) {
                case MODE_OFF -> {
                    text = set(text, KEY_MARKER, "");
                    text = set(text, KEY_WEBHOOK_TOKEN, "");
                }
                case MODE_WEBHOOK -> {
                    text = set(text, KEY_MARKER, "");
                    text = applyWebhookToken(text, json, generated);
                }
                case MODE_MARKER -> {
                    text = set(text, KEY_WEBHOOK_TOKEN, "");
                    text = set(text, KEY_MARKER, resolveMarkerFromJson(json));
                }
                case MODE_BOTH -> {
                    text = set(text, KEY_MARKER, resolveMarkerFromJson(json));
                    text = applyWebhookToken(text, json, generated);
                }
                default -> throw new IllegalArgumentException("Invalid trackingMode: " + mode);
            }
            // Re-enabling any external mode implies tracking is on unless explicitly disabled above.
            if (!MODE_OFF.equals(mode)
                    && (!json.has("trackingEnabled") || json.get("trackingEnabled").isJsonNull())) {
                text = set(text, KEY_TRACKING_ENABLED, "true");
            }
        }

        if (json.has("backupExternalMarker") && !json.get("backupExternalMarker").isJsonNull()
                && (!json.has("trackingMode") || json.get("trackingMode").isJsonNull())) {
            text = set(text, KEY_MARKER, json.get("backupExternalMarker").getAsString().strip());
        }

        if (json.has("backupSuppressLocalMissing") && !json.get("backupSuppressLocalMissing").isJsonNull()) {
            boolean suppress = json.get("backupSuppressLocalMissing").getAsBoolean();
            text = set(text, KEY_SUPPRESS_LOCAL_MISSING, suppress ? "true" : "false");
        }

        if (json.has("generateWebhookToken") && !json.get("generateWebhookToken").isJsonNull()
                && json.get("generateWebhookToken").getAsBoolean()
                && (!json.has("trackingMode") || json.get("trackingMode").isJsonNull())) {
            generated[0] = generateWebhookToken();
            text = set(text, KEY_WEBHOOK_TOKEN, generated[0]);
        }

        if (json.has("clearWebhookToken") && !json.get("clearWebhookToken").isJsonNull()
                && json.get("clearWebhookToken").getAsBoolean()
                && (!json.has("trackingMode") || json.get("trackingMode").isJsonNull())) {
            text = set(text, KEY_WEBHOOK_TOKEN, "");
        }

        return text;
    }

    private static String set(String text, String key, String value) {
        return WatchtowerConfWriter.upsertLine(text, key, value);
    }

    private static String applyWebhookToken(String text, JsonObject json, String[] generated) {
        if (json.has("clearWebhookToken") && !json.get("clearWebhookToken").isJsonNull()
                && json.get("clearWebhookToken").getAsBoolean()) {
            return set(text, KEY_WEBHOOK_TOKEN, "");
        }
        if (shouldGenerateToken(json, text)) {
            generated[0] = generateWebhookToken();
            return set(text, KEY_WEBHOOK_TOKEN, generated[0]);
        }
        return text;
    }

    private static boolean shouldGenerateToken(JsonObject json, String text) {
        if (json.has("generateWebhookToken") && !json.get("generateWebhookToken").isJsonNull()
                && json.get("generateWebhookToken").getAsBoolean()) {
            return true;
        }
        String existing = WatchtowerConf.parse(text).raw(KEY_WEBHOOK_TOKEN).orElse("");
        return existing.isBlank();
    }

    private static String resolveMarkerFromJson(JsonObject json) {
        if (json.has("backupExternalMarker") && !json.get("backupExternalMarker").isJsonNull()) {
            String marker = json.get("backupExternalMarker").getAsString().strip();
            if (!marker.isEmpty()) {
                return marker;
            }
        }
        return ExternalBackupDetector.DEFAULT_MARKER_REL;
    }
}
