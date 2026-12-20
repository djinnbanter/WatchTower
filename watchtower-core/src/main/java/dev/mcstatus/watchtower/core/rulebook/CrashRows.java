package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonObject;

import java.util.Set;

/**
 * One crash row being built, plus the rule ids the old crash rules already handled (converted old packs).
 * The sink may add {@code rule_source} to the row and nothing else.
 */
public record CrashRows(JsonObject row, Set<String> alreadyMatched) {

    public CrashRows {
        alreadyMatched = alreadyMatched == null ? Set.of() : Set.copyOf(alreadyMatched);
    }
}
