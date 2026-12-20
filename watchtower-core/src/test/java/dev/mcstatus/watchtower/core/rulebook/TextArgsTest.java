package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sprint R8: each text/*.yaml entry declares its args, and the loader checks the placeholders against them. */
class TextArgsTest {

    @TempDir
    Path root;

    private LoadResult load(String yaml) throws IOException {
        Files.createDirectories(root.resolve("rules"));
        Files.createDirectories(root.resolve("text"));
        Files.writeString(root.resolve("text/a.yaml"), yaml);
        return RulebookLoader.loadFolder(root, Source.OFFICIAL);
    }

    private static List<String> errors(LoadResult r) {
        return r.diagnostics().stream().filter(d -> d.level() == Level.ERROR).map(Diagnostic::message).toList();
    }

    @Test
    void goodEntryLoadsWithoutFactNames() throws IOException {
        LoadResult r = load("""
                - name: text.test.good
                  args: [count, who]
                  text: "{who} saw {count:int} crashes."
                - name: text.test.plain
                  text: "No placeholders."
                """);
        assertEquals(List.of(), errors(r));
        assertEquals("{who} saw {count:int} crashes.", r.book().text().get("text.test.good"));
        assertEquals("No placeholders.", r.book().text().get("text.test.plain"));
    }

    @Test
    void undeclaredPlaceholderIsAnError() throws IOException {
        List<String> e = errors(load("""
                - name: text.test.bad
                  args: [count]
                  text: "{count} and {other}"
                """));
        assertEquals(1, e.size(), e.toString());
        assertTrue(e.get(0).contains("{other}") && e.get(0).contains("text.test.bad"), e.get(0));
    }

    @Test
    void declaredArgNeverUsedIsAnError() throws IOException {
        List<String> e = errors(load("""
                - name: text.test.bad
                  args: [count, extra]
                  text: "{count}"
                """));
        assertEquals(1, e.size(), e.toString());
        assertTrue(e.get(0).contains("'extra'"), e.get(0));
    }

    @Test
    void entryWithPlaceholderAndNoArgsIsAnError() throws IOException {
        assertEquals(List.of("Text 'text.test.bad' uses {count} but 'args' does not list it."), errors(load("""
                - name: text.test.bad
                  text: "{count}"
                """)));
    }

    @Test
    void argsMustBeAList() throws IOException {
        assertEquals(List.of("Text 'text.test.bad' needs 'args' as a list of names."), errors(load("""
                - name: text.test.bad
                  args: count
                  text: "{count}"
                """)));
    }

    @Test
    void bundleKeepsArgsAndOldBundleStillLoads() throws IOException {
        Files.writeString(root.resolve("rulebook.yaml"), "id: t\nversion: \"1\"\n");
        Files.createDirectories(root.resolve("rules"));
        Files.createDirectories(root.resolve("text"));
        Files.writeString(root.resolve("text/a.yaml"), """
                - name: text.test.good
                  args: [count]
                  text: "{count:int} crashes"
                """);
        Path gz = root.resolve("out.gz");
        LoadResult packed = RulebookLoader.bundleFolder(root, gz);
        assertEquals(List.of(), errors(packed));
        LoadResult back = RulebookLoader.loadBundle(Files.newInputStream(gz), Source.OFFICIAL);
        assertEquals(List.of(), errors(back));
        assertEquals("{count:int} crashes", back.book().text().get("text.test.good"));

        // An old bundle has no textArgs: header text there still gets the fact-name check.
        byte[] old = RulebookBundleWriter.write(new RulebookBundleWriter.Header("t", "1", null, null,
                java.util.Map.of("k", "{no.such.fact}")), List.of());
        assertFalse(errors(RulebookLoader.loadBundle(new ByteArrayInputStream(old), Source.OFFICIAL)).isEmpty());
    }

    @Test
    void bundleWithBadArgsIsRefused() {
        byte[] bad = RulebookBundleWriter.write(new RulebookBundleWriter.Header("t", "1", null, null,
                java.util.Map.of("k", "{a}"), "", "", null, java.util.Map.of("k", List.of("b"))), List.of());
        assertEquals(2, errors(RulebookLoader.loadBundle(new ByteArrayInputStream(bad), Source.OFFICIAL)).size());
    }

    @Test
    void duplicateArgIsAnError() throws IOException {
        List<String> e = errors(load("""
                - name: text.test.bad
                  args: [count, count]
                  text: "{count}"
                """));
        assertTrue(e.stream().anyMatch(m -> m.contains("twice")), e.toString());
    }

    @Test
    void nonPlainArgNameIsAnError() throws IOException {
        List<String> e = errors(load("""
                - name: text.test.bad
                  args: [[count], ""]
                  text: "{count}"
                """));
        assertTrue(e.stream().anyMatch(m -> m.contains("must be a plain name")), e.toString());
    }

    @Test
    void bundleWithoutArgsHasNoTextArgsKey() throws IOException {
        byte[] packed = RulebookBundleWriter.write(new RulebookBundleWriter.Header("t", "1", null, null,
                java.util.Map.of("k", "words")), List.of());
        String json;
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(packed))) {
            json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertFalse(json.contains("textArgs"), json);
    }
}
