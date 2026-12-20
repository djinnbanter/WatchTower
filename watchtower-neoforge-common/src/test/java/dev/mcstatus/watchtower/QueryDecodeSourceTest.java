package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every query parser goes through {@link QueryParams}; nothing else decodes a query. */
class QueryDecodeSourceTest {

    @Test
    void noDoubleDecode() throws IOException {
        Path root = Path.of("src/main/java");
        if (!Files.isDirectory(root)) {
            root = Path.of("watchtower-neoforge-common").resolve(root);
        }
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                if (p.getFileName().toString().equals("QueryParams.java")) {
                    continue;
                }
                String src = Files.readString(p);
                if (src.contains(".getQuery()")) {
                    offenders.add(p.getFileName() + " calls getQuery()");
                }
                if (src.contains("URLDecoder")) {
                    offenders.add(p.getFileName() + " uses URLDecoder");
                }
                if (src.contains("parseQueryParam(") || src.contains("parseHoursQuery(")) {
                    offenders.add(p.getFileName() + " still has a private query parser");
                }
            }
        }
        assertTrue(offenders.isEmpty(), String.valueOf(offenders));
    }
}
