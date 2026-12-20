package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.AccessDeniedException;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

/** The failure text the browser gets from a compose must not carry a path or an exception class. */
class SupportComposeFailureTextTest {

    @Test
    void deniedFileReadReachesTheBrowserAsPlainWords() {
        Throwable err = new CompletionException(new RuntimeException(
                new AccessDeniedException("C:\\srv\\mc\\logs\\latest.log")));
        String msg = SupportComposeRunner.failureMessage(err);
        assertFalse(msg.contains("AccessDenied"), msg);
        assertFalse(msg.contains("latest.log"), msg);
        assertFalse(msg.contains("C:\\"), msg);
        assertTrue(msg.startsWith("WatchTower could not use a file"), msg);
    }

    @Test
    void otherFailuresKeepTheirMessage() {
        assertEquals("boom", SupportComposeRunner.failureMessage(new RuntimeException("boom")));
        assertEquals("Support compose failed", SupportComposeRunner.failureMessage(new RuntimeException()));
    }

    @Test
    void fileNotFoundAndWrappedFileErrorsAreAlsoPlain() {
        for (Throwable err : new Throwable[] {
                new java.io.FileNotFoundException("C:\\srv\\mc\\logs\\latest.log (Access is denied)"),
                new CompletionException(new java.io.UncheckedIOException(
                        new java.io.IOException("C:\\srv\\mc\\logs\\latest.log")))}) {
            String msg = SupportComposeRunner.failureMessage(err);
            assertFalse(msg.contains("latest.log"), msg);
            assertFalse(msg.contains("C:\\"), msg);
            assertTrue(msg.startsWith("WatchTower could not use a file"), msg);
        }
    }

    @Test
    void startFailureWithAFileErrorIsPlainWords() {
        String msg = SupportComposeRunner.startFailureMessage(new java.io.UncheckedIOException(
                new java.io.IOException(String.join(String.valueOf((char) 92), "C:", "srv", "mc", "logs", "latest.log"))));
        assertFalse(msg.contains("latest.log"), msg);
        assertFalse(msg.contains("C:"), msg);
        assertTrue(msg.startsWith("WatchTower could not use a file"), msg);
    }
}
