package dev.mcstatus.watchtower.core.tools;

import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleIdMigration;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookSchema;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Build-time check of rule ids in the repo's {@code rulebook/} folder. It fails when a rule id breaks the
 * id grammar, when a right-hand side of {@code id-map.tsv} is not a valid id, or when an id listed in
 * {@code shipped-ids.txt} has left the book without a rule naming it under {@code replaces}. Lives outside
 * {@code core.rulebook} so that package keeps its no-disk rule. Not used at run time.
 *
 * <p>Legacy ids such as {@code create-contraption-npe} may stay in {@code shipped-ids.txt} because a rule
 * lists them under {@code replaces}; lines starting with {@code #} are comments.
 *
 * <p>Usage: {@code RulebookIdCheck [--update] <rulebook folder>}. Exit 0 on a pass, 1 on any problem.
 * {@code --update} adds the ids that are in the book but not yet in {@code shipped-ids.txt}, then checks.
 */
public final class RulebookIdCheck {

    static final String SHIPPED_FILE = "shipped-ids.txt";
    static final String ID_MAP_FILE = "id-map.tsv";

    private RulebookIdCheck() {}

    /** Every problem found, in plain words. Empty means the check passes. */
    public static List<String> problems(Path rulebookDir) {
        return problems(rulebookDir, rulebookDir.resolve(SHIPPED_FILE));
    }

    /**
     * Same, with the shipped-id list at another path. Rule files in the old crash-pack format (a top-level
     * {@code schema_version}) are not read as new-format rules.
     */
    public static List<String> problems(Path rulebookDir, Path shippedFile) {
        List<String> out = new ArrayList<>();
        LoadResult loaded = RulebookLoader.loadFolder(rulebookDir, Source.BUILTIN, p -> !isOldFormat(p));
        for (Diagnostic d : loaded.diagnostics()) {
            if (d.level() == Diagnostic.Level.ERROR) {
                out.add((d.file() == null || d.file().isEmpty() ? "rulebook" : d.file()) + ": " + d.message());
            }
        }
        Set<String> present = new LinkedHashSet<>();
        Set<String> replaced = new LinkedHashSet<>();
        for (Rule r : loaded.book().rules()) {
            if (!RulebookSchema.isValidRuleId(r.id())) {
                out.add("Rule id '" + r.id() + "' does not follow the id grammar (area.group.name).");
            }
            present.add(r.id());
            replaced.addAll(r.replaces());
            if (r.id().startsWith("issue.")) {
                for (String old : r.replaces()) {
                    if (IssueIdMoves.owns(old)) {
                        out.add("Rule " + r.id() + " lists '" + old + "' under 'replaces', but the issue id carry "
                                + "already moves that id. Remove it from 'replaces'.");
                    }
                }
            }
        }
        Path map = rulebookDir.resolve(ID_MAP_FILE);
        if (Files.isRegularFile(map)) {
            try (InputStream in = Files.newInputStream(map)) {
                // Left sides are free text (patterns, bare words). Only the right side must be a rule id.
                for (Map.Entry<String, String> e : RuleIdMigration.readIdMap(in).entrySet()) {
                    if (!RulebookSchema.isValidRuleId(e.getValue())) {
                        out.add(ID_MAP_FILE + ": '" + e.getKey() + "' maps to '" + e.getValue()
                                + "', which is not a valid rule id.");
                    }
                }
            } catch (IOException e) {
                out.add(ID_MAP_FILE + " could not be read: " + e.getMessage());
            }
        }
        for (String id : shippedIdsFrom(shippedFile, out)) {
            if (!present.contains(id) && !replaced.contains(id) && !IssueIdMoves.owns(id)) {
                out.add("The shipped id '" + id + "' is gone and no rule names it under 'replaces' and the issue id carry does not move it. "
                        + "Add 'replaces: " + id + "' to the rule that took its place.");
            }
        }
        return out;
    }

    /** True when the file is an old-format crash pack: a top-level mapping with {@code schema_version}. */
    public static boolean isOldFormat(Path file) {
        try {
            if (Files.size(file) > 1024 * 1024) {
                return false;
            }
            Object doc = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(
                    new org.yaml.snakeyaml.LoaderOptions())).load(Files.readString(file, StandardCharsets.UTF_8));
            return doc instanceof Map<?, ?> m && m.containsKey("schema_version");
        } catch (IOException | RuntimeException | StackOverflowError e) {
            return false;
        }
    }

    private static List<String> shippedIds(Path rulebookDir, List<String> problems) {
        return shippedIdsFrom(rulebookDir.resolve(SHIPPED_FILE), problems);
    }

    private static List<String> shippedIdsFrom(Path file, List<String> problems) {
        List<String> ids = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            problems.add(SHIPPED_FILE + " is missing (" + file + ").");
            return ids;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String s = line.strip();
                if (!s.isEmpty() && !s.startsWith("#")) {
                    ids.add(s);
                }
            }
        } catch (IOException e) {
            problems.add(SHIPPED_FILE + " could not be read: " + e.getMessage());
        }
        return ids;
    }

    /** Adds the ids now in the book to shipped-ids.txt, sorted, and keeps every id already there. */
    static void update(Path rulebookDir) throws IOException {
        LoadResult loaded = RulebookLoader.loadFolder(rulebookDir, Source.BUILTIN);
        Set<String> all = new TreeSet<>(shippedIds(rulebookDir, new ArrayList<>()));
        for (Rule r : loaded.book().rules()) {
            all.add(r.id());
        }
        // Comment lines stay at the top of the file.
        StringBuilder out = new StringBuilder();
        Path file = rulebookDir.resolve(SHIPPED_FILE);
        if (Files.isRegularFile(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.strip().startsWith("#")) {
                    out.append(line).append('\n');
                }
            }
        }
        out.append(String.join("\n", all)).append('\n');
        SafeFiles.writeString(file, out.toString());
    }

    public static void main(String[] args) {
        boolean update = false;
        Path dir = null;
        for (String a : args) {
            if ("--update".equals(a)) {
                update = true;
            } else if (dir == null) {
                dir = Path.of(a);
            }
        }
        if (dir == null) {
            System.err.println("Usage: RulebookIdCheck [--update] <rulebook folder>");
            System.exit(2);
            return;
        }
        try {
            if (update) {
                update(dir);
            }
        } catch (IOException e) {
            System.err.println("shipped-ids.txt could not be updated: " + e.getMessage());
            System.exit(1);
            return;
        }
        List<String> problems = problems(dir);
        problems.forEach(p -> System.err.println("checkRulebookIds: " + p));
        if (!problems.isEmpty()) {
            System.err.println("checkRulebookIds: " + problems.size() + " problem"
                    + (problems.size() == 1 ? "" : "s") + ".");
            System.exit(1);
            return;
        }
        System.out.println("checkRulebookIds: rule ids are fine.");
        System.exit(0);
    }
}
