package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;

/** Where the mod layer gets the {@link OpsStore} for a server. */
public final class WatchtowerStores {

    private WatchtowerStores() {
    }

    public static OpsStore ops(ServerContext server) {
        return ops(server.serverDirectory());
    }

    public static OpsStore ops(Path serverDir) {
        return OpsStores.forServer(serverDir);
    }
}
