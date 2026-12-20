package dev.mcstatus.watchtower.core.tools;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Build-time tool: checks the repo's {@code rulebook/} folder, runs every rule's own {@code tests:}, and
 * packs the result into {@code rulebook/builtin.json.gz} inside the core jar. Lives outside the
 * {@code core.rulebook} package so that package keeps its no-disk rule. Not used at run time.
 *
 * <p>Usage: {@code BundleRulebookMain <rulebook folder> <output .json.gz>}. Exit 0 when the bundle was
 * written, 1 on any ERROR or failing rule test (nothing is written then), 2 on wrong arguments.
 */
public final class BundleRulebookMain {

    private BundleRulebookMain() {}

    /** Returns 0 when the bundle was written, 1 when any ERROR or failing rule test stopped it. */
    public static int run(Path folder, Path outGz) {
        LoadResult result = RulebookLoader.bundleFolder(folder, outGz);
        int errors = 0;
        for (Diagnostic d : result.diagnostics()) {
            // The loader only warns about an unknown fact (so downloaded books skip the rule). The built-in
            // book must not lose a rule that way, so here it stops the build.
            boolean unknownFact = d.level() == Diagnostic.Level.WARNING
                    && d.message() != null && d.message().startsWith(Diagnostic.UNKNOWN_FACT);
            if (d.level() == Diagnostic.Level.ERROR || unknownFact) {
                errors++;
            }
            System.err.println(format(d));
        }
        if (errors > 0) {
            try {
                Files.deleteIfExists(outGz);
            } catch (IOException e) {
                System.err.println("The old bundle file " + outGz + " could not be removed: " + e.getMessage());
            }
            System.err.println("Rulebook bundle NOT written: " + errors + " error" + (errors == 1 ? "" : "s") + ".");
            return 1;
        }
        System.out.println("Rulebook bundle written: " + outGz + " (" + result.book().rules().size() + " rules).");
        return 0;
    }

    private static String format(Diagnostic d) {
        String where = d.file() == null || d.file().isEmpty() ? "rulebook" : d.file();
        if (d.line() > 0) {
            where += ":" + d.line();
        }
        return where + ": " + d.level() + ": " + d.message();
    }

    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: BundleRulebookMain <rulebook folder> <output .json.gz>");
            System.exit(2);
            return;
        }
        System.exit(run(Path.of(args[0]), Path.of(args[1])));
    }
}
