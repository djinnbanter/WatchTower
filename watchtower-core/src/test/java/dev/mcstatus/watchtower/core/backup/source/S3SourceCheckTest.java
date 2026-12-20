package dev.mcstatus.watchtower.core.backup.source;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundTestSeam;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The S3 style check against a fake server on a loopback port: ok, stale, empty and error. No real call is made. */
class S3SourceCheckTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    private FakeS3Server fake;
    private S3SourceCheck check;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeS3Server();
        Outbound outbound = OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse("BACKUP_CLOUD_CHECK_ENABLED=true\n"),
                OutboundTestSeam.onLoopback(OutboundCalls.BACKUP_S3_LIST, Duration.ofSeconds(5)));
        check = new S3SourceCheck(outbound, "http");
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    private SourceConfig config() {
        return new SourceConfig("s3", "s3", "Cloud storage", true, fake.endpoint(), "us-east-1", "ironvale-backups",
                "world", "AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY");
    }

    @Test
    void anObjectFromTheLastDayIsOk() {
        fake.body = FakeS3Server.listing(false,
                new String[] {"world/a.zip", "2026-12-07T03:00:00.000Z", "100"},
                new String[] {"world/b.zip", "2026-12-09T03:00:07.000Z", "2048"},
                new String[] {"world/", "2026-12-01T00:00:00.000Z", "0"});
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("ok", r.state());
        assertEquals(2, r.count(), "a zero byte folder marker is not a backup");
        assertEquals("2026-12-09T03:00:07Z", r.newestAt());
        assertEquals(2048L, r.newestSizeBytes());
        assertEquals("2026-12-09T12:00:00Z", r.checkedAt());
        assertNull(r.errorCode());
        assertEquals("s3", r.id());
        assertEquals("Cloud storage", r.label());
    }

    @Test
    void anOldNewestObjectIsStale() {
        fake.body = FakeS3Server.listing(false, new String[] {"world/a.zip", "2026-12-01T03:00:00.000Z", "100"});
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("stale", r.state());
        assertEquals(1, r.count());
        assertEquals("2026-12-01T03:00:00Z", r.newestAt());
    }

    @Test
    void noObjectsIsEmpty() {
        fake.body = FakeS3Server.listing(false);
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("empty", r.state());
        assertEquals(0, r.count());
        assertNull(r.newestAt());
        assertNull(r.newestSizeBytes());
    }

    @Test
    void aRefusedKeyIsAnErrorThatNamesNoSecret() {
        fake.status = 403;
        fake.body = "<?xml version=\"1.0\"?><Error><Code>SignatureDoesNotMatch</Code><Message>secret detail</Message></Error>";
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("error", r.state());
        assertNotNull(r.errorCode());
        assertEquals(S3SourceCheck.ERR_REFUSED_KEYS, r.errorCode());
        assertEquals(0, r.count());
    }

    @Test
    void aServerFailureAndAGarbledAnswerAreErrors() {
        fake.status = 500;
        fake.body = "oops";
        assertEquals("error", check.check(config(), 30, NOW).state());
        fake.status = 200;
        fake.body = "this is not xml <<<";
        assertEquals("error", check.check(config(), 30, NOW).state());
    }

    @Test
    void theRequestIsOneSignedListCallAndNothingElse() {
        fake.body = FakeS3Server.listing(false, new String[] {"world/a.zip", "2026-12-09T03:00:00.000Z", "5"});
        check.check(config(), 30, NOW);
        assertEquals(1, fake.requests.size());
        FakeS3Server.Seen seen = fake.requests.get(0);
        assertEquals("GET", seen.method());
        assertEquals("/ironvale-backups", seen.path());
        assertTrue(seen.query().contains("list-type=2"), seen.query());
        assertTrue(seen.query().contains("prefix=world"), seen.query());
        assertTrue(seen.authorization().startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261209/us-east-1/s3/aws4_request"),
                seen.authorization());
        assertEquals("20261209T120000Z", seen.amzDate());
        assertEquals(SigV4Signer.sha256Hex(""), seen.contentSha());
    }

    @Test
    void aMissingFieldIsAnErrorWithNoRequest() {
        SourceConfig missing = new SourceConfig("s3", "s3", "Cloud storage", true, fake.endpoint(), "us-east-1", "",
                "", "AKIDEXAMPLE", "");
        SourceResult r = check.check(missing, 30, NOW);
        assertEquals("error", r.state());
        assertEquals(0, fake.requests.size());
    }

    @Test
    void aTruncatedListFollowsTheTokenAndKeepsTheNewest() {
        fake.body = FakeS3Server.listing(true, new String[] {"world/a.zip", "2026-12-02T03:00:00.000Z", "10"});
        // The fake answers every page the same, so the check stops at its page limit and says so in the count.
        SourceResult r = check.check(config(), 30, NOW);
        assertTrue(fake.requests.size() >= 2, "the second page was asked for");
        assertTrue(fake.requests.size() <= S3SourceCheck.MAX_PAGES);
        assertTrue(fake.requests.get(1).query().contains("continuation-token=tok1"), fake.requests.get(1).query());
        // The list never ended and nothing fresh was seen, so the old object might not be the newest.
        assertEquals("error", r.state());
        assertEquals(S3SourceCheck.ERR_TOO_MANY, r.errorCode());
        assertTrue(r.truncated());
    }

    private static final String[] OLD = {"world/old.zip", "2026-11-01T03:00:00.000Z", "10"};
    private static final String[] FRESH = {"world/new.zip", "2026-12-09T03:00:00.000Z", "99"};

    private java.util.List<String> sixPages(String[] lastPageObject) {
        java.util.List<String> pages = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            pages.add(FakeS3Server.page(i + 1, OLD));
        }
        pages.add(FakeS3Server.page(0, lastPageObject));
        return pages;
    }

    @Test
    void aBucketLargerThanThePageCapWithTheNewestOnTheLastPageIsNeverStale() {
        fake.pages = sixPages(FRESH);
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals(S3SourceCheck.MAX_PAGES, fake.requests.size(), "it stops at the page cap");
        assertEquals("error", r.state());
        assertEquals("too_many", r.errorCode());
        assertTrue(r.truncated());
        assertTrue(r.toJson().get("truncated").getAsBoolean());
    }

    @Test
    void aFreshObjectOnTheFirstPageStaysOkWhenTheListIsCut() {
        java.util.List<String> pages = sixPages(OLD);
        pages.set(0, FakeS3Server.page(1, FRESH));
        fake.pages = pages;
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("ok", r.state());
        assertTrue(r.truncated());
        assertNull(r.errorCode());
    }

    @Test
    void everyListRequestAsksForAtMostFiveHundredKeys() {
        fake.pages = sixPages(FRESH);
        check.check(config(), 30, NOW);
        assertEquals(S3SourceCheck.MAX_PAGES, fake.requests.size());
        for (FakeS3Server.Seen seen : fake.requests) {
            assertTrue(seen.query().contains("max-keys=500"), seen.query());
        }
    }

    @Test
    void theWholeCheckStopsPagingAfterThirtySeconds() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        // The first reading is the start; every later one is 31 seconds on.
        S3SourceCheck slow = new S3SourceCheck(
                OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse("BACKUP_CLOUD_CHECK_ENABLED=true\n"),
                        OutboundTestSeam.onLoopback(OutboundCalls.BACKUP_S3_LIST, Duration.ofSeconds(5))),
                "http", () -> calls.getAndIncrement() == 0 ? 0L : Duration.ofSeconds(31).toNanos());
        java.util.List<String> pages = sixPages(OLD);
        pages.set(0, FakeS3Server.page(1, FRESH));
        fake.pages = pages;
        SourceResult r = slow.check(config(), 30, NOW);
        assertEquals(1, fake.requests.size(), "no second page after the deadline");
        assertEquals("ok", r.state());
        assertTrue(r.truncated());
    }

    @Test
    void aSmallBucketHasNoTruncatedField() {
        fake.body = FakeS3Server.listing(false, FRESH);
        SourceResult r = check.check(config(), 30, NOW);
        assertEquals("ok", r.state());
        assertFalse(r.truncated());
        assertFalse(r.toJson().has("truncated"));
        assertFalse(SourceResult.fromJson(r.toJson()).truncated());
    }
}
