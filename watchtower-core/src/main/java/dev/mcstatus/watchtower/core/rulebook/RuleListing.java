package dev.mcstatus.watchtower.core.rulebook;

/**
 * One row of the Settings rule list.
 *
 * @param title      the rule's {@code text.title} as written, placeholders not filled; empty when it has none
 * @param replacedBy lower-case name of the source that won ("official") when a lower source
 *                   had the same rule; null otherwise
 * @param waitingForData true for an official rule that reads a fact nobody supplies yet (a planned
 *                       fact). The rule stays on; it just cannot answer. A rule outside this server's
 *                       Minecraft version, loader or WatchTower version is not waiting, it is simply not
 *                       for this server
 * @param note       a short note ("paused for ...", "needs a newer WatchTower") or empty
 */
public record RuleListing(String id, String title, Source source, String version, String showsOn, boolean on,
                          boolean needsNewer, boolean waitingForData, String replacedBy, String note) {}
