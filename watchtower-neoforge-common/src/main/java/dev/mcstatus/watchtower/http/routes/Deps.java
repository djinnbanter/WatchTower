package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.util.Set;
import java.util.function.Supplier;

public record Deps(
        Set<String> allowedHosts,
        Supplier<ServerContext> server,
        Runnable invalidateOverview,
        Audit audit,
        Supplier<JsonObject> overviewMeta) {

    public Deps {
        allowedHosts = allowedHosts == null ? Set.of() : Set.copyOf(allowedHosts);
    }

    @FunctionalInterface
    public interface Audit {
        void record(String event, SessionManager.SessionState session, String target, String detail, String ip);
    }
}
