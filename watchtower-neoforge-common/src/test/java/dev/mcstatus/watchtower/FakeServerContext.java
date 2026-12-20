package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

class FakeServerContext implements ServerContext {
    static final String MOD_VERSION = "1.2.0-beta.2";

    private final Path serverDir;
    private final Logger logger = LoggerFactory.getLogger("FakeServerContext");

    FakeServerContext(Path serverDir) {
        this.serverDir = serverDir;
    }

    @Override
    public Path serverDirectory() {
        return serverDir;
    }

    @Override
    public void execute(Runnable task) {
        task.run();
    }

    @Override
    public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
        return false;
    }

    @Override
    public boolean isModLoaded(String modId) {
        return false;
    }

    @Override
    public int playerCount() {
        return 0;
    }

    @Override
    public String modId() {
        return "watchtower";
    }

    @Override
    public String modVersion() {
        return MOD_VERSION;
    }

    @Override
    public String minecraftVersion() {
        return "1.21.1";
    }

    @Override
    public Logger logger() {
        return logger;
    }

    @Override
    public WatchtowerSample.Sample collectSample() {
        return null;
    }

    @Override
    public WatchtowerSample.Sample collectSampleLight() {
        return null;
    }

    @Override
    public List<OnlinePlayerView> onlinePlayers() {
        return List.of();
    }

    @Override
    public double smoothedMspt() {
        return 0;
    }

    @Override
    public WatchtowerSample.SessionMspt sessionMspt() {
        return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
    }
}
