package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** The ops-cache documents the status tests run over: the sample fixtures and the Desk preview document. */
final class StatusSamples {

    private StatusSamples() {
    }

    static List<JsonObject> opsDocuments() throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (String dir : new String[] {"samples/fixtures/ops-cache", "samples/fixtures/issues-live"}) {
            Path root = find(dir);
            if (root == null) {
                continue;
            }
            try (Stream<Path> files = Files.list(root)) {
                for (Path p : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                    out.add(JsonParser.parseString(Files.readString(p)).getAsJsonObject());
                }
            }
        }
        Path preview = find("web/dashboard-archive-2026-12/data/ops-cache.json");
        if (preview != null) {
            out.add(JsonParser.parseString(Files.readString(preview)).getAsJsonObject());
        }
        return out;
    }

    private static Path find(String relative) {
        Path cwd = Path.of("").toAbsolutePath();
        for (String up : new String[] {"", "../", "../../"}) {
            Path p = cwd.resolve(up + relative).normalize();
            if (Files.exists(p)) {
                return p;
            }
        }
        return null;
    }
}
