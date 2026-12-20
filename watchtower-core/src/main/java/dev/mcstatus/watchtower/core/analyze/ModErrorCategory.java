package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.LogLineCap;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Research-informed mod log error categories for NeoForge servers.
 */
public enum ModErrorCategory {
    RECIPE_MISSING_ITEM("recipe_missing_item", 3),
    RECIPE_COMPAT("recipe_compat", 2),
    RECIPE_FORMAT("recipe_format", 2),
    REGISTRY_MISSING("registry_missing", 2),
    LOOT_PARSE("loot_parse", 2),
    MOD_CORRUPT("mod_corrupt", 4),
    MOD_VERSION_MISMATCH("mod_version_mismatch", 4),
    MOD_LOAD_FAILED("mod_load_failed", 5),
    CLIENT_ON_SERVER("client_on_server", 0),
    ENGINE_PACKAGING("engine_packaging", 5),
    KUBEJS_SCRIPT("kubejs_script", 3),
    CREATE_CONTRAPTION("create_contraption", 3),
    AE2_GRID("ae2_grid", 3),
    MOD_MISSING_MIGRATION("mod_missing_migration", 3),
    SERVER_CONFIG_CORRUPT("server_config_corrupt", 4),
    LOGGER_ERROR("logger_error", 1);

    /** The client-only-on-server sentences, from the built-in text (ids text.dradvice.mod_client_*). */
    // text-ids: text.dradvice.mod_client_display
    public static final String CLIENT_ON_SERVER_DISPLAY = builtin("mod_client_display");
    public static final String CLIENT_ON_SERVER_WHAT = builtin("mod_client_what");
    public static final String CLIENT_ON_SERVER_WORRY = builtin("mod_client_worry");

    private static String builtin(String name) {
        return dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().text()
                .get("text.dradvice." + name);
    }

    private final String id;
    private final int severityRank;

    ModErrorCategory(String id, int severityRank) {
        this.id = id;
        this.severityRank = severityRank;
    }

    public String id() {
        return id;
    }

    public int severityRank() {
        return severityRank;
    }

    /**
     * The plain title of this kind for people, from the rulebook: "Broken loot tables", not "loot parse".
     */
    // text-ids: text.modlog.category.recipe_missing_item.title, text.modlog.category.recipe_compat.title, text.modlog.category.recipe_format.title, text.modlog.category.registry_missing.title, text.modlog.category.loot_parse.title, text.modlog.category.mod_corrupt.title, text.modlog.category.mod_version_mismatch.title, text.modlog.category.mod_load_failed.title, text.modlog.category.client_on_server.title, text.modlog.category.engine_packaging.title, text.modlog.category.kubejs_script.title, text.modlog.category.create_contraption.title, text.modlog.category.ae2_grid.title, text.modlog.category.mod_missing_migration.title, text.modlog.category.server_config_corrupt.title, text.modlog.category.logger_error.title
    public String title() {
        return dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.modlog.category." + id + ".title",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
    }

    public String briefLabel() {
        return switch (this) {
            case RECIPE_MISSING_ITEM -> "missing item";
            case RECIPE_COMPAT -> "recipe compat";
            case RECIPE_FORMAT -> "recipe format";
            case REGISTRY_MISSING -> "registry";
            case LOOT_PARSE -> "loot parse";
            case MOD_CORRUPT -> "missing file";
            case MOD_VERSION_MISMATCH -> "version mismatch";
            case MOD_LOAD_FAILED -> "load failed";
            case CLIENT_ON_SERVER -> "client-only class blocked";
            case ENGINE_PACKAGING -> "engine";
            case KUBEJS_SCRIPT -> "kubejs script";
            case CREATE_CONTRAPTION -> "create contraption";
            case AE2_GRID -> "ae2 grid";
            case MOD_MISSING_MIGRATION -> "missing migration";
            case SERVER_CONFIG_CORRUPT -> "server config corrupt";
            case LOGGER_ERROR -> "error";
        };
    }

    public record Hit(ModErrorCategory category, String primaryMod, String relatedMod, String recipeId) {
    }

    static boolean isErrorLine(String line) {
        return line.contains("[ERROR]") || line.contains("[FATAL]")
                || line.contains("/ERROR]") || line.contains("/FATAL]")
                || line.contains("/ERROR/") || line.contains("Exception");
    }

    public static boolean isCreateContraptionError(String line) {
        return line != null && ModErrorPatterns.active().found(CREATE_CONTRAPTION, 0, line);
    }

    public static Hit classify(String line) {
        return classify(line, null, null);
    }

    /**
     * Same, naming a logger's mod only when it is installed. With an installed set, a logger name goes through the
     * resolver and a name that is no installed mod puts the line under no mod. A null or empty set keeps the old
     * reading: the last logger segment is the mod id. A null resolver means the built-in one.
     */
    public static Hit classify(String line, Set<String> installed, ModResolver resolver) {
        Hit hit = classifyLine(line, installed, resolver);
        // A line of a known issue is told there. This is asked last, because few lines have a class and every item is read.
        if (hit == null || LogKnownIssues.active().takesLine(LogLineCap.cap(line))) {
            return null;
        }
        // The game and the loader are no mod, whatever place of the line the id was read from.
        return !isVanillaNamespace(hit.primaryMod()) ? hit
                : new Hit(hit.category(), "unknown", hit.relatedMod(), hit.recipeId());
    }

    private static Hit classifyLine(String line, Set<String> installed, ModResolver resolver) {
        if (line == null || line.isBlank()) {
            return null;
        }
        line = LogLineCap.cap(line);
        if (line.contains("dev.mcstatus.watchtower.core.report.ReportEngine")
                || line.contains("dev.mcstatus.watchtower.core.report.engine.ReportEngine")) {
            return new Hit(ENGINE_PACKAGING, "watchtower", null, null);
        }

        ModErrorPatterns p = ModErrorPatterns.active();

        // CA-04: SERVER NightConfig / FML config load failure (log line form)
        if (p.found(SERVER_CONFIG_CORRUPT, 0, line) && p.found(SERVER_CONFIG_CORRUPT, 1, line)) {
            Matcher serverToml = p.match(SERVER_CONFIG_CORRUPT, 2, line);
            String modId = serverToml != null
                    ? serverToml.group(1).replaceAll("[,.]+$", "").strip()
                    : namespaceFrom(p, line);
            return new Hit(SERVER_CONFIG_CORRUPT, modId != null ? modId : "unknown", null, null);
        }

        Matcher provided = p.match(MOD_CORRUPT, 0, line);
        if (provided != null && p.found(MOD_CORRUPT, 1, line)) {
            // A missing accesstransformer.cfg is a build made for another version of a parent mod, not a damaged jar.
            boolean accessTransformer = p.found(MOD_VERSION_MISMATCH, 0, line);
            return new Hit(accessTransformer ? MOD_VERSION_MISMATCH : MOD_CORRUPT, provided.group(1).strip(), null, null);
        }

        if (p.found(MOD_LOAD_FAILED, 0, line)) {
            Matcher mod = p.match(MOD_LOAD_FAILED, 1, line);
            String modId = mod != null ? mod.group(1).strip() : namespaceFrom(p, line);
            return new Hit(MOD_LOAD_FAILED, modId != null ? modId : "unknown", null, null);
        }

        Matcher recipe = p.match(RECIPE_FORMAT, 0, line);
        if (recipe != null) {
            String recipeId = recipe.group(1).strip();
            String owner = namespaceOf(recipeId);
            String related = integrationMod(recipeId, installed);
            ModErrorCategory cat = related != null ? RECIPE_COMPAT : RECIPE_FORMAT;
            if (p.found(RECIPE_MISSING_ITEM, 1, line) || p.found(RECIPE_MISSING_ITEM, 2, line)) {
                cat = RECIPE_MISSING_ITEM;
            }
            return new Hit(cat, owner, related, recipeId);
        }

        Matcher unknown = p.match(RECIPE_MISSING_ITEM, 0, line);
        if (unknown != null) {
            String itemId = unknown.group(1).strip();
            return new Hit(RECIPE_MISSING_ITEM, namespaceOf(itemId), null, itemId);
        }

        if (p.found(REGISTRY_MISSING, 0, line)) {
            String ns = namespaceFrom(p, line);
            return new Hit(REGISTRY_MISSING, ns != null ? ns : "unknown", null, null);
        }

        if (p.found(LOOT_PARSE, 0, line)) {
            String ns = lootTableOwner(p, line);
            return new Hit(LOOT_PARSE, ns != null ? ns : "unknown", null, null);
        }

        if (p.found(RECIPE_FORMAT, 1, line)) {
            Matcher ser = p.match(RECIPE_FORMAT, 2, line);
            String missing = ser != null && !isVanillaNamespace(ser.group(1)) ? ser.group(1) : (ser != null ? null : namespaceFrom(p, line));
            return new Hit(RECIPE_FORMAT, missing != null ? missing : "unknown", null, null);
        }

        if (p.found(CREATE_CONTRAPTION, 0, line)) {
            return new Hit(CREATE_CONTRAPTION, "create", null, null);
        }

        if (p.found(KUBEJS_SCRIPT, 0, line)) {
            return new Hit(KUBEJS_SCRIPT, "kubejs", null, null);
        }

        if (p.found(AE2_GRID, 0, line)) {
            return new Hit(AE2_GRID, "ae2", null, null);
        }

        if (p.found(MOD_MISSING_MIGRATION, 0, line)) {
            String ns = namespaceFrom(p, line);
            return new Hit(MOD_MISSING_MIGRATION, ns != null ? ns : "unknown", null, null);
        }

        // The second line of a dependency message ("Currently, X is ...") is part of the line above it, not an error.
        if (p.isDependencyContinuation(line) && !(p.found(MOD_LOAD_FAILED, 2, line) && p.found(MOD_LOAD_FAILED, 3, line))) {
            return null;
        }

        if (line.contains("[ERROR]") || line.contains("[FATAL]")
                || line.contains("/ERROR]") || line.contains("/FATAL]")) {
            // A mixin that failed to apply blames the mod that owns it. The mixin logger itself is not a mod.
            Matcher mixin = p.match(LOGGER_ERROR, 3, line);
            if (mixin != null) {
                // With an installed list, an owner that is not on it is not shown as a named mod.
                String owner = mixin.group(1);
                if (installed != null && !installed.isEmpty()) {
                    ModResolver r = resolver != null ? resolver : ModResolver.builtin();
                    owner = r.resolveWord(owner.toLowerCase(Locale.ROOT), installed);
                }
                return new Hit(LOGGER_ERROR, owner != null ? owner : "unknown", null, null);
            }
            if (p.found(LOGGER_ERROR, 4, line)) {
                return new Hit(LOGGER_ERROR, "unknown", null, null);
            }
            Matcher logMod = p.match(LOGGER_ERROR, 0, line);
            if (logMod != null) {
                String rawLogger = logMod.group(2).strip();
                String modId = resolveLoggerModId(rawLogger, installed, resolver);
                if (modId != null) {
                    return new Hit(LOGGER_ERROR, modId, null, null);
                }
            }
            // NeoForge style: [Server thread/ERROR] [modid/]:
            Matcher neo = p.match(LOGGER_ERROR, 1, line);
            if (neo != null) {
                String rawLogger = neo.group(1).strip();
                String modId = resolveLoggerModId(rawLogger, installed, resolver);
                if (modId != null && !isVanillaNamespace(modId)) {
                    return new Hit(LOGGER_ERROR, modId, null, null);
                }
            }
        }

        return null;
    }

    /**
     * Map a log bracket logger name to a mod id, or null when vanilla / ignore for mod peek.
     * Checks the full logger (e.g. {@code net.minecraft.world.item.ItemStack}) before truncating.
     */
    static String resolveLoggerModId(String rawLogger) {
        return resolveLoggerModId(rawLogger, null, null);
    }

    /**
     * Same, with the installed set. A dotted logger goes through the frame reader (its last segment is a class name,
     * never a mod); a plain word goes through the word reader. No match means no mod. Without a set it is the old tail.
     */
    static String resolveLoggerModId(String rawLogger, Set<String> installed, ModResolver resolver) {
        String tail = loggerTail(rawLogger);
        if (tail == null) {
            return null;
        }
        // A class of this name proves no mod by itself; with an installed set its package decides below.
        if (installed == null || installed.isEmpty()) {
            return ModErrorPatterns.active().isVanillaName(tail) ? null : tail;
        }
        ModResolver r = resolver != null ? resolver : ModResolver.builtin();
        String raw = rawLogger.strip();
        // A dotted logger goes through the frame reader; its class name is never a candidate, but its first segment
        // names the mod when it is an installed non-library id and nothing else fits.
        return raw.contains(".") ? r.resolveLoggerFrame(raw, installed) : r.resolveWord(tail, installed);
    }

    /**
     * True for a mod-log row that holds client-class lines only: the unnamed {@code client_noise} row, or a named row
     * whose every category is client_on_server. The sites that treat client noise as harmless share this test.
     */
    public static boolean isClientOnlyRow(com.google.gson.JsonObject row) {
        if (row == null) {
            return false;
        }
        com.google.gson.JsonElement id = row.get("mod_id");
        if (id != null && id.isJsonPrimitive() && "client_noise".equals(id.getAsString())) {
            return true;
        }
        com.google.gson.JsonElement cats = row.get("by_category");
        if (cats == null || !cats.isJsonObject() || cats.getAsJsonObject().size() == 0) {
            return false;
        }
        for (String key : cats.getAsJsonObject().keySet()) {
            if (!CLIENT_ON_SERVER.id().equals(key)) {
                return false;
            }
        }
        return true;
    }

    private static String loggerTail(String rawLogger) {
        if (rawLogger == null || rawLogger.isBlank()) {
            return null;
        }
        ModErrorPatterns p = ModErrorPatterns.active();
        String full = rawLogger.strip().toLowerCase(Locale.ROOT);
        if (p.isVanillaPrefix(full) || p.isVanillaName(full)) {
            return null;
        }
        String tail = full;
        if (tail.contains(".")) {
            tail = tail.substring(tail.lastIndexOf('.') + 1);
        }
        if (p.isVanillaTail(tail)) {
            return null;
        }
        if (p.isVanillaPrefix(tail)) {
            return null;
        }
        return tail;
    }

    private static String integrationMod(String recipeId, Set<String> installed) {
        if (recipeId == null) {
            return null;
        }
        String lower = recipeId.toLowerCase(Locale.ROOT);
        String[] parts = lower.substring(lower.indexOf(':') + 1).split("/");
        boolean folderWord = false;
        // The last part is the file name: a file called compat or integration is not a folder.
        for (int n = 1; n < parts.length - 1; n++) {
            folderWord |= isFolderWord(parts[n]);
        }
        if (!folderWord) {
            return null;
        }
        // The mod is the folder under the root (recipes/<mod>/...). A folder word there is not a mod: skip it and
        // take the next folder. The last part is the file name, never a mod.
        int i = 1;
        while (i < parts.length && isFolderWord(parts[i])) {
            i++;
        }
        if (i >= parts.length - 1) {
            return null;
        }
        String name = parts[i];
        // LL4 #3: a known install list must contain the name.
        if (installed != null && !installed.isEmpty() && installed.stream().noneMatch(x -> x.equalsIgnoreCase(name))) {
            return null;
        }
        return name;
    }

    private static boolean isFolderWord(String part) {
        return part.equals("integration") || part.equals("compat");
    }

    /** The mod a loot table error belongs to: the table's namespace, else the missing key's. Vanilla is not a mod. */
    private static String lootTableOwner(ModErrorPatterns p, String line) {
        for (int n = 1; n <= 2; n++) {
            Matcher m = p.match(LOOT_PARSE, n, line);
            if (m != null && !isVanillaNamespace(m.group(1))) {
                return m.group(1);
            }
        }
        return namespaceFrom(p, line);
    }

    /**
     * True for a namespace that belongs to Minecraft or the loader, never to one mod. Every path that names a mod from a
     * resource namespace uses this one test.
     */
    public static boolean isVanillaNamespace(String ns) {
        if (ns == null) {
            return false;
        }
        return switch (ns.strip().toLowerCase(Locale.ROOT)) {
            case "minecraft", "c", "forge", "neoforge", "neoforged", "common" -> true;
            default -> false;
        };
    }

    private static String namespaceOf(String resourceId) {
        if (resourceId == null || !resourceId.contains(":")) {
            return "unknown";
        }
        String ns = resourceId.substring(0, resourceId.indexOf(':')).strip();
        return isVanillaNamespace(ns) ? "unknown" : ns;
    }

    private static String namespaceFrom(ModErrorPatterns p, String line) {
        Matcher m = p.match(REGISTRY_MISSING, 1, line);
        if (m != null) {
            do {
                if (!isVanillaNamespace(m.group(1))) {
                    return m.group(1);
                }
            } while (m.find());
        }
        return null;
    }
}
