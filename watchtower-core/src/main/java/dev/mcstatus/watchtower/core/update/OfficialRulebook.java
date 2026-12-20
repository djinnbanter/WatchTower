package dev.mcstatus.watchtower.core.update;

/** Where the official rulebook is published. Used when neither address key in watchtower.conf is set. */
public final class OfficialRulebook {

    /** The folder the signed books are served from. Each jar version has its own subfolder under {@code rulebook/}. */
    public static final String ADDRESS = "https://djinnbanter.github.io/watchtower-rulebook";

    /** The host of {@link #ADDRESS}. */
    public static final String HOST = "djinnbanter.github.io";

    private OfficialRulebook() {}
}
