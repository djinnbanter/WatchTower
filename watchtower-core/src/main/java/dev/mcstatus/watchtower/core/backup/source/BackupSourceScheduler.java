package dev.mcstatus.watchtower.core.backup.source;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Runs the cloud backup checks, one call at a time. Nothing is sent unless {@code BACKUP_CLOUD_CHECK_ENABLED} and
 * the source's own switch are both on. The caller owns the clock for the timer (a Jobs job in the mod); this class
 * makes no thread. The 15 second time limit and 1 MiB size cap live on the declared call in
 * {@code OutboundCalls.BACKUP_S3_LIST}.
 */
public final class BackupSourceScheduler {

    private final Supplier<WatchtowerConf> conf;
    private final Clock clock;
    private final BackupSourceCheck s3;
    private final BackupSourceStore store;
    private final ReentrantLock oneAtATime = new ReentrantLock();

    public BackupSourceScheduler(Supplier<WatchtowerConf> conf, Clock clock, BackupSourceCheck s3,
            BackupSourceStore store) {
        this.conf = conf;
        this.clock = clock;
        this.s3 = s3;
        this.store = store;
    }

    /** The one S3 style source the conf describes. Always returned; {@code enabled} says whether it may run. */
    public static SourceConfig s3Config(WatchtowerConf c) {
        return new SourceConfig("s3", "s3", "Cloud storage", c.bool(ConfKeys.BACKUP_S3_ENABLED),
                c.string(ConfKeys.BACKUP_S3_ENDPOINT).strip(), c.string(ConfKeys.BACKUP_S3_REGION).strip(),
                c.string(ConfKeys.BACKUP_S3_BUCKET).strip(), c.string(ConfKeys.BACKUP_S3_PREFIX).strip(),
                c.string(ConfKeys.BACKUP_S3_ACCESS_KEY).strip(), c.string(ConfKeys.BACKUP_S3_SECRET_KEY).strip());
    }

    /** True when the global switch is on. */
    public boolean gateOpen() {
        return conf.get().bool(ConfKeys.BACKUP_CLOUD_CHECK_ENABLED);
    }

    /**
     * Brings the cloud cover in line with the switches and the saved results, without any request. Call it at boot
     * (so a restart does not read "no cloud copy" until the first timer tick) and whenever a switch changes: gate
     * off or source off drops the cover, otherwise it comes from the saved last result and its age.
     */
    public void syncCover() throws IOException {
        if (!gateOpen() || !s3Config(conf.get()).enabled()) {
            BackupCloudCover.clear();
            return;
        }
        BackupCloudCover.update(store.read());
    }

    /**
     * Checks every enabled source and records each result. Returns the results, or an empty list when the gate is
     * off, no source is on, or another check is already running (the second caller does not wait or send).
     */
    public List<SourceResult> checkAll() throws IOException {
        List<SourceResult> out = new ArrayList<>();
        if (!gateOpen()) {
            BackupCloudCover.clear();
            return out;
        }
        if (!oneAtATime.tryLock()) {
            return out;
        }
        try {
            SourceConfig c = s3Config(conf.get());
            if (!c.enabled()) {
                BackupCloudCover.clear();
                return out;
            }
            SourceResult r = s3.check(c, BackupSourceCheck.FRESH_HOURS, clock.instant());
            store.record(r);
            out.add(r);
            BackupCloudCover.update(store.read());
        } finally {
            oneAtATime.unlock();
        }
        return out;
    }
}
