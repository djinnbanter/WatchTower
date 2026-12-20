package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackChangeActivityScannerTest {

    @TempDir
    Path temp;

    private Path tempServerWithMods(String... jars) throws Exception {
        Path root = temp.resolve("server");
        Path mods = root.resolve("mods");
        Files.createDirectories(mods);
        for (String jar : jars) {
            Files.writeString(mods.resolve(jar), "jar-bytes");
        }
        return root;
    }

    @Test
    void firstScanWritesBaselineEmitsNothing() throws Exception {
        Path root = tempServerWithMods("a.jar");
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, null, 1_700_000_000L);
        assertTrue(r.events().isEmpty());
        assertTrue(r.nextSnapshot().getAsJsonObject("mods").has("a.jar"));
    }

    @Test
    void jarAddedEmitsModJarAdded() throws Exception {
        Path root = tempServerWithMods("a.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, 1_700_000_000L);
        Files.writeString(root.resolve("mods").resolve("b.jar"), "x");
        PackChangeActivityScanner.Result r =
                PackChangeActivityScanner.scan(root, base.nextSnapshot(), 1_700_000_060L);
        assertEquals(1, r.events().size());
        assertEquals("mod_jar_added", r.events().get(0).get("type").getAsString());
        assertTrue(r.events().get(0).get("detail").getAsString().contains("b.jar"));
        assertEquals("scan", r.events().get(0).get("source").getAsString());
    }

    @Test
    void jarRemovedAndUpdated() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("keep.jar", "gone.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        Files.delete(root.resolve("mods").resolve("gone.jar"));
        Files.writeString(root.resolve("mods").resolve("keep.jar"), "jar-bytes-updated-longer");
        // bump mtime if needed — content change usually updates mtime; force via setLastModifiedTime
        Files.setLastModifiedTime(
                root.resolve("mods").resolve("keep.jar"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 120) * 1000L));
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 60);
        assertTrue(r.events().stream().anyMatch(e -> "mod_jar_removed".equals(e.get("type").getAsString())
                && e.get("detail").getAsString().contains("gone.jar")));
        assertTrue(r.events().stream().anyMatch(e -> "mod_jar_updated".equals(e.get("type").getAsString())
                && e.get("detail").getAsString().contains("keep.jar")));
    }

    @Test
    void softDisableRenameDoesNotEmitJarAddRemove() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("foo.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        Files.move(root.resolve("mods").resolve("foo.jar"), root.resolve("mods").resolve("foo.jar.disabled"));
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 60);
        assertTrue(r.events().stream().noneMatch(e -> e.get("type").getAsString().startsWith("mod_jar_")));
    }

    @Test
    void configBaselineSilentThenTouchEmits() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        assertTrue(base.events().isEmpty());
        assertTrue(base.nextSnapshot().getAsJsonObject("configs").has("config/foo.toml"));

        Files.writeString(cfg.resolve("foo.toml"), "x=2\n");
        Files.setLastModifiedTime(
                cfg.resolve("foo.toml"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 10) * 1000L));
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 10);
        assertEquals(1, r.events().size());
        assertEquals("config_changed", r.events().get(0).get("type").getAsString());
        assertTrue(r.events().get(0).get("detail").getAsString().contains("config/foo.toml"));
    }

    @Test
    void configCooldownSuppressesThenAllows() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);

        Files.writeString(cfg.resolve("foo.toml"), "x=2\n");
        Files.setLastModifiedTime(
                cfg.resolve("foo.toml"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 10) * 1000L));
        PackChangeActivityScanner.Result first =
                PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 10);
        assertEquals(1, first.events().size());

        Files.writeString(cfg.resolve("foo.toml"), "x=3\n");
        Files.setLastModifiedTime(
                cfg.resolve("foo.toml"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 70) * 1000L));
        PackChangeActivityScanner.Result cooled =
                PackChangeActivityScanner.scan(root, first.nextSnapshot(), t0 + 70);
        assertTrue(cooled.events().stream().noneMatch(e -> "config_changed".equals(e.get("type").getAsString())));

        Files.writeString(cfg.resolve("foo.toml"), "x=4\n");
        Files.setLastModifiedTime(
                cfg.resolve("foo.toml"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 320) * 1000L));
        PackChangeActivityScanner.Result again =
                PackChangeActivityScanner.scan(root, cooled.nextSnapshot(), t0 + 320);
        assertEquals(1, again.events().size());
        assertEquals("config_changed", again.events().get(0).get("type").getAsString());
    }

    @Test
    void failedListingEmitsNoRemoval() throws Exception {
        Path root = tempServerWithMods("a.jar", "b.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, 1_700_000_000L);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(
                root, base.nextSnapshot(), 1_700_000_060L,
                dir -> {
                    throw new java.io.IOException("denied");
                });
        assertTrue(r.events().isEmpty(), "a failed listing is not a removal");
        assertTrue(r.nextSnapshot().getAsJsonObject("mods").has("a.jar"));
        assertTrue(r.nextSnapshot().getAsJsonObject("mods").has("b.jar"));
    }

    @Test
    void firstListingFailsThenSucceedsEmitsNothing() throws Exception {
        Path root = tempServerWithMods("a.jar", "b.jar");
        PackChangeActivityScanner.Result first = PackChangeActivityScanner.scan(
                root, null, 1_700_000_000L,
                dir -> {
                    throw new java.io.IOException("denied");
                });
        assertTrue(first.events().isEmpty());
        assertTrue(!first.nextSnapshot().has("mods"), "a failed first listing leaves no baseline");
        PackChangeActivityScanner.Result second =
                PackChangeActivityScanner.scan(root, first.nextSnapshot(), 1_700_000_060L);
        assertTrue(second.events().isEmpty(), "the whole folder is not a flood of added jars");
        assertTrue(second.nextSnapshot().getAsJsonObject("mods").has("a.jar"));
        PackChangeActivityScanner.Result third =
                PackChangeActivityScanner.scan(root, second.nextSnapshot(), 1_700_000_120L);
        assertTrue(third.events().isEmpty());
    }

    @Test
    void emptyFirstListingIsABaselineAndLaterJarsAreAdded() throws Exception {
        // Ruling: a listing that worked and was empty is a true baseline, so jars that appear later are real adds.
        Path root = tempServerWithMods();
        PackChangeActivityScanner.Result first = PackChangeActivityScanner.scan(root, null, 1_700_000_000L);
        assertTrue(first.nextSnapshot().has("mods"), "an empty folder that listed fine is a baseline");
        assertTrue(first.events().isEmpty());
        Files.writeString(root.resolve("mods").resolve("a.jar"), "jar-bytes");
        PackChangeActivityScanner.Result second =
                PackChangeActivityScanner.scan(root, first.nextSnapshot(), 1_700_000_060L);
        assertEquals(1, second.events().size());
        assertEquals("mod_jar_added", second.events().get(0).get("type").getAsString());
    }

    @Test
    void configChangeIsSeenOnServerWithEmptyModsFolder() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods();
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        assertTrue(base.events().isEmpty());
        Files.writeString(cfg.resolve("foo.toml"), "x=2\n");
        Files.setLastModifiedTime(cfg.resolve("foo.toml"),
                java.nio.file.attribute.FileTime.fromMillis((t0 + 10) * 1000L));
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 10);
        assertEquals(1, r.events().size());
        assertEquals("config_changed", r.events().get(0).get("type").getAsString());
    }

    @Test
    void missingModsDirIsRemoval() throws Exception {
        Path root = tempServerWithMods("a.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, 1_700_000_000L);
        Files.delete(root.resolve("mods").resolve("a.jar"));
        Files.delete(root.resolve("mods"));
        PackChangeActivityScanner.Result r =
                PackChangeActivityScanner.scan(root, base.nextSnapshot(), 1_700_000_060L);
        assertEquals(1, r.events().size());
        assertEquals("mod_jar_removed", r.events().get(0).get("type").getAsString());
    }

    // ---- A3: content hash, boot re-saves, ignore list, jar updates ----

    private static void touch(Path file, long epochSec) throws Exception {
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(epochSec * 1000L));
    }

    @Test
    void resaveWithSameContentIsNotAChange() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        assertTrue(base.nextSnapshot().getAsJsonObject("configs").getAsJsonObject("config/foo.toml").has("hash"));

        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        touch(cfg.resolve("foo.toml"), t0 + 500);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 600);
        assertTrue(r.events().isEmpty(), "same content is no change: " + r.events());
        // The new time is kept, so the next scan stays quiet too.
        PackChangeActivityScanner.Result again = PackChangeActivityScanner.scan(root, r.nextSnapshot(), t0 + 700);
        assertTrue(again.events().isEmpty());
    }

    @Test
    void snapshotWithoutHashLearnsContentAndReportsNothing() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("foo.toml"), "x=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        JsonObject old = base.nextSnapshot().deepCopy();
        for (String k : old.getAsJsonObject("configs").keySet()) {
            old.getAsJsonObject("configs").getAsJsonObject(k).remove("hash");
        }
        Files.writeString(cfg.resolve("foo.toml"), "x=2\n");
        touch(cfg.resolve("foo.toml"), t0 + 500);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, old, t0 + 600);
        assertTrue(r.events().isEmpty(), "first scan on an old snapshot reports no config change");
        assertTrue(r.nextSnapshot().getAsJsonObject("configs").getAsJsonObject("config/foo.toml").has("hash"));
    }

    // Gate-fix, review S4: an unhashable file (binary, too big) is not read again while its size and time stand.
    @Test
    void anUnhashableConfigIsNotReadAgainWhileUnchanged() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Path bin = cfg.resolve("data.dat");
        Files.write(bin, new byte[] {1, 0, 2, 0});
        touch(bin, t0 - 100);
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        // Same size and time but readable text: if the scan read it again, it would get a hash.
        Files.writeString(bin, "abcd");
        touch(bin, t0 - 100);
        PackChangeActivityScanner.Result again = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 60);
        assertTrue(again.events().isEmpty());
        assertEquals("", again.nextSnapshot().getAsJsonObject("configs").getAsJsonObject("config/data.dat")
                .get("hash").getAsString());
    }

    // Gate-fix, review M1: a file that could not be hashed last time and is now edited text is a real change.
    @Test
    void anEditAfterAnUnhashableScanIsReported() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Path f = cfg.resolve("foo.toml");
        Files.write(f, new byte[] {1, 0, 2, 0});
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        Files.writeString(f, "x=1\n");
        touch(f, t0 + 500);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 600);
        assertEquals(1, r.events().size(), r.events().toString());
        assertEquals("config_changed", r.events().get(0).get("type").getAsString());
    }

    @Test
    void resavesAtStartFoldIntoOneLineAndChangedFilesStayOwn() throws Exception {
        long start = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        for (String n : new String[] {"a.toml", "b.toml", "c.toml", "real.toml"}) {
            Files.writeString(cfg.resolve(n), "k=1\n");
        }
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, start - 3600);
        for (String n : new String[] {"a.toml", "b.toml", "c.toml"}) {
            Files.writeString(cfg.resolve(n), "k=1\n");
            touch(cfg.resolve(n), start + 30);
        }
        Files.writeString(cfg.resolve("real.toml"), "k=2\n");
        touch(cfg.resolve("real.toml"), start + 31);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(
                root, base.nextSnapshot(), start + 120, start);
        assertEquals(2, r.events().size(), r.events().toString());
        JsonObject folded = r.events().stream()
                .filter(e -> "config_resaved".equals(e.get("type").getAsString())).findFirst().orElseThrow();
        assertEquals("Mods re-saved 3 config files at start, nothing changed", folded.get("detail").getAsString());
        assertEquals(3, folded.get("count").getAsInt());
        assertEquals(3, folded.getAsJsonArray("evidence").size());
        JsonObject own = r.events().stream()
                .filter(e -> "config_changed".equals(e.get("type").getAsString())).findFirst().orElseThrow();
        assertEquals("config/real.toml", own.get("detail").getAsString());
    }

    @Test
    void resaveLongAfterStartIsSilent() throws Exception {
        long start = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg);
        Files.writeString(cfg.resolve("a.toml"), "k=1\n");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, start);
        Files.writeString(cfg.resolve("a.toml"), "k=1\n");
        touch(cfg.resolve("a.toml"), start + 7200);
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(
                root, base.nextSnapshot(), start + 7300, start);
        assertTrue(r.events().isEmpty());
    }

    @Test
    void ignoredPathsAreNeverScanned() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("a.jar");
        Path cfg = root.resolve("config");
        Files.createDirectories(cfg.resolve("fancymenu/assets"));
        Files.writeString(cfg.resolve("fml.toml"), "a=1\n");
        Files.writeString(cfg.resolve("fancymenu/assets/x.txt"), "a=1\n");
        Files.writeString(cfg.resolve("xaerominimap-common.txt.backup0"), "a=1\n");
        Files.writeString(cfg.resolve("keep.toml"), "a=1\n");
        var ignore = java.util.List.of("config/fml.toml", "config/fancymenu/assets/**", "**/*.backup*");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(
                root, null, t0, java.nio.file.Files::list, 0L, ignore);
        var cfgs = base.nextSnapshot().getAsJsonObject("configs");
        assertTrue(cfgs.has("config/keep.toml"));
        assertTrue(!cfgs.has("config/fml.toml"));
        assertTrue(!cfgs.has("config/fancymenu/assets/x.txt"));
        assertTrue(!cfgs.has("config/xaerominimap-common.txt.backup0"));
    }

    @Test
    void shippedIgnoreListHoldsTheKnownNoisyFiles() {
        var items = PackChangeActivityScanner.ignoreFromRulebook();
        assertTrue(items.contains("config/fml.toml"), items.toString());
        assertTrue(items.stream().anyMatch(i -> i.startsWith("config/fancymenu/assets")));
    }

    @Test
    void removedAndAddedJarWithSameBaseNameIsOneUpdate() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("watchtower-neoforge-1.0.0-beta.1+mc1.21.jar", "other-1.0.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        Files.delete(root.resolve("mods").resolve("watchtower-neoforge-1.0.0-beta.1+mc1.21.jar"));
        Files.writeString(root.resolve("mods").resolve("watchtower-neoforge-1.0.0-beta.2+mc1.21.jar"), "new");
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 60);
        assertEquals(1, r.events().size(), r.events().toString());
        JsonObject e = r.events().get(0);
        assertEquals("mod_jar_updated", e.get("type").getAsString());
        assertEquals("watchtower-neoforge 1.0.0-beta.1 → 1.0.0-beta.2", e.get("detail").getAsString());
        assertEquals("watchtower-neoforge-1.0.0-beta.2+mc1.21.jar", e.get("path").getAsString());
    }

    @Test
    void differentBaseNamesStayAddedAndRemoved() throws Exception {
        long t0 = 1_700_000_000L;
        Path root = tempServerWithMods("alpha-1.0.jar");
        PackChangeActivityScanner.Result base = PackChangeActivityScanner.scan(root, null, t0);
        Files.delete(root.resolve("mods").resolve("alpha-1.0.jar"));
        Files.writeString(root.resolve("mods").resolve("beta-1.0.jar"), "new");
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(root, base.nextSnapshot(), t0 + 60);
        assertEquals(2, r.events().size());
        assertTrue(r.events().stream().anyMatch(e -> "mod_jar_added".equals(e.get("type").getAsString())));
        assertTrue(r.events().stream().anyMatch(e -> "mod_jar_removed".equals(e.get("type").getAsString())));
    }

    @Test
    void splitsJarNamesAndTrimsSharedVersionParts() {
        assertEquals("create", PackChangeActivityScanner.splitJarName("create-1.21.1-6.0.8.jar")[0]);
        assertEquals("1.21.1-6.0.8", PackChangeActivityScanner.splitJarName("create-1.21.1-6.0.8.jar")[1]);
        assertEquals(null, PackChangeActivityScanner.splitJarName("nover.jar"));
        var t = PackChangeActivityScanner.trimVersions("1.21.1-6.0.8", "1.21.1-6.1.0");
        assertEquals("6.0.8", t[0]);
        assertEquals("6.1.0", t[1]);
    }
}
