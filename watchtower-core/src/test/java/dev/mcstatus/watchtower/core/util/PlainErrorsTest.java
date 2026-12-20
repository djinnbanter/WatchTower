package dev.mcstatus.watchtower.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class PlainErrorsTest {

    private static void assertPlainFileText(String msg) {
        assertTrue(msg.startsWith("WatchTower could not use a file"), msg);
        assertFalse(msg.contains("latest.log"), msg);
        assertFalse(msg.contains("C:"), msg);
        assertFalse(msg.contains("Exception"), msg);
    }

    @Test
    void fileNotFoundWithPathBecomesPlainWords() {
        assertPlainFileText(PlainErrors.forBrowser(
                new FileNotFoundException("C:\\srv\\mc\\logs\\latest.log (Access is denied)"), "x"));
    }

    @Test
    void wrappedAccessDeniedBecomesPlainWords() {
        assertPlainFileText(PlainErrors.forBrowser(new CompletionException(new RuntimeException(
                new AccessDeniedException("C:\\srv\\mc\\logs\\latest.log"))), "x"));
    }

    @Test
    void uncheckedIoBecomesPlainWords() {
        assertPlainFileText(PlainErrors.forBrowser(new UncheckedIOException(
                new IOException("C:\\srv\\mc\\logs\\latest.log: broken")), "x"));
    }

    @Test
    void plainIoExceptionWithPathInMessageBecomesPlainWords() {
        assertPlainFileText(PlainErrors.forBrowser(new IOException("cannot read C:\\srv\\mc\\logs\\latest.log"), "x"));
    }

    @Test
    void otherExceptionWithPathInMessageUsesFallback() {
        assertEquals("fallback text", PlainErrors.forBrowser(
                new IllegalStateException("bad value in C:\\srv\\mc\\config.toml"), "fallback text"));
        assertEquals("fallback text", PlainErrors.forBrowser(
                new RuntimeException("bad value in /srv/mc/config.toml"), "fallback text"));
    }

    @Test
    void pathInMessageWithNoFallbackUsesGenericText() {
        String msg = PlainErrors.forBrowser(new RuntimeException("see C:\\srv\\mc"), "");
        assertFalse(msg.contains("C:"), msg);
        assertTrue(msg.startsWith("WatchTower hit an error"), msg);
    }

    @Test
    void pathFreeMessageIsKept() {
        assertEquals("boom", PlainErrors.forBrowser(new RuntimeException("boom"), "x"));
    }

    @Test
    void causeCycleOfTwoEndsAndGivesTheMessage() {
        RuntimeException a = new RuntimeException("first");
        RuntimeException b = new RuntimeException("second", a);
        a.initCause(b);
        String msg = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(5), () -> PlainErrors.forBrowser(a, "x"));
        assertEquals("second", msg);
    }
}
