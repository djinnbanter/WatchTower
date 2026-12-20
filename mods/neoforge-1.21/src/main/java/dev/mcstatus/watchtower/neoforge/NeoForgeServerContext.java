package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.SparkAutoCaptureTrigger;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.SparkCommand;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * NeoForge {@link MinecraftServer}-backed {@link ServerContext}.
 */
public final class NeoForgeServerContext implements ServerContext {
    private final MinecraftServer server;

    public NeoForgeServerContext(MinecraftServer server) {
        this.server = server;
    }

    public MinecraftServer server() {
        return server;
    }

    @Override
    public Path serverDirectory() {
        return server.getServerDirectory();
    }

    @Override
    public void execute(Runnable task) {
        server.execute(task);
    }

    @Override
    public boolean runSparkCommand(SparkCommand cmd) {
        if (cmd == null) {
            return false;
        }
        String trimmed = cmd.command();
        try {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), trimmed);
            return true;
        } catch (Exception e) {
            WatchtowerMod.LOGGER.warn("Console command failed: {} ({})", trimmed, e.toString());
            return false;
        }
    }

    /**
     * Sends the command through a source that also reads Spark's reply (D15). Spark answers on its own thread, so
     * the result for {@code spark profiler start} may complete later: {@code ALREADY_RUNNING} on "Profiler is
     * already running!", {@code STARTED} on "... is now running!". Every reply line still reaches the server log.
     * Other commands complete {@code STARTED} once dispatched.
     */
    @Override
    public CompletableFuture<SparkOutcome> sparkCommand(SparkCommand cmd) {
        if (cmd == null) {
            return CompletableFuture.completedFuture(SparkOutcome.FAILED);
        }
        CompletableFuture<SparkOutcome> outcome = new CompletableFuture<>();
        boolean readReply = cmd == SparkCommand.PROFILER_START;
        CommandSource replies = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                server.sendSystemMessage(message);
                if (readReply) {
                    SparkAutoCaptureTrigger.classifyStartReply(message.getString()).ifPresent(outcome::complete);
                }
            }

            @Override
            public boolean acceptsSuccess() {
                return server.acceptsSuccess();
            }

            @Override
            public boolean acceptsFailure() {
                return server.acceptsFailure();
            }

            @Override
            public boolean shouldInformAdmins() {
                return server.shouldInformAdmins();
            }
        };
        String trimmed = cmd.command();
        try {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(replies), trimmed);
        } catch (Exception e) {
            WatchtowerMod.LOGGER.warn("Console command failed: {} ({})", trimmed, e.toString());
            outcome.complete(SparkOutcome.FAILED);
            return outcome;
        }
        if (!readReply) {
            outcome.complete(SparkOutcome.STARTED);
        }
        return outcome;
    }

    @Override
    public boolean isModLoaded(String modId) {
        if (modId == null || modId.isBlank()) {
            return false;
        }
        return ModList.get().isLoaded(modId);
    }

    @Override
    public int playerCount() {
        return server.getPlayerCount();
    }

    @Override
    public int maxPlayers() {
        return server.getMaxPlayers();
    }

    @Override
    public String modId() {
        return WatchtowerMod.MOD_ID;
    }

    @Override
    public String modVersion() {
        return ModList.get().getModContainerById(WatchtowerMod.MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("unknown");
    }

    @Override
    public String loaderVersion() {
        return ModList.get().getModContainerById("neoforge")
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("");
    }

    @Override
    public String modVersionOf(String modId) {
        if (modId == null || modId.isBlank()) {
            return null;
        }
        return ModList.get().getModContainerById(modId)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse(null);
    }

    @Override
    public String minecraftVersion() {
        try {
            String fromWorld = net.minecraft.SharedConstants.getCurrentVersion().getName();
            if (fromWorld != null && !fromWorld.isBlank()) {
                return fromWorld.strip();
            }
        } catch (Exception e) {
            WatchtowerMod.LOGGER.warn(
                    "SharedConstants.getCurrentVersion() failed; falling back to VERSION_STRING ({})",
                    e.toString());
        }
        try {
            // Baked into the Minecraft jar for this NeoForge build (e.g. "1.21.1").
            String baked = net.minecraft.SharedConstants.VERSION_STRING;
            if (baked != null && !baked.isBlank()) {
                return baked.strip();
            }
        } catch (Exception e) {
            WatchtowerMod.LOGGER.warn("SharedConstants.VERSION_STRING unavailable: {}", e.toString());
        }
        WatchtowerMod.LOGGER.error("Could not resolve Minecraft version from the running server");
        return "";
    }

    @Override
    public Logger logger() {
        return WatchtowerMod.LOGGER;
    }

    @Override
    public WatchtowerSample.Sample collectSample() {
        // The full sample reads live game state. Off the server thread callers use LiveMetricsService.lastSample().
        dev.mcstatus.watchtower.core.util.ServerThread.requireCurrent("collectSample()");
        return WatchtowerSampler.collect(server);
    }

    @Override
    public WatchtowerSample.Sample collectSampleLight() {
        return WatchtowerSampler.collectLight(server);
    }

    @Override
    public WatchtowerSample.WorldCensus collectWorldCensus() {
        return WatchtowerSampler.collectWorldCensus(server);
    }

    @Override
    public List<OnlinePlayerView> onlinePlayers() {
        List<OnlinePlayerView> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            String dim = player.level() != null
                    ? player.level().dimension().location().toString()
                    : "";
            out.add(new OnlinePlayerView(
                    player.getGameProfile().getName(),
                    player.getUUID().toString(),
                    player.connection.latency(),
                    dim));
        }
        return out;
    }

    @Override
    public double smoothedMspt() {
        return TickMetrics.smoothedMspt();
    }

    @Override
    public WatchtowerSample.SessionMspt sessionMspt() {
        return TickMetrics.sessionMspt();
    }
}
