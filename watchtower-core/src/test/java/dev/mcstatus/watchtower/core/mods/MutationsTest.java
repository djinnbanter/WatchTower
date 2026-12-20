package dev.mcstatus.watchtower.core.mods;

import dev.mcstatus.watchtower.core.TestLinks;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MutationsTest {

    private static Path mods(Path root) throws Exception {
        return Files.createDirectories(root.resolve("mods"));
    }

    @Test
    void jarInsideAllowed(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Path jar = Files.writeString(mods.resolve("create-1.0.jar"), "x");
        Path off = Files.writeString(mods.resolve("lithium-1.0.jar.disabled"), "x");
        assertTrue(Mutations.allowed(jar, mods).ok());
        assertTrue(Mutations.allowed(off, mods).ok());
        // a file about to be written (install) is judged by the folder it lands in
        assertTrue(Mutations.allowed(mods.resolve("new-mod-2.0.jar"), mods).ok());
    }

    @Test
    void outsideModsRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Path elsewhere = Files.writeString(root.resolve("other.jar"), "x");
        var d = Mutations.allowed(elsewhere, mods);
        assertFalse(d.ok());
        assertEquals(Mutations.OUTSIDE_MODS, d.code());
        assertFalse(d.message().isBlank());
        // the mods folder itself is not a jar to change
        assertFalse(Mutations.allowed(mods, mods).ok());
    }

    @Test
    void dotDotRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Files.writeString(root.resolve("secret.jar"), "x");
        var d = Mutations.allowed(mods.resolve("..").resolve("secret.jar"), mods);
        assertFalse(d.ok());
        assertEquals(Mutations.OUTSIDE_MODS, d.code());
    }

    @Test
    void symlinkOutRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.writeString(outside.resolve("evil.jar"), "x");
        Path link = TestLinks.dirLink(mods.resolve("linked"), outside);
        var d = Mutations.allowed(link.resolve("evil.jar"), mods);
        assertFalse(d.ok());
        assertEquals(Mutations.OUTSIDE_MODS, d.code());
    }

    @Test
    void watchtowerJarRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        // by its file name
        Path named = Files.writeString(mods.resolve("watchtower-neoforge-1.2.0+mc1.21.jar"), "x");
        var byName = Mutations.allowed(named, mods);
        assertFalse(byName.ok());
        assertEquals(Mutations.WATCHTOWER_JAR, byName.code());
        // renamed, but its mod file says watchtower
        Path renamed = mods.resolve("totally-different.jar");
        try (OutputStream out = Files.newOutputStream(renamed); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write("[[mods]]\nmodId = \"watchtower\"\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertEquals(Mutations.WATCHTOWER_JAR, Mutations.allowed(renamed, mods).code());
        // an ordinary mod jar is fine
        assertTrue(Mutations.allowed(Files.writeString(mods.resolve("create.jar"), "x"), mods).ok());
    }

    @Test
    void nonJarRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        var d = Mutations.allowed(Files.writeString(mods.resolve("notes.txt"), "x"), mods);
        assertFalse(d.ok());
        assertEquals(Mutations.NOT_A_JAR, d.code());
        assertFalse(Mutations.allowed(Files.writeString(mods.resolve("a.jar.bak"), "x"), mods).ok());
    }

    private static String say(String key) {
        return RulebookText.say(key, RulebookText.values());
    }

    @Test
    void refusalWordsComeFromTheRulebook(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        var outside = Mutations.allowed(Files.writeString(root.resolve("other.jar"), "x"), mods);
        var notJar = Mutations.allowed(Files.writeString(mods.resolve("notes.txt"), "x"), mods);
        var self = Mutations.allowed(Files.writeString(mods.resolve("watchtower-1.jar"), "x"), mods);
        var unreadable = Mutations.allowed(null, mods);
        for (var pair : new Object[][] {
                {outside, "text.mods.mutation.outside"}, {notJar, "text.mods.mutation.not_a_jar"},
                {self, "text.mods.mutation.own_jar"}, {unreadable, "text.mods.mutation.unreadable"}}) {
            var d = (Mutations.Decision) pair[0];
            String key = (String) pair[1];
            assertNotEquals(key, say(key), key + " must exist in rulebook/text");
            assertEquals(say(key), d.message());
        }
    }

    @Test
    void fileSymlinkOutRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Path outside = Files.createDirectories(root.resolve("outside"));
        Path evil = Files.writeString(outside.resolve("evil.jar"), "x");
        Path link = mods.resolve("innocent.jar");
        try {
            Files.createSymbolicLink(link, evil);
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException e) {
            Assumptions.abort("SKIPPED: the OS refused to create a file symlink (" + e + ")");
        }
        var d = Mutations.allowed(link, mods);
        assertFalse(d.ok());
        assertEquals(Mutations.OUTSIDE_MODS, d.code());
    }

    @Test
    void danglingSymlinkRefused(@TempDir Path root) throws Exception {
        Path mods = mods(root);
        Path outsideTarget = root.resolve("outside").resolve("gone.jar");
        Path insideTarget = mods.resolve("not-yet.jar");
        Path outLink = mods.resolve("out.jar");
        Path inLink = mods.resolve("in.jar");
        try {
            Files.createDirectories(outsideTarget.getParent());
            Files.createSymbolicLink(outLink, outsideTarget);
            Files.createSymbolicLink(inLink, insideTarget);
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException e) {
            Assumptions.abort("SKIPPED: the OS refused to create a file symlink (" + e + ")");
        }
        // A write through it would land outside mods/.
        var out = Mutations.allowed(outLink, mods);
        assertFalse(out.ok());
        assertEquals(Mutations.OUTSIDE_MODS, out.code());
        // A link that goes nowhere is never "a file about to be written", even when it points inside mods/.
        var in = Mutations.allowed(inLink, mods);
        assertFalse(in.ok());
        assertEquals(Mutations.UNREADABLE, in.code());
    }

    @Test
    void modsPathInOtherCaseStillInsideOnWindows(@TempDir Path root) throws Exception {
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"),
                "SKIPPED: case-insensitive paths are a Windows rule");
        Path mods = mods(root);
        Path jar = Files.writeString(mods.resolve("Create-1.0.jar"), "x");
        Path shouty = root.resolve("MODS").resolve("CREATE-1.0.JAR");
        assertTrue(Files.exists(shouty), "the file system treats the two spellings as one file");
        assertTrue(Mutations.allowed(shouty, mods).ok(), "same file, different case, is inside mods/");
        assertTrue(Mutations.allowed(jar, root.resolve("MODS")).ok(), "mods folder named in another case");
        assertTrue(Mutations.allowed(root.resolve("MODS").resolve("New-Mod.JAR"), mods).ok(), "a new file too");
        // and WatchTower's own jar cannot hide behind capitals
        Path own = Files.writeString(mods.resolve("watchtower-1.jar"), "x");
        assertEquals(Mutations.WATCHTOWER_JAR,
                Mutations.allowed(root.resolve("MODS").resolve("WATCHTOWER-1.JAR"), mods).code());
        assertTrue(Files.exists(own));
    }

    @Test
    void ioReasonKeepsOnlyTheFileName() {
        String winMsg = Mutations.ioReason(new java.io.IOException("C:\\Users\\bob\\srv\\mods\\foo.jar: Access is denied"));
        assertFalse(winMsg.contains("C:"), winMsg);
        assertFalse(winMsg.contains("bob"), winMsg);
        assertTrue(winMsg.contains("foo.jar"), winMsg);
        String unixMsg = Mutations.ioReason(new java.io.IOException("/home/mc/server/mods/foo.jar (Permission denied)"));
        assertFalse(unixMsg.contains("/home"), unixMsg);
        assertTrue(unixMsg.contains("foo.jar"), unixMsg);
        String fsMsg = Mutations.ioReason(new java.nio.file.AccessDeniedException("C:\\srv\\mods\\foo.jar"));
        assertFalse(fsMsg.contains("srv"), fsMsg);
        assertTrue(fsMsg.contains("foo.jar"), fsMsg);
        assertFalse(Mutations.ioReason(new java.io.IOException((String) null)).isBlank());
        assertFalse(Mutations.stripPaths("see D:\\a b\\c\\x.jar and /var/lib/x/y.jar now").contains("lib"));
    }
}
