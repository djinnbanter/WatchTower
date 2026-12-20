package dev.mcstatus.watchtower.core.config;

/** Where a {@link WatchtowerConf} value came from. */
public enum ConfSource {
    /** The key is a line in watchtower.conf (even if its value is blank). */
    FILE,
    /** The key is not in the file, so the default from {@link ConfKeys} applies. */
    DEFAULT
}
