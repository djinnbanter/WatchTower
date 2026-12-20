package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookBundleLimitsTest {

    @TempDir
    Path root;

    private void write(String rel, String text) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    private void header() throws IOException {
        write("rulebook.yaml", "id: t\nversion: \"1\"\nlimits:\n  limit.plain: 7\n");
        Files.createDirectories(root.resolve("rules"));
    }

    private static boolean hasError(LoadResult r) {
        return r.diagnostics().stream().anyMatch(d -> d.level() == Level.ERROR);
    }

    @Test
    void folderReadsLimitListAndTextFiles() throws IOException {
        header();
        write("limits/disk.yaml", """
                - name: limit.band.disk_pct.danger
                  value: 85
                  conf: DISK_DANGER_PCT
                  display: true
                  min: 1
                  max: 99
                """);
        write("lists/mods.yaml", "- name: list.mods.library\n  items: [a, b]\n");
        write("text/crash.yaml", "- name: crash.mod.runtime.title\n  text: Mod crashed\n");
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertFalse(hasError(r), r.diagnostics().toString());
        Rulebook b = r.book();
        LimitDef d = b.limitDefs().get("limit.band.disk_pct.danger");
        assertEquals(new LimitDef(85, "DISK_DANGER_PCT", true, 1.0, 99.0), d);
        assertEquals(85L, b.limits().get("limit.band.disk_pct.danger"));
        assertEquals(List.of("a", "b"), b.lists().get("list.mods.library"));
        assertEquals("Mod crashed", b.text().get("crash.mod.runtime.title"));
        assertEquals(Source.LOCAL, b.limitSources().get("limit.band.disk_pct.danger"));
        // The number-only header limit still loads, with no metadata.
        LimitDef plain = b.limitDefs().get("limit.plain");
        assertEquals(new LimitDef(7, null, false, null, null), plain);
    }

    @Test
    void valueOutsideOwnRangeIsAnError() throws IOException {
        header();
        write("limits/disk.yaml", "- name: limit.x\n  value: 120\n  min: 1\n  max: 99\n");
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertTrue(hasError(r));
    }

    private void assertError(String contains) {
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertTrue(r.diagnostics().stream().anyMatch(d -> d.level() == Level.ERROR
                && d.message().contains(contains)), "expected ERROR containing '" + contains + "' in "
                + r.diagnostics());
    }

    @Test
    void unknownLimitKeyIsAnError() throws IOException {
        header();
        write("limits/a.yaml", "- name: limit.x\n  value: 1\n  bogus: 2\n");
        assertError("Unknown key 'bogus'");
    }

    @Test
    void duplicateNameAcrossFilesAndHeaderIsAnError() throws IOException {
        header();
        write("limits/a.yaml", "- name: limit.x\n  value: 1\n");
        write("limits/b.yaml", "- name: limit.x\n  value: 2\n");
        assertError("The limit 'limit.x' is already defined");
        write("limits/b.yaml", "- name: limit.plain\n  value: 2\n");
        Files.delete(root.resolve("limits/a.yaml"));
        assertError("The limit 'limit.plain' is already defined");
    }

    @Test
    void minAboveMaxIsAnError() throws IOException {
        header();
        write("limits/a.yaml", "- name: limit.x\n  value: 5\n  min: 10\n  max: 2\n");
        assertError("min 10 above max 2");
    }

    @Test
    void valueOutsideOwnRangeGivesRangeFinding() throws IOException {
        header();
        write("limits/a.yaml", "- name: limit.x\n  value: 0\n  min: 1\n  max: 99\n");
        assertError("Limit 'limit.x' is 0, which is outside its own range from 1 to 99");
    }

    @Test
    void wrongConfAndDisplayTypesAreErrors() throws IOException {
        header();
        write("limits/a.yaml", "- name: limit.x\n  value: 1\n  conf: [a, b]\n");
        assertError("'conf' must be a setting name");
        write("limits/a.yaml", "- name: limit.x\n  value: 1\n  display: maybe\n");
        assertError("'display' must be true or false");
    }

    @Test
    void bundleKeepsLimitsListsText() throws IOException {
        header();
        write("limits/disk.yaml", """
                - name: limit.band.disk_pct.danger
                  value: 85
                  conf: DISK_DANGER_PCT
                  min: 1
                  max: 99
                """);
        write("lists/mods.yaml", "- name: list.mods.library\n  items: [a, b]\n");
        write("text/crash.yaml", "- name: crash.mod.runtime.title\n  text: Mod crashed\n");
        Path out = root.resolve("out/rulebook.json.gz");
        LoadResult packed = RulebookLoader.bundleFolder(root, out);
        assertFalse(hasError(packed), packed.diagnostics().toString());
        LoadResult back;
        try (InputStream in = Files.newInputStream(out)) {
            back = RulebookLoader.loadBundle(in, Source.OFFICIAL);
        }
        assertFalse(hasError(back), back.diagnostics().toString());
        Rulebook a = packed.book();
        Rulebook b = back.book();
        assertEquals(a.limits(), b.limits());
        assertEquals(a.lists(), b.lists());
        assertEquals(a.text(), b.text());
        assertEquals(a.limitDefs(), b.limitDefs());
        assertEquals(Source.OFFICIAL, b.limitSources().get("limit.band.disk_pct.danger"));
    }

    @Test
    void bundleWithoutMetaKeepsOldShapeAndOldReaderStillWorks() {
        byte[] bytes = RulebookBundleWriter.write(new RulebookBundleWriter.Header("t", "1", Map.of("n", 3),
                Map.of(), Map.of()), List.of());
        assertFalse(RulebookBundleWriter.json(new RulebookBundleWriter.Header("t", "1", Map.of("n", 3), Map.of(),
                Map.of()), List.of()).has("limitMeta"));
        LoadResult r = RulebookLoader.loadBundle(new java.io.ByteArrayInputStream(bytes), Source.OFFICIAL);
        assertEquals(3.0, r.book().limitDefs().get("n").value());
        assertNull(r.book().limitDefs().get("n").conf());
    }
}
