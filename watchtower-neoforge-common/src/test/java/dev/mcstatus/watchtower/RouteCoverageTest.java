package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteCoverageTest {

    private static final Pattern API = Pattern.compile("(['\"`])(/api/[^\\s'\"`?]*)");
    private static final Pattern API_ERROR_SAMPLE = Pattern.compile("new ApiError\\(\\s*\\d+\\s*,\\s*$");

    /** The shipping dashboard is v3: every /api/ string in its src (not src/docs, not the generated route list) must be a Java route. */
    @Test
    void everyClientPathHasRow() throws Exception {
        Path src = Path.of("web/dashboard-v3/src");
        if (!Files.isDirectory(src)) {
            src = Path.of("..").resolve(src);
        }
        assertTrue(Files.isDirectory(src), "web/dashboard-v3/src");
        Path docs = src.resolve("docs");
        List<Path> files;
        try (Stream<Path> walk = Files.walk(src)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> !p.startsWith(docs))
                    .filter(p -> p.toString().endsWith(".ts") || p.toString().endsWith(".tsx"))
                    .filter(p -> !p.getFileName().toString().equals("routes.gen.ts"))
                    .sorted()
                    .collect(Collectors.toList());
        }
        assertTrue(files.size() > 100, "v3 src files found: " + files.size());
        Set<String> wanted = new LinkedHashSet<>();
        for (Path file : files) {
            String text = Files.readString(file);
            Matcher matcher = API.matcher(text);
            while (matcher.find()) {
                String before = text.substring(Math.max(0, matcher.start() - 120), matcher.start());
                // Sample text for an error screen, not a request.
                if (API_ERROR_SAMPLE.matcher(before).find()) {
                    continue;
                }
                // A path with an id after it (`/api/avatar/${uuid}`) is the route row with its trailing slash.
                String path = matcher.group(2).replaceAll("\\$\\{.*$", "");
                if (path.startsWith("/api/") && !path.equals("/api/") && !path.contains("demo-api")) {
                    wanted.add(path);
                }
            }
        }
        assertTrue(wanted.size() > 100, "v3 api paths found: " + wanted.size());
        System.out.println("RouteCoverageTest: v3 files=" + files.size() + " distinct paths=" + wanted.size());
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        Set<String> rows = new LinkedHashSet<>();
        for (Route route : DashboardHttpServer.dashboardRoutes(deps)) {
            rows.add(route.path());
        }
        List<String> missing = new ArrayList<>();
        for (String path : wanted) {
            if (!rows.contains(path) && !rows.contains(path.replaceAll("/$", ""))) {
                missing.add(path);
            }
        }
        assertTrue(missing.isEmpty(), "client paths with no route row\n" + String.join("\n", missing));
    }
}
