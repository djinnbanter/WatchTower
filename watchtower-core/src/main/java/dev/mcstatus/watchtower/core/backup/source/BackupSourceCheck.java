package dev.mcstatus.watchtower.core.backup.source;

import java.time.Instant;

/** One kind of cloud backup source. A check lists what is stored. It never writes, deletes, copies or restores. */
public interface BackupSourceCheck {

    /** Hours after which the newest backup counts as old. A daily backup plus a few hours of slack. */
    int FRESH_HOURS = 30;

    /** Runs one check. Never throws: a failure comes back as an {@code error} result with a code. */
    SourceResult check(SourceConfig config, int freshHours, Instant now);
}
