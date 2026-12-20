package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Test door into the package-private seam of {@link OutboundRoutes}: a fake picture fetch and a fake roster. */
public final class OutboundRoutesTestAccess {

    @FunctionalInterface
    public interface Fetch {
        byte[] fetch(String uuid) throws IOException;
    }

    private OutboundRoutesTestAccess() {
    }

    public static List<Route> routes(Fetch fetch, Function<ServerContext, Set<String>> seen) {
        return OutboundRoutes.routes(fetch::fetch, seen);
    }
}
