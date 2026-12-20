package dev.mcstatus.watchtower.core;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.fs.FsBrowseService;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FsBrowseServiceTest {

    @Test
    void listDirectoryShowsArchivesAndCounts() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-browse");
        Path dir = tmp.resolve("backups");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("2026-06-17.zip"), "a");
        Files.writeString(dir.resolve("readme.txt"), "b");
        Files.createDirectories(dir.resolve("subdir"));

        JsonObject listing = FsBrowseService.listDirectory(dir.toString(), List.of(dir.toRealPath().toString()));
        assertEquals(dir.toRealPath().toString(), listing.get("path").getAsString());
        assertEquals(1, listing.get("archive_count").getAsInt());
        assertEquals(3, listing.getAsJsonArray("entries").size());

        boolean sawZip = false;
        for (var el : listing.getAsJsonArray("entries")) {
            JsonObject row = el.getAsJsonObject();
            if ("2026-06-17.zip".equals(row.get("name").getAsString())) {
                sawZip = true;
                assertTrue(row.get("archive").getAsBoolean());
            }
        }
        assertTrue(sawZip);
    }

    @Test
    void listDirectoryRejectsTraversal() {
        assertThrows(IOException.class, () -> FsBrowseService.listDirectory("/tmp/../etc"));
    }

    @Test
    void listDirectoryRejectsOutsideAllowedRoots() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-browse-sandbox");
        Path allowed = tmp.resolve("allowed");
        Path outside = tmp.resolve("outside");
        Files.createDirectories(allowed);
        Files.createDirectories(outside);
        assertThrows(IOException.class,
                () -> FsBrowseService.listDirectory(outside.toString(), List.of(allowed.toRealPath().toString())));
    }

    /** D13 (AMP evidence): crumbs above the highest allowed root cannot be listed, so they are not sent. */
    @Test
    void breadcrumbsStartAtTheHighestAllowedRoot() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-crumbs");
        Path server = tmp.resolve("instances").resolve("Minecraft02").resolve("Minecraft");
        Path backups = server.resolve("backups").resolve("daily");
        Files.createDirectories(backups);
        Path realServer = server.toRealPath();
        var out = FsBrowseService.listDirectory(backups.toString(), List.of(realServer.toString()));
        var crumbs = out.getAsJsonArray("breadcrumbs");
        assertEquals(realServer.toString(), crumbs.get(0).getAsString());
        assertEquals(3, crumbs.size());
        assertEquals(backups.toRealPath().toString(), crumbs.get(2).getAsString());
    }

    @Test
    void breadcrumbsKeepTheWholeChainWhenBrowsingIsNotRestricted() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-crumbs-open");
        Path dir = tmp.resolve("a").resolve("b");
        Files.createDirectories(dir);
        var crumbs = FsBrowseService.listDirectory(dir.toString()).getAsJsonArray("breadcrumbs");
        assertTrue(crumbs.size() >= 3);
        assertEquals(dir.toRealPath().toString(), crumbs.get(crumbs.size() - 1).getAsString());
    }

    @Test
    void listRootsIncludesServerDir() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-roots");
        Path server = tmp.resolve("server");
        Files.createDirectories(server);
        ReportConfig config = ReportConfig.builder().serverDir(server.toString()).build();
        JsonObject roots = FsBrowseService.listRoots(server.toString(), config, null);
        assertTrue(roots.getAsJsonArray("roots").size() >= 1);
    }

    @Test
    void listRootsLabelsTheWatchtowerFolder() throws Exception {
        Path tmp = Files.createTempDirectory("wt-fs-roots-label");
        Path server = tmp.resolve("server");
        Files.createDirectories(server.resolve("watchtower"));
        ReportConfig config = ReportConfig.builder().serverDir(server.toString()).build();
        JsonObject roots = FsBrowseService.listRoots(server.toString(), config, null);
        boolean found = false;
        for (var el : roots.getAsJsonArray("roots")) {
            if ("WatchTower folder".equals(el.getAsJsonObject().get("label").getAsString())) {
                found = true;
            }
        }
        assertTrue(found, "expected a root labelled WatchTower folder");
    }
}
