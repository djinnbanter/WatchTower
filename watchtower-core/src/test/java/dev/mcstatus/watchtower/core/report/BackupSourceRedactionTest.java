package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Board data 9a: a support pack holds no cloud key, no key name's value, no bucket name and no endpoint. */
class BackupSourceRedactionTest {

    private static final String CONF = """
            BACKUP_CLOUD_CHECK_ENABLED=true
            BACKUP_S3_ENABLED=true
            BACKUP_S3_ENDPOINT=s3.us-west-004.backblazeb2.com
            BACKUP_S3_REGION=us-west-004
            BACKUP_S3_BUCKET=ironvale-private-backups
            BACKUP_S3_PREFIX=world-nightly
            BACKUP_S3_ACCESS_KEY=AKIAIOSFODNN7EXAMPLE
            BACKUP_S3_SECRET_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY
            """;

    @TempDir
    Path dir;

    @Test
    void theConfCopyInAPackHidesKeysBucketEndpointAndPrefix() {
        String out = SupportRedactor.redactConfOrToml(CONF);
        for (String secret : new String[] {"AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI", "ironvale-private-backups",
                "backblazeb2.com", "world-nightly"}) {
            assertFalse(out.contains(secret), secret + " leaked:\n" + out);
        }
        assertTrue(out.contains("BACKUP_S3_ENABLED=true"), "the switches stay readable:\n" + out);
        assertTrue(out.contains("BACKUP_CLOUD_CHECK_ENABLED=true"), out);
    }

    @Test
    void theStateCopyInAPackHoldsOnlyResults() throws Exception {
        Path state = dir.resolve("state.json");
        new BackupSourceStore(state).record(new SourceResult("s3", "Cloud storage", SourceResult.OK, 4,
                "2026-12-09T03:00:07Z", 2048L, "2026-12-09T12:00:00Z", null));
        JsonObject doc = StateManager.loadStateObject(state);
        String text = SupportComposer.statePackText(doc);
        assertTrue(text.contains("backup_sources"), text);
        for (String secret : new String[] {"ironvale", "AKIA", "wJalr", "backblaze", "bucket", "access_key",
                "secret_key"}) {
            assertFalse(text.toLowerCase().contains(secret.toLowerCase()), secret + " in state:\n" + text);
        }
    }

    @Test
    void anInlineKeyInALogLineIsHiddenToo() {
        String line = SupportRedactor.redactLine("BACKUP_S3_SECRET_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
        assertFalse(line.contains("wJalr"), line);
    }
}
