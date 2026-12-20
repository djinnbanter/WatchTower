package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.analyze.TechModHints;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Every limit and list name the Java code reads must exist in the built-in book. A missing one turns a rule off. */
class LimitNamesExistTest {

    private static final Pattern NAME = Pattern.compile("\"(limit\\.[a-z0-9_.]*[a-z0-9_]|list\\.mods\\.[a-z0-9_]+)\"");

    private static Path root() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("watchtower-core")) ? here : here.getParent();
    }

    @Test
    void everyNameReadInMainSourcesIsInTheBuiltInBook() throws IOException {
        Rulebook book = RulebookService.builtinBook();
        Path root = root();
        List<String> problems = new ArrayList<>();
        int seen = 0;
        for (String module : List.of("watchtower-core", "watchtower-neoforge-common", "watchtower-cli")) {
            Path dir = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    Matcher m = NAME.matcher(Files.readString(f));
                    while (m.find()) {
                        seen++;
                        String name = m.group(1);
                        boolean ok = name.startsWith("list.")
                                ? book.lists().containsKey(name)
                                : book.limitDefs().containsKey(name);
                        if (!ok) {
                            problems.add(name + " in " + root.relativize(f));
                        }
                    }
                }
            }
        }
        assertTrue(seen > 20, "the scan found too few names (" + seen + "), the path is wrong");
        assertEquals(List.of(), new ArrayList<>(new TreeSet<>(problems)),
                "names read in main code but missing from the built-in book");
    }

    private static LimitResolver techList(List<String> ids) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        Map<String, List<String>> lists = new LinkedHashMap<>(b.lists());
        lists.put("list.mods.tech", ids);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, lists, b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    @Test
    void techCardIdsDoNotDependOnListOrder() {
        LimitResolver reordered = techList(List.of("ae2", "create", "kubejs"));
        assertEquals("kubejs", TechModHints.kubejsScript(reordered).modId());
        assertEquals("create", TechModHints.createContraption(reordered).modId());
        assertEquals("ae2", TechModHints.ae2Grid(reordered).modId());
    }

    @Test
    void techCardIdIsEmptyWhenTheListLacksIt() {
        LimitResolver missing = techList(List.of("kubejs", "ae2"));
        assertEquals("kubejs", TechModHints.kubejsScript(missing).modId());
        assertEquals("", TechModHints.createContraption(missing).modId());
        assertEquals("ae2", TechModHints.ae2Grid(missing).modId());
    }
}
