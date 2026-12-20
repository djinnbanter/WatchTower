package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.ConfKeys;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static dev.mcstatus.watchtower.core.net.OutboundCall.Gate;

/**
 * Every call WatchTower makes to the internet, declared once. The timeouts and size caps are the ones each caller
 * used before {@link Outbound} existed. A new call goes here first, with its conf key, or it cannot be sent.
 *
 * <p>{@code file:} addresses for {@code INTEL_PACK_URL} are a local read, not an internet call, and stay outside
 * this class.
 */
public final class OutboundCalls {

    private static final long MIB = 1024L * 1024L;

    /** The jar download for a Modrinth change. Redirects are never needed: the version JSON names the CDN file. */
    public static final OutboundCall MODRINTH_FILE = new OutboundCall("modrinth-file",
            Set.of("cdn.modrinth.com"), List.of(),
            "A request for one mod file by its Modrinth address.",
            false, ConfKeys.MOD_MUTATE_ENABLED, Gate.BOOL, Duration.ofMinutes(2), 256 * MIB);

    /** Mod lookups while a report runs, and by hand. */
    public static final OutboundCall MODRINTH_LOOKUP = new OutboundCall("modrinth-lookup",
            Set.of("api.modrinth.com", "cdn.modrinth.com"), List.of(),
            "File hashes, mod ids and names, loader, Minecraft version, and partial jar requirements reads of installed mods."
                    + " Mod pages also show their pictures, which your browser loads from Modrinth and the sites the mod author used, such as imgur or GitHub."
                    + " WatchTower checks Modrinth each time the server starts.",
            false, ConfKeys.MODRINTH_LOOKUP, Gate.BOOL, Duration.ofSeconds(30), 64 * MIB);

    /** A Spark profile fetched from a pasted link. */
    public static final OutboundCall SPARK_BYTEBIN = new OutboundCall("spark-bytebin",
            Set.of("spark-usercontent.lucko.me"), List.of(),
            "The 10-character key from a Spark link you paste.",
            false, ConfKeys.SPARK_BYTEBIN_IMPORT, Gate.BOOL, Duration.ofSeconds(30), 64 * MIB);

    /** The check for a newer WatchTower release. */
    public static final OutboundCall UPDATE_CHECK = new OutboundCall("update-check",
            Set.of("api.github.com"), List.of(),
            "A request for the latest WatchTower release.",
            false, ConfKeys.UPDATE_CHECK, Gate.BOOL, Duration.ofSeconds(15), MIB);

    /**
     * Rulebook updates. The official host, plus the one in RULEBOOK_DEV_URL or INTEL_PACK_URL. On by default
     * (maintainer, 12 Dec 2026); the scheduler waits for the setup wizard before the first fetch.
     */
    public static final OutboundCall RULEBOOK = new OutboundCall("rulebook",
            Set.of("djinnbanter.github.io"), List.of(ConfKeys.RULEBOOK_DEV_URL, ConfKeys.INTEL_PACK_URL),
            "A request for the rulebook file and its signature, by WatchTower version.",
            true, ConfKeys.RULEBOOK_UPDATES, Gate.ON_WORD, Duration.ofSeconds(30), 2L * MIB);

    /** Version details read before a mod change. The jar itself is {@link #MODRINTH_FILE}. */
    public static final OutboundCall MOD_METADATA = new OutboundCall("mod-metadata",
            Set.of("api.modrinth.com"), List.of(),
            "A request for the version details of one mod.",
            false, ConfKeys.MOD_MUTATE_ENABLED, Gate.BOOL, Duration.ofSeconds(30), 8 * MIB);

    /** Player head pictures, fetched by the server for the Desk so the browser never contacts crafthead.net. */
    public static final OutboundCall PLAYER_AVATARS = new OutboundCall("player-avatars",
            Set.of("crafthead.net"), List.of(),
            "The UUID of a player seen on this server.",
            false, ConfKeys.PLAYER_AVATARS, Gate.BOOL, Duration.ofSeconds(10), 256L * 1024L);

    /**
     * The read-only list of one S3 style bucket. The host is the one in BACKUP_S3_ENDPOINT. One request at a time,
     * 15 seconds, 1 MiB of answer. The per-source switch BACKUP_S3_ENABLED is checked by the scheduler, not here.
     */
    public static final OutboundCall BACKUP_S3_LIST = new OutboundCall("backup-s3",
            Set.of(), List.of(ConfKeys.BACKUP_S3_ENDPOINT),
            "A signed request that lists the files in your backup bucket. Your keys sign it; they are not sent.",
            false, ConfKeys.BACKUP_CLOUD_CHECK_ENABLED, Gate.BOOL, Duration.ofSeconds(15), MIB);

    public static final List<OutboundCall> ALL = List.of(
            MODRINTH_FILE, MODRINTH_LOOKUP, SPARK_BYTEBIN, UPDATE_CHECK, RULEBOOK, MOD_METADATA,
            PLAYER_AVATARS, BACKUP_S3_LIST);

    private OutboundCalls() {}
}
