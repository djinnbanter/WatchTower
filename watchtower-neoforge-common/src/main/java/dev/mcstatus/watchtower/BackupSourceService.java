package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceScheduler;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.SourceConfig;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * The cloud backup source as the Desk sees it: the answer for {@code GET /api/backups/sources}, and the conf writes
 * behind {@code PUT} and {@code DELETE}. The access key and the secret key are written to {@code watchtower.conf}
 * and never read back out: the answer says {@code has_secret} and nothing more.
 */
public final class BackupSourceService {

    public static final String ID = "s3";

    /** A value the owner may not set: not a host name. Thrown for a 400 answer, with the words ready. */
    public static final class Refused extends IllegalArgumentException {
        public Refused(String message) {
            super(message);
        }
    }

    private BackupSourceService() {
    }

    /** The whole answer. {@code results} comes from the state section. */
    public static JsonObject view(WatchtowerConf conf, Map<String, BackupSourceStore.Entry> results) {
        SourceConfig c = BackupSourceScheduler.s3Config(conf);
        JsonObject out = new JsonObject();
        out.addProperty("check_enabled", conf.bool(ConfKeys.BACKUP_CLOUD_CHECK_ENABLED));
        JsonArray list = new JsonArray();
        JsonObject s = new JsonObject();
        s.addProperty("id", c.id());
        s.addProperty("provider", c.provider());
        s.addProperty("label", c.label());
        s.addProperty("enabled", c.enabled());
        s.addProperty("endpoint", c.endpoint());
        s.addProperty("region", c.region());
        s.addProperty("bucket", c.bucket());
        s.addProperty("prefix", c.prefix());
        s.addProperty("has_secret", !c.accessKey().isBlank() && !c.secretKey().isBlank());
        BackupSourceStore.Entry entry = results.get(c.id());
        if (entry != null) {
            s.add("last", resultJson(entry.last()));
            JsonArray history = new JsonArray();
            for (SourceResult r : entry.history()) {
                history.add(resultJson(r));
            }
            s.add("history", history);
        }
        list.add(s);
        out.add("sources", list);
        return out;
    }

    /** One result as the Desk reads it: the error code becomes a sentence from the rulebook text. */
    public static JsonObject resultJson(SourceResult r) {
        JsonObject o = r.toJson();
        String code = o.has("error_code") ? o.remove("error_code").getAsString() : null;
        if (code != null) {
            o.addProperty("error", errorText(code));
        }
        return o;
    }

    static String errorText(String code) {
        return switch (code) {
            case "not_set_up" -> RulebookText.template("text.outbound.cloud_error_not_set_up");
            case "refused_keys" -> RulebookText.template("text.outbound.cloud_error_refused_keys");
            case "not_found" -> RulebookText.template("text.outbound.cloud_error_not_found");
            case "service_error" -> RulebookText.template("text.outbound.cloud_error_service");
            case "unreachable" -> RulebookText.template("text.outbound.cloud_error_unreachable");
            case "timed_out" -> RulebookText.template("text.outbound.cloud_error_timed_out");
            case "too_large" -> RulebookText.template("text.outbound.cloud_error_too_large");
            case "too_many" -> RulebookText.template("text.outbound.cloud_error_too_many");
            case "bad_answer" -> RulebookText.template("text.outbound.cloud_error_bad_answer");
            case "off" -> RulebookText.template("text.outbound.cloud_error_off");
            default -> RulebookText.template("text.outbound.cloud_error_service");
        };
    }

    /**
     * Applies a PUT body to watchtower.conf in one write. A field that is absent or null is left as it is. A string
     * for {@code access_key} or {@code secret_key} replaces the stored one; blank clears it.
     *
     * @throws Refused when the endpoint is not a plain host name
     */
    public static void apply(Path conf, JsonObject body) throws IOException {
        Map<ConfKey, String> changes = new java.util.LinkedHashMap<>();
        JsonElement enabled = body.get("enabled");
        if (enabled != null && !enabled.isJsonNull()) {
            if (!enabled.isJsonPrimitive() || !enabled.getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException("enabled must be true or false.");
            }
            changes.put(ConfKeys.BACKUP_S3_ENABLED, String.valueOf(enabled.getAsBoolean()));
        }
        if (flag(body, "endpoint")) {
            String endpoint = body.get("endpoint").getAsString().strip();
            if (!endpoint.isEmpty() && !endpoint.matches("[A-Za-z0-9.-]+(:[0-9]{1,5})?")) {
                throw new Refused(RulebookText.template("text.outbound.cloud_bad_endpoint"));
            }
            if (endpoint.endsWith(":443")) {
                // https already means port 443, and a signed Host header with it may not match what is sent.
                endpoint = endpoint.substring(0, endpoint.length() - 4);
            }
            if (!endpoint.isEmpty() && !allowedHost(endpoint)) {
                throw new Refused(RulebookText.template("text.outbound.cloud_bad_endpoint"));
            }
            changes.put(ConfKeys.BACKUP_S3_ENDPOINT, endpoint);
        }
        put(body, "region", ConfKeys.BACKUP_S3_REGION, changes);
        put(body, "bucket", ConfKeys.BACKUP_S3_BUCKET, changes);
        put(body, "prefix", ConfKeys.BACKUP_S3_PREFIX, changes);
        put(body, "access_key", ConfKeys.BACKUP_S3_ACCESS_KEY, changes);
        put(body, "secret_key", ConfKeys.BACKUP_S3_SECRET_KEY, changes);
        if (changes.isEmpty()) {
            return;
        }
        WatchtowerConfStore.forConfFile(conf).write(changes);
    }

    /**
     * Refuses addresses that point back at this machine or at link-local space: localhost, 127/8, 169.254/16, 0/8,
     * a number that is not four plain octets, and port 0 or above 65535. LAN ranges stay allowed on purpose, for
     * storage the owner hosts at home.
     */
    static boolean allowedHost(String endpoint) {
        String host = endpoint;
        int colon = endpoint.indexOf(':');
        if (colon >= 0) {
            host = endpoint.substring(0, colon);
            int port = Integer.parseInt(endpoint.substring(colon + 1));
            if (port < 1 || port > 65535) {
                return false;
            }
        }
        host = host.toLowerCase(java.util.Locale.ROOT);
        if (host.isEmpty() || host.equals("localhost") || host.endsWith(".localhost")) {
            return false;
        }
        if (host.matches("[0-9.]+")) {
            String[] parts = host.split("\\.", -1);
            if (parts.length != 4) {
                return false;
            }
            int[] o = new int[4];
            for (int i = 0; i < 4; i++) {
                if (!parts[i].matches("[0-9]{1,3}")) {
                    return false;
                }
                o[i] = Integer.parseInt(parts[i]);
                if (o[i] > 255) {
                    return false;
                }
            }
            return o[0] != 127 && o[0] != 0 && !(o[0] == 169 && o[1] == 254);
        }
        return true;
    }

    /** Takes the source out: its settings go back to blank and off, and its saved results are forgotten. */
    public static void remove(Path conf, Path statePath) throws IOException {
        Map<ConfKey, String> blank = new java.util.LinkedHashMap<>();
        blank.put(ConfKeys.BACKUP_S3_ENABLED, "false");
        blank.put(ConfKeys.BACKUP_S3_ENDPOINT, "");
        blank.put(ConfKeys.BACKUP_S3_REGION, "");
        blank.put(ConfKeys.BACKUP_S3_BUCKET, "");
        blank.put(ConfKeys.BACKUP_S3_PREFIX, "");
        blank.put(ConfKeys.BACKUP_S3_ACCESS_KEY, "");
        blank.put(ConfKeys.BACKUP_S3_SECRET_KEY, "");
        WatchtowerConfStore.forConfFile(conf).write(blank);
        new BackupSourceStore(statePath).forget(ID);
    }

    private static boolean flag(JsonObject body, String key) {
        JsonElement e = body.get(key);
        return e != null && !e.isJsonNull() && e.isJsonPrimitive();
    }

    private static void put(JsonObject body, String key, ConfKey conf, Map<ConfKey, String> changes) {
        if (flag(body, key)) {
            changes.put(conf, body.get(key).getAsString().strip());
        }
    }
}
