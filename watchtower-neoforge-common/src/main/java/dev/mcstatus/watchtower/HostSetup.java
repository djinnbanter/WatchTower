package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.HostChoices;
import dev.mcstatus.watchtower.core.panel.HostMemorySteps;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The setup the owner runs on (their saved choice, else detection) and the memory steps for it. Not a route. */
public final class HostSetup {

    private HostSetup() {
    }

    /** What counts as the setup right now: the saved choice, else what detection finds. Null when unknown. */
    public static HostChoices.Resolved currentHost(ServerContext serverContext) throws IOException {
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh();
        Map<String, String> map = new HashMap<>(conf.present());
        map.put("SERVER_DIR", serverContext.serverDirectory().toAbsolutePath().toString());
        PanelInfo panel = PanelResolver.resolve(map, serverContext.serverDirectory());
        return HostChoices.resolve(conf.raw(ConfKeys.HOST_CHOICE.name()).orElse(null), panel);
    }

    /** The memory steps for the current setup (the unknown steps when it is not known). Never throws. */
    public static List<String> hostMemorySteps(ServerContext serverContext) {
        try {
            return HostMemorySteps.forHost(currentHost(serverContext));
        } catch (Exception e) {
            return HostMemorySteps.forHost(null);
        }
    }
}
