package dev.mcstatus.watchtower.http;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAuthHttp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class ErrorBody {
    private ErrorBody() {
    }

    /** The JSON error body: {@code {"error": code, "message": message}}. */
    public static byte[] json(String code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("error", code);
        err.addProperty("message", message);
        return err.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** The capability refusal: {@code {"error": code, "capability": id, "message": message}}. */
    public static byte[] json(String code, String message, String capability) {
        JsonObject err = new JsonObject();
        err.addProperty("error", code);
        err.addProperty("capability", capability);
        err.addProperty("message", message);
        return err.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static void send(HttpExchange ex, int status, String code, String message) throws IOException {
        write(ex, status, json(code, message));
    }

    public static void send(HttpExchange ex, int status, String code, String message, String capability)
            throws IOException {
        write(ex, status, json(code, message, capability));
    }

    private static void write(HttpExchange ex, int status, byte[] bytes) throws IOException {
        DashboardAuthHttp.applySecurityHeaders(ex.getResponseHeaders());
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
