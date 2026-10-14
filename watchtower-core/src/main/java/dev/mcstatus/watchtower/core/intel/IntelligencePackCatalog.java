package dev.mcstatus.watchtower.core.intel;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class IntelligencePackCatalog {

    private static final String BUILTIN_RESOURCE = "intel/watchtower-builtin.json";
    private static volatile List<IntelligencePackSchema.Rule> activeRules = List.of();

    private IntelligencePackCatalog() {}

    public static void install(IntelligencePackSchema.LoadResult pack) {
        activeRules = pack == null ? List.of() : List.copyOf(pack.rules());
    }

    public static void clearActive() {
        activeRules = List.of();
    }

    public static List<IntelligencePackSchema.Rule> activeRules() {
        return activeRules;
    }

    public static List<IntelligencePackSchema.LoadResult> loadBuiltin() {
        try {
            ClassLoader cl = IntelligencePackCatalog.class.getClassLoader();
            try (InputStream in = cl.getResourceAsStream(BUILTIN_RESOURCE)) {
                if (in == null) {
                    return List.of();
                }
                String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return List.of(IntelligencePackSchema.parse(json));
            }
        } catch (Exception e) {
            return List.of();
        }
    }
}
