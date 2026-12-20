package dev.mcstatus.watchtower.core.rulebook;

import java.util.List;

/** A loaded rulebook and everything the loader had to say about it. */
public record LoadResult(Rulebook book, List<Diagnostic> diagnostics) {
    public LoadResult {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
