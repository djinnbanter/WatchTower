package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.runtime.ServerContext;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The report config the mod builds carries the mod version and the loader version the server really runs. */
class ModReportConfigVersionTest {

    @TempDir
    Path server;

    private ServerContext context(String modVersion, String loaderVersion) {
        ServerContext fake = new ModMutateRunnerTest.FakeServer(server);
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "modVersion" -> modVersion;
                    case "loaderVersion" -> loaderVersion;
                    default -> {
                        try {
                            yield method.invoke(fake, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
                });
    }

    @Test
    void theModAndLoaderVersionsReachTheConfig() throws Exception {
        var config = ModReportConfig.forServer(context("2.0.0", "21.1.233"));
        assertEquals("2.0.0", config.watchtowerVersion());
        assertEquals("21.1.233", config.loaderVersion());
        assertEquals("neoforge", config.loader());
    }

    @Test
    void anUnknownVersionIsLeftEmpty() throws Exception {
        var config = ModReportConfig.forServer(context("unknown", ""));
        assertEquals("", config.watchtowerVersion());
        assertEquals("", config.loaderVersion());
    }
}
