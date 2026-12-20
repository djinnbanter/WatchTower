package dev.mcstatus.watchtower.http;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public record Route(
        String path,
        Set<String> methods,
        Access access,
        String capability,
        int bodyCap,
        Upload upload,
        boolean selfAudited,
        boolean changesOverview,
        boolean writeChecked,
        boolean needsServer,
        Handler handler) {

    public Route {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("path");
        }
        if (methods == null || methods.isEmpty()) {
            throw new IllegalArgumentException("methods");
        }
        if (access == null) {
            throw new IllegalArgumentException("access");
        }
        if (upload == null) {
            throw new IllegalArgumentException("upload");
        }
        if (handler == null) {
            throw new IllegalArgumentException("handler");
        }
        LinkedHashSet<String> upper = new LinkedHashSet<>();
        for (String method : methods) {
            if (method != null && !method.isBlank()) {
                upper.add(method.toUpperCase(Locale.ROOT));
            }
        }
        if (upper.isEmpty()) {
            throw new IllegalArgumentException("methods");
        }
        methods = Set.copyOf(upper);
    }

    public Route(String path, Set<String> methods, Access access, String capability, int bodyCap, Upload upload,
                 boolean selfAudited, boolean changesOverview, Handler handler) {
        this(path, methods, access, capability, bodyCap, upload, selfAudited, changesOverview, true, false, handler);
    }

    @FunctionalInterface
    public interface Handler {
        void handle(Request req) throws IOException;
    }
}
