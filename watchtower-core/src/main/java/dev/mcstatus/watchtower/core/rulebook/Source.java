package dev.mcstatus.watchtower.core.rulebook;

/**
 * Where a rule came from. Later sources win over earlier ones when merged. LOCAL marks rules built from an
 * intelligence pack: they are never part of the merged book and never get the built-in trust.
 */
public enum Source { BUILTIN, OFFICIAL, LOCAL }
