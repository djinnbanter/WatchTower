package dev.mcstatus.watchtower.runtime;

import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;

/**
 * Runtime config surface used by dashboard / live / report code.
 * Glue implements via NeoForge {@code ModConfigSpec}; common must not import NeoForge.
 */
public interface ModRuntimeConfig {
    boolean dashboardEnabled();

    String dashboardBindHost();

    int dashboardPort();

    String dashboardAuthToken();

    int sampleIntervalSeconds();

    int reportTimeoutMinutes();

    /** Reads LOOKBACK_HOURS from watchtower.conf, 1..720. The NeoForge config no longer owns it. */
    default int lookbackHours() {
        return confNow().integer(ConfKeys.LOOKBACK_HOURS);
    }

    /** Reads INCREMENTAL from watchtower.conf. The NeoForge config no longer owns it. */
    default boolean incremental() {
        return confNow().bool(ConfKeys.INCREMENTAL);
    }

    boolean countEntities();

    int liveSampleIntervalSeconds();

    /** Reads LIVE_RETENTION_HOURS from watchtower.conf, clamped to 1..2160. The NeoForge config no longer owns it. */
    default int liveRetentionHours() {
        return confNow().integer(ConfKeys.LIVE_RETENTION_HOURS);
    }

    int livePregenTailIntervalSeconds();

    int liveCountEntitiesIntervalSeconds();

    int liveWorldCensusIntervalSeconds();

    int liveStorageIntervalSeconds();

    int liveFlushIntervalSeconds();

    /**
     * The NeoForge config value of lookbackHours. Read only once, to copy it into watchtower.conf when the conf has
     * no LOOKBACK_HOURS. After that it is ignored.
     */
    default int tomlLookbackHours() {
        return 24;
    }

    /** As {@link #tomlLookbackHours()}, for incremental. */
    default boolean tomlIncremental() {
        return true;
    }

    /** As {@link #tomlLookbackHours()}, for liveRetentionHours. */
    default int tomlLiveRetentionHours() {
        return 2160;
    }

    /** The live conf of the bound server, or an empty conf when no server is bound (defaults then apply). */
    private static WatchtowerConf confNow() {
        ServerContext ctx = ModRuntime.context();
        if (ctx == null) {
            return WatchtowerConf.empty();
        }
        return WatchtowerConfStore.forServerDir(ctx.serverDirectory()).currentFresh();
    }
}
