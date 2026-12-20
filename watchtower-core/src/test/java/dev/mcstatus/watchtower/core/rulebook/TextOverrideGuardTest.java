package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sprint R8 final fix: a local or official text override cannot use a slot Java does not fill. */
class TextOverrideGuardTest {

    private static final String ID = "text.test.stale";

    @TempDir
    Path tmp;

    private LoadResult folder(String name, Source source, String yaml) throws IOException {
        Path root = tmp.resolve(name);
        Files.createDirectories(root.resolve("rules"));
        Files.createDirectories(root.resolve("text"));
        Files.writeString(root.resolve("text/a.yaml"), yaml);
        return RulebookLoader.loadFolder(root, source);
    }

    private Rulebook builtinBook() throws IOException {
        return folder("builtin", Source.BUILTIN, """
                - name: text.test.stale
                  args: [hours]
                  text: "Stale for {hours:int} hours."
                """).book();
    }

    private static List<String> warnings(Runnable work) {
        Logger log = Logger.getLogger(RulebookSources.class.getName());
        List<String> seen = new java.util.ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) {
                    seen.add(r.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        log.addHandler(h);
        try {
            work.run();
        } finally {
            log.removeHandler(h);
        }
        return seen;
    }

    @Test
    void declaredArgsSurviveLoad() throws IOException {
        assertEquals(List.of("hours"), builtinBook().textArgs().get(ID));
    }

    @Test
    void overrideWithWrongSlotKeepsBuiltinWords() throws IOException {
        Rulebook builtin = builtinBook();
        Rulebook local = folder("local", Source.LOCAL, """
                - name: text.test.stale
                  args: [hour]
                  text: "Old for {hour} hours."
                """).book();
        assertEquals("Old for {hour} hours.", local.text().get(ID));
        Rulebook[] merged = new Rulebook[1];
        List<String> warns = warnings(() -> merged[0] = RulebookSources.merge(builtin, local, Switches.none()));
        assertEquals("Stale for {hours:int} hours.", merged[0].text().get(ID));
        assertEquals(Source.BUILTIN, merged[0].textSources().get(ID));
        assertEquals(1, warns.size(), warns.toString());
        assertTrue(warns.get(0).contains(ID) && warns.get(0).contains("{hour}"), warns.get(0));
    }

    @Test
    void overrideWithSameSlotWins() throws IOException {
        Rulebook local = folder("local", Source.LOCAL, """
                - name: text.test.stale
                  args: [hours]
                  text: "Nothing new for {hours} hours."
                """).book();
        Rulebook merged = RulebookSources.merge(builtinBook(), local, Switches.none());
        assertEquals("Nothing new for {hours} hours.", merged.text().get(ID));
        assertEquals(Source.OFFICIAL, merged.textSources().get(ID));
    }

    @Test
    void overrideWithFewerSlotsWins() throws IOException {
        Rulebook local = folder("local", Source.LOCAL, """
                - name: text.test.stale
                  text: "Stale."
                """).book();
        assertEquals("Stale.", RulebookSources.merge(builtinBook(), local, Switches.none()).text().get(ID));
    }

    @Test
    void localEntryWithArgsErrorIsDroppedAndBuiltinWordsStay() throws IOException {
        LoadResult local = folder("local", Source.LOCAL, """
                - name: text.test.stale
                  text: "Old for {hours} hours."
                """);
        assertTrue(local.diagnostics().stream().anyMatch(d -> d.level() == Level.ERROR));
        assertFalse(local.book().text().containsKey(ID));
        Rulebook merged = RulebookSources.merge(builtinBook(), local.book(), Switches.none());
        assertEquals("Stale for {hours:int} hours.", merged.text().get(ID));
    }
}
