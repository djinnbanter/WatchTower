package dev.mcstatus.watchtower.core.rulebook;

/**
 * Which server a set of facts describes. Any field may be empty when unknown. A rule's {@code applies_to} is
 * matched against the Minecraft version, the loader and the WatchTower version. The loader version is a fact
 * only; no rule can limit itself by it.
 */
public record ServerScope(String minecraftVersion, String loader, String loaderVersion, String watchtowerVersion) {
    public ServerScope {
        minecraftVersion = minecraftVersion == null ? "" : minecraftVersion;
        loader = loader == null ? "" : loader;
        loaderVersion = loaderVersion == null ? "" : loaderVersion;
        watchtowerVersion = watchtowerVersion == null ? "" : watchtowerVersion;
    }

    public ServerScope(String minecraftVersion, String loader) {
        this(minecraftVersion, loader, "", "");
    }

    /**
     * The scope a report run recorded in its {@code meta}: {@code minecraft_version}, {@code loader},
     * {@code loader_version} and {@code watchtower_version}. A missing, blank or non-text field, or the word "unknown", is empty.
     */
    public static ServerScope fromMeta(com.google.gson.JsonObject meta) {
        return new ServerScope(text(meta, "minecraft_version"), text(meta, "loader"),
                text(meta, "loader_version"), text(meta, "watchtower_version"));
    }

    private static String text(com.google.gson.JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) {
            return "";
        }
        String v = o.get(key).getAsString().strip();
        return "unknown".equalsIgnoreCase(v) ? "" : v;
    }

    public static ServerScope empty() {
        return new ServerScope("", "", "", "");
    }
}
