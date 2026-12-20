package dev.mcstatus.watchtower.http;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.routes.Deps;

import java.util.List;

public final class RouteTable {
    private final List<Route> routes;

    public RouteTable(List<Route> routes) {
        this.routes = List.copyOf(routes);
    }

    public List<Route> routes() {
        return routes;
    }

    public void bind(HttpServer server, Deps deps) {
        for (Route route : routes) {
            server.createContext(route.path(), RequestPolicy.wrap(route, deps));
        }
    }
}
