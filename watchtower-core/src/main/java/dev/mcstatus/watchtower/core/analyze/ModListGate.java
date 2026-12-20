package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Early-return gate for mod-list–dependent crash rules (CA-17).
 *
 * <p>Connector detection: top-level mod ids {@code connector} / {@code connectormod},
 * plus nested ids on a mod entry when present ({@code nested_mod_ids}, {@code jar_in_jar},
 * or nested objects with an {@code id} field).
 */
public final class ModListGate {

    private final Set<String> modIds;
    private final Set<String> connectorIds;

    private ModListGate(Set<String> modIds, Set<String> connectorIds) {
        this.modIds = modIds;
        this.connectorIds = connectorIds;
    }

    /**
     * Gate over the built-in book's connector list. Exists only for {@code CrashClassifier}, which has no
     * resolver to pass; every other caller uses {@link #fromMods(JsonArray, LimitResolver)}.
     */
    public static ModListGate fromMods(JsonArray mods) {
        return build(mods, BuiltinConnectorIds.IDS);
    }

    public static ModListGate fromMods(JsonArray mods, LimitResolver limits) {
        return build(mods, connectorIds(limits));
    }

    /** Built-in connector ids, read once. Holds a plain list, never a resolver. */
    private static final class BuiltinConnectorIds {
        static final Set<String> IDS =
                connectorIds(LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /** Built-in client-only mod ids (list.mods.client_only), read once. For {@code CrashClassifier}, which has no resolver. */
    private static final String CLIENT_ONLY_KEY = "list.mods.client_only";

    private static final class BuiltinClientOnlyIds {
        static final Set<String> IDS = lowerSet(
                LimitResolver.bookOnly(RulebookService.builtinBook()).list(CLIENT_ONLY_KEY));
    }

    /** True when the built-in book lists this mod id as client-only (a rendering mod that never belongs on a server). */
    public static boolean isBuiltinClientOnly(String modId) {
        return modId != null && BuiltinClientOnlyIds.IDS.contains(modId.toLowerCase(Locale.ROOT));
    }

    private static Set<String> lowerSet(Iterable<String> items) {
        Set<String> ids = new HashSet<>();
        for (String id : items) {
            ids.add(id.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(ids);
    }

    private static Set<String> connectorIds(LimitResolver limits) {
        Set<String> ids = new HashSet<>();
        for (String id : limits.list("list.mods.connector")) {
            ids.add(id.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(ids);
    }

    private static ModListGate build(JsonArray mods, Set<String> connectorIds) {
        Set<String> ids = new HashSet<>();
        if (mods == null) {
            return new ModListGate(ids, connectorIds);
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null || id.isBlank()) {
                id = Json.str(mod, "mod_id", null);
            }
            if (id != null && !id.isBlank()) {
                ids.add(id.toLowerCase(Locale.ROOT));
            }
            collectNestedIds(mod, ids);
        }
        return new ModListGate(ids, connectorIds);
    }

    public static ModListGate empty() {
        return new ModListGate(Set.of(), Set.of());
    }

    /** True when the mod id is present in the list (case-insensitive). */
    public boolean requiresMod(String modId) {
        if (modId == null || modId.isBlank()) {
            return false;
        }
        return modIds.contains(modId.toLowerCase(Locale.ROOT));
    }

    /** True when the mod id is absent (inverse of {@link #requiresMod}). */
    public boolean forbidsMod(String modId) {
        return !requiresMod(modId);
    }

    /** True when none of the given mod ids are present. */
    public boolean missingAnyOf(String... modIdsWanted) {
        if (modIdsWanted == null || modIdsWanted.length == 0) {
            return true;
        }
        for (String id : modIdsWanted) {
            if (requiresMod(id)) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when Connector (Sinytra) is present as a top-level mod id
     * ({@code connector} / {@code connectormod}) or as a nested id on any mod entry.
     */
    public boolean hasConnector() {
        for (String id : connectorIds) {
            if (modIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    public Set<String> modIds() {
        return Collections.unmodifiableSet(modIds);
    }

    public boolean isEmpty() {
        return modIds.isEmpty();
    }

    private static void collectNestedIds(JsonObject mod, Set<String> ids) {
        if (mod.has("nested_mod_ids") && mod.get("nested_mod_ids").isJsonArray()) {
            for (JsonElement el : mod.getAsJsonArray("nested_mod_ids")) {
                if (el.isJsonPrimitive()) {
                    String nested = el.getAsString();
                    if (nested != null && !nested.isBlank()) {
                        ids.add(nested.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        if (mod.has("jar_in_jar") && mod.get("jar_in_jar").isJsonArray()) {
            for (JsonElement el : mod.getAsJsonArray("jar_in_jar")) {
                if (el.isJsonObject()) {
                    String nested = Json.str(el.getAsJsonObject(), "id", null);
                    if (nested == null) {
                        nested = Json.str(el.getAsJsonObject(), "mod_id", null);
                    }
                    if (nested != null && !nested.isBlank()) {
                        ids.add(nested.toLowerCase(Locale.ROOT));
                    }
                } else if (el.isJsonPrimitive()) {
                    String nested = el.getAsString();
                    if (nested != null && !nested.isBlank()) {
                        ids.add(nested.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        if (mod.has("nested") && mod.get("nested").isJsonArray()) {
            for (JsonElement el : mod.getAsJsonArray("nested")) {
                if (el.isJsonObject()) {
                    String nested = Json.str(el.getAsJsonObject(), "id", null);
                    if (nested != null && !nested.isBlank()) {
                        ids.add(nested.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
    }

}
