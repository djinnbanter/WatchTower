package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpExchange;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one query-string reader for dashboard routes. It reads the raw query and decodes each key and value once, so a
 * literal percent sign or plus sign sent as {@code %25} or {@code %2B} survives. The first value wins for a repeated
 * key. A pair with a bad percent escape is skipped.
 */
public final class QueryParams {
    private QueryParams() {
    }

    public static Map<String, String> parse(HttpExchange ex) {
        return parseRaw(ex.getRequestURI().getRawQuery());
    }

    /** The same rules for a raw query string; the JDK server already refuses most bad escapes before a handler runs. */
    static Map<String, String> parseRaw(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String part : raw.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            try {
                String key = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8);
                String value = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
                out.putIfAbsent(key, value);
            } catch (IllegalArgumentException badEscape) {
                // A bad percent escape is the client's typo: this pair reads as absent, the others still count.
            }
        }
        return out;
    }

    /** An int parameter, or {@code fallback} when it is missing or not a number. */
    public static int intParam(Map<String, String> query, String key, int fallback) {
        String v = query.get(key);
        if (v == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
