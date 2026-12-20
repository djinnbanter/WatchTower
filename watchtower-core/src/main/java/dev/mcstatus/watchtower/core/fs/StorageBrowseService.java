package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * On-demand directory browser with bounded recursive byte and file totals
 * so Storage -> Folders can drill down level by level as deep as the server folder goes.
 */
public final class StorageBrowseService {

    private static final int MAX_WALK_ENTRIES = 150_000;

    private record EntryRow(
            String name,
            String path,
            String kind,
            long bytes,
            int files,
            boolean hasChildren) {
    }

    private StorageBrowseService() {
    }

    /**
     * Browse immediate children of {@code requestedPath} (relative to {@code serverDir}),
     * rejecting any traversal outside {@code serverDir}.
     */
    public static JsonObject browse(Path serverDir, String requestedPath) throws IOException {
        if (serverDir == null || !Files.isDirectory(serverDir)) {
            throw new IllegalArgumentException("Server directory is missing.");
        }
        Path root = serverDir.toAbsolutePath().normalize();
        String rel = normalizeRel(requestedPath);
        Path target = rel.isEmpty() ? root : root.resolve(rel).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("Path is outside the server folder.");
        }
        if (Files.isSymbolicLink(target) && !target.toRealPath().startsWith(root.toRealPath())) {
            throw new IllegalArgumentException("Symlink escapes the server folder.");
        }
        if (!Files.isDirectory(target)) {
            throw new IllegalArgumentException("Folder not found: " + (rel.isEmpty() ? "/" : rel));
        }

        String actualRel = normalizeRel(root.relativize(target).toString());
        AtomicInteger budget = new AtomicInteger(MAX_WALK_ENTRIES);
        AtomicBoolean truncated = new AtomicBoolean(false);
        List<EntryRow> rows = new ArrayList<>();
        long totalBytes = 0L;

        try (var stream = Files.list(target)) {
            for (Path child : stream.toList()) {
                if (Files.isSymbolicLink(child)) {
                    continue;
                }
                String name = child.getFileName() != null ? child.getFileName().toString() : child.toString();
                String childRel = actualRel.isEmpty() ? name : actualRel + "/" + name;
                if (Files.isDirectory(child)) {
                    long[] stats = measureDir(child, budget, truncated);
                    boolean hasKids = hasAnyChild(child);
                    rows.add(new EntryRow(name, childRel, "dir", stats[0], (int) stats[1], hasKids));
                    totalBytes += stats[0];
                } else if (Files.isRegularFile(child)) {
                    long sz = safeSize(child);
                    rows.add(new EntryRow(name, childRel, "file", sz, 1, false));
                    totalBytes += sz;
                }
            }
        }

        rows.sort(Comparator.comparingLong(EntryRow::bytes).reversed()
                .thenComparing(EntryRow::name, String.CASE_INSENSITIVE_ORDER));

        JsonObject out = new JsonObject();
        out.addProperty("path", actualRel);
        out.addProperty("total_bytes", totalBytes);
        out.addProperty("truncated", truncated.get());

        JsonArray crumbs = new JsonArray();
        JsonObject rootCrumb = new JsonObject();
        rootCrumb.addProperty("label", "Server folder");
        rootCrumb.addProperty("path", "");
        crumbs.add(rootCrumb);
        if (!actualRel.isEmpty()) {
            StringBuilder acc = new StringBuilder();
            for (String seg : actualRel.split("/")) {
                if (seg.isEmpty()) continue;
                if (acc.length() > 0) acc.append('/');
                acc.append(seg);
                JsonObject c = new JsonObject();
                c.addProperty("label", seg);
                c.addProperty("path", acc.toString());
                crumbs.add(c);
            }
        }
        out.add("breadcrumbs", crumbs);

        JsonArray entries = new JsonArray();
        for (EntryRow r : rows) {
            JsonObject e = new JsonObject();
            e.addProperty("name", r.name());
            e.addProperty("path", r.path());
            e.addProperty("kind", r.kind());
            e.addProperty("bytes", r.bytes());
            e.addProperty("files", r.files());
            e.addProperty("has_children", r.hasChildren());
            entries.add(e);
        }
        out.add("entries", entries);
        return out;
    }

    private static long[] measureDir(Path dir, AtomicInteger budget, AtomicBoolean truncated) {
        AtomicLong bytes = new AtomicLong();
        AtomicLong files = new AtomicLong();
        if (budget.get() <= 0) {
            truncated.set(true);
            return new long[]{0L, 0L};
        }
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), 16, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(d) && !d.equals(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (budget.decrementAndGet() <= 0) {
                        truncated.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    if (budget.decrementAndGet() <= 0) {
                        truncated.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.isRegularFile()) {
                        bytes.addAndGet(Math.max(0L, attrs.size()));
                        files.incrementAndGet();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return new long[]{bytes.get(), files.get()};
    }

    private static boolean hasAnyChild(Path dir) {
        try (var s = Files.list(dir)) {
            return s.anyMatch(p -> !Files.isSymbolicLink(p));
        } catch (IOException ignored) {
            return false;
        }
    }

    private static long safeSize(Path file) {
        try {
            return Math.max(0L, Files.size(file));
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static String normalizeRel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String norm = raw.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        while (norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return norm;
    }
}
