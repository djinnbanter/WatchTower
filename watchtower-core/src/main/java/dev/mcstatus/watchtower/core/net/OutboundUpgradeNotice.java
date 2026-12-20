package dev.mcstatus.watchtower.core.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * R52 T7a (D-87): three calls used to be on and are now off ({@code UPDATE_CHECK}, and {@code MOD_MUTATE_ENABLED}
 * which covers the mod download and the version lookup before a mod change). A server that never set one of those
 * keys silently moves from on to off, so it is told once: one log line at boot and one notice on the Overview.
 *
 * <p>The flag lives in the state document, so it works on both storage engines. The first boot after the upgrade
 * writes it, whatever it finds, so no later boot says anything. A fresh install (the conf file was created this
 * boot) has nothing to say and only writes the flag.
 */
public final class OutboundUpgradeNotice {

    /** The state document key. {@code pending} is true until the Overview notice is dismissed. */
    public static final String STATE_KEY = "outbound_defaults_notice";

    /** The update check. */
    public static final String CALL_UPDATE_CHECK = "update_check";
    /** Mod downloads, and the version lookup before a mod change. */
    public static final String CALL_MOD_DOWNLOADS = "mod_downloads";

    private OutboundUpgradeNotice() {
    }

    /**
     * The boot step. Returns the calls to name in the boot log line, empty when there is nothing to say. Never
     * says anything twice: once the flag is in the state document, it returns empty.
     */
    public static List<String> onBoot(Path statePath, WatchtowerConf conf, boolean freshInstall) throws IOException {
        List<String> said = new ArrayList<>();
        StateManager.batch(statePath, e -> {
            said.clear();
            JsonObject state = e.document();
            if (state.has(STATE_KEY)) {
                return;
            }
            List<String> calls = new ArrayList<>();
            if (!freshInstall) {
                if (isUnset(conf, ConfKeys.UPDATE_CHECK.name())) {
                    calls.add(CALL_UPDATE_CHECK);
                }
                if (isUnset(conf, ConfKeys.MOD_MUTATE_ENABLED.name())) {
                    calls.add(CALL_MOD_DOWNLOADS);
                }
            }
            JsonObject flag = new JsonObject();
            flag.addProperty("pending", !calls.isEmpty());
            flag.addProperty("noted_at", Instant.now().toString());
            JsonArray names = new JsonArray();
            calls.forEach(names::add);
            flag.add("calls", names);
            state.add(STATE_KEY, flag);
            said.addAll(calls);
        });
        return List.copyOf(said);
    }

    /** A key that is missing or blank counts as unset: the switch reads blank the same way as missing. */
    private static boolean isUnset(WatchtowerConf conf, String key) {
        return conf.raw(key).filter(v -> !v.isBlank()).isEmpty();
    }

    /** The calls the Overview notice still names, empty when it was dismissed or never raised. */
    public static List<String> pending(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (!state.has(STATE_KEY) || !state.get(STATE_KEY).isJsonObject()) {
            return List.of();
        }
        JsonObject flag = state.getAsJsonObject(STATE_KEY);
        if (!flag.has("pending") || !flag.get("pending").getAsBoolean()
                || !flag.has("calls") || !flag.get("calls").isJsonArray()) {
            return List.of();
        }
        List<String> calls = new ArrayList<>();
        for (JsonElement e : flag.getAsJsonArray("calls")) {
            calls.add(e.getAsString());
        }
        return List.copyOf(calls);
    }

    /** The Overview notice was dismissed: it is not raised again. */
    public static void markShown(Path statePath) throws IOException {
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (!state.has(STATE_KEY) || !state.get(STATE_KEY).isJsonObject()) {
                e.skipWrite();
                return;
            }
            state.getAsJsonObject(STATE_KEY).addProperty("pending", false);
        });
    }

    /** The boot log line. */
    public static String logLine(List<String> calls) {
        return RulebookText.say("text.outbound.upgrade_log", RulebookText.values("calls", phrase(calls)));
    }

    public static String title() {
        return RulebookText.say("text.outbound.upgrade_notice_title", RulebookText.values());
    }

    /** The Overview notice body. */
    public static String body(List<String> calls) {
        return RulebookText.say("text.outbound.upgrade_notice_body", RulebookText.values("calls", phrase(calls)));
    }

    /** The calls in plain words, joined with "and". */
    static String phrase(List<String> calls) {
        List<String> words = new ArrayList<>();
        for (String call : calls) {
            words.add(CALL_UPDATE_CHECK.equals(call)
                    ? RulebookText.say("text.outbound.upgrade_call_update_check", RulebookText.values())
                    : RulebookText.say("text.outbound.upgrade_call_mod_downloads", RulebookText.values()));
        }
        return String.join(RulebookText.say("text.outbound.upgrade_and", RulebookText.values()), words);
    }
}
