package dev.mcstatus.watchtower.core.rulebook;

/** What each of the two rule sources loaded, with its messages. An absent source is an empty book. */
public record LoadedSources(LoadResult builtin, LoadResult official) {
}
