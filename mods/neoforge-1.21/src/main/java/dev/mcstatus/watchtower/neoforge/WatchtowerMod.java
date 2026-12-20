package dev.mcstatus.watchtower.neoforge;

import com.mojang.logging.LogUtils;
import dev.mcstatus.watchtower.core.config.ConfigOwners;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

@Mod(WatchtowerMod.MOD_ID)
public class WatchtowerMod {
    public static final String MOD_ID = "watchtower";
    public static final Logger LOGGER = LogUtils.getLogger();

    public WatchtowerMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, WatchtowerConfig.SPEC);
        ConfigOwners.set(WatchtowerMod::configOwners);
    }

    /**
     * Config file path (relative to the server root) to owning mod id. Read on every call so server configs show up
     * once the world has loaded; entries with no path yet are skipped.
     */
    private static Map<String, String> configOwners() {
        Path root = FMLPaths.GAMEDIR.get();
        Map<String, String> out = new LinkedHashMap<>();
        for (ModConfig.Type type : ModConfig.Type.values()) {
            for (ModConfig cfg : ModConfigs.getConfigSet(type)) {
                Path full = cfg.getFullPath();
                if (full == null) {
                    continue;
                }
                ConfigOwners.relativise(root, full).ifPresent(rel -> out.put(rel, cfg.getModId()));
            }
        }
        return out;
    }
}
