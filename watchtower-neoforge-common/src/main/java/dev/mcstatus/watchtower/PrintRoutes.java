package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Prints the dashboard route table as a JSON array. */
public final class PrintRoutes {
    private PrintRoutes() {
    }

    public static void main(String[] args) {
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        List<Route> routes = new ArrayList<>(DashboardHttpServer.dashboardRoutes(deps));
        routes.sort(Comparator.comparing(Route::path).thenComparing(route -> String.join(",", route.methods())));
        JsonArray out = new JsonArray();
        for (Route route : routes) {
            JsonObject row = new JsonObject();
            row.addProperty("path", route.path());
            JsonArray methods = new JsonArray();
            route.methods().stream().sorted().forEach(methods::add);
            row.add("methods", methods);
            row.addProperty("access", route.access().name());
            if (route.access() == dev.mcstatus.watchtower.http.Access.CAPABILITY) {
                row.addProperty("capability", route.capability());
            }
            out.add(row);
        }
        System.out.println(out);
    }
}
