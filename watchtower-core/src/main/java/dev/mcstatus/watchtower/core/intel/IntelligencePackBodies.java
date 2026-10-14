package dev.mcstatus.watchtower.core.intel;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;

public final class IntelligencePackBodies {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private IntelligencePackBodies() {}

    public static IntelligencePackUpdate.BodySource standard() {
        return url -> {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (scheme == null) {
                throw new IOException("unsupported pack address");
            }
            if ("file".equalsIgnoreCase(scheme)) {
                try (InputStream in = Files.newInputStream(Path.of(uri))) {
                    return readBounded(in);
                }
            }
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                HttpRequest request = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<InputStream> response;
                try {
                    response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("pack check failed", e);
                }
                int code = response.statusCode();
                if (code < 200 || code > 299) {
                    throw new IOException("pack check failed");
                }
                try (InputStream in = response.body()) {
                    return readBounded(in);
                }
            }
            throw new IOException("unsupported pack address");
        };
    }

    static byte[] readBounded(InputStream in) throws IOException {
        int limit = IntelligencePackUpdate.MAX_BYTES + 1;
        byte[] buffer = new byte[limit];
        int offset = 0;
        int read;
        while (offset < limit && (read = in.read(buffer, offset, limit - offset)) != -1) {
            offset += read;
        }
        if (offset > IntelligencePackUpdate.MAX_BYTES) {
            throw new IOException("pack check failed");
        }
        return Arrays.copyOf(buffer, offset);
    }
}
