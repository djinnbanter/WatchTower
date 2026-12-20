package dev.mcstatus.watchtower.core.backup.source;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundTestSeam;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupSourceSchedulerTest {

    @TempDir
    Path dir;

    private FakeS3Server fake;
    private final AtomicReference<String> confText = new AtomicReference<>("");
    private BackupSourceScheduler scheduler;
    private BackupSourceStore store;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeS3Server();
        fake.body = FakeS3Server.listing(false, new String[] {"world/a.zip", "2026-12-09T03:00:00.000Z", "50"});
        Outbound outbound = OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse(confText.get()),
                OutboundTestSeam.onLoopback(OutboundCalls.BACKUP_S3_LIST, Duration.ofSeconds(15)));
        store = new BackupSourceStore(dir.resolve("state.json"));
        scheduler = new BackupSourceScheduler(() -> WatchtowerConf.parse(confText.get()),
                Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC),
                new S3SourceCheck(outbound, "http"), store);
    }

    @AfterEach
    void stop() {
        fake.close();
        // The cover flag is static; leave it off so other tests in this JVM see no cloud copy.
        dev.mcstatus.watchtower.core.backup.source.BackupCloudCover.clear();
    }

    private String conf(boolean gate, boolean source) {
        return "BACKUP_CLOUD_CHECK_ENABLED=" + gate + "\nBACKUP_S3_ENABLED=" + source + "\nBACKUP_S3_ENDPOINT="
                + fake.endpoint() + "\nBACKUP_S3_BUCKET=bk\nBACKUP_S3_ACCESS_KEY=AKIDEXAMPLE\n"
                + "BACKUP_S3_SECRET_KEY=wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY\n";
    }

    @Test
    void gateOffMeansNoRequestAtAll() throws Exception {
        confText.set(conf(false, true));
        assertTrue(scheduler.checkAll().isEmpty());
        assertEquals(0, fake.requests.size());
        assertTrue(store.read().isEmpty());
    }

    @Test
    void sourceSwitchOffMeansNoRequestEvenWithTheGateOn() throws Exception {
        confText.set(conf(true, false));
        assertTrue(scheduler.checkAll().isEmpty());
        assertEquals(0, fake.requests.size());
    }

    @Test
    void bothOnSendsOneListCallAndSavesTheResult() throws Exception {
        confText.set(conf(true, true));
        List<SourceResult> r = scheduler.checkAll();
        assertEquals(1, r.size());
        assertEquals("ok", r.get(0).state());
        assertEquals(1, fake.requests.size());
        assertEquals("ok", store.read().get("s3").last().state());
    }

    @Test
    void aSecondCheckWhileOneRunsDoesNotSendAnotherRequest() throws Exception {
        confText.set(conf(true, true));
        fake.delayMillis = 600;
        CompletableFuture<List<SourceResult>> first = CompletableFuture.supplyAsync(() -> {
            try {
                return scheduler.checkAll();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (fake.requests.isEmpty() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        assertFalse(fake.requests.isEmpty(), "the first check is in flight");
        assertTrue(scheduler.checkAll().isEmpty(), "the second caller is turned away");
        assertEquals(1, first.get(10, TimeUnit.SECONDS).size());
        assertEquals(1, fake.requests.size());
        assertEquals(1, fake.maxInFlight.get());
    }

    @Test
    void anAnswerOverOneMebibyteIsAnErrorNotAHang() throws Exception {
        confText.set(conf(true, true));
        fake.rawBody = new byte[1024 * 1024 + 10];
        SourceResult r = scheduler.checkAll().get(0);
        assertEquals("error", r.state());
        assertEquals(S3SourceCheck.ERR_TOO_LARGE, r.errorCode());
    }

    @Test
    void theCallCarriesAFifteenSecondLimit() {
        assertEquals(Duration.ofSeconds(15), OutboundCalls.BACKUP_S3_LIST.timeout());
        assertEquals(1024L * 1024L, OutboundCalls.BACKUP_S3_LIST.maxBytes());
    }

    @Test
    void aSlowServiceTimesOutWithACode() throws Exception {
        Outbound quick = OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse(confText.get()),
                OutboundTestSeam.onLoopback(OutboundCalls.BACKUP_S3_LIST, Duration.ofMillis(300)));
        BackupSourceScheduler slow = new BackupSourceScheduler(() -> WatchtowerConf.parse(confText.get()),
                Clock.systemUTC(), new S3SourceCheck(quick, "http"), store);
        confText.set(conf(true, true));
        fake.delayMillis = 1500;
        SourceResult r = slow.checkAll().get(0);
        assertEquals("error", r.state());
        assertEquals(S3SourceCheck.ERR_TIMED_OUT, r.errorCode());
    }
}
