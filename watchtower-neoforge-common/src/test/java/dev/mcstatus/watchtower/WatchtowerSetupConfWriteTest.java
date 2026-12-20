package dev.mcstatus.watchtower;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** R41 part 5b: the setup writes go through the store, so they take the conf lock and keep a first conf owner-only. */
class WatchtowerSetupConfWriteTest {

    @TempDir
    Path temp;

    @Test
    void aFirstTimeConfIsOwnerOnly() throws Exception {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"), "POSIX permissions only");
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        WatchtowerSetup.ensureUserConfig(ctx);
        Path conf = WatchtowerPaths.confPath(ctx);
        assertTrue(Files.isRegularFile(conf));
        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(conf));
    }

    @Test
    void theSetupWriteWaitsForTheConfLock() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        CountDownLatch done = new CountDownLatch(1);
        Thread setup = new Thread(() -> {
            try {
                WatchtowerSetup.ensureUserConfig(ctx);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                done.countDown();
            }
        });
        synchronized (WatchtowerConfWriter.CONF_LOCK) {
            setup.start();
            assertFalse(done.await(300, TimeUnit.MILLISECONDS), "the setup write must wait for the conf lock");
            assertFalse(Files.exists(WatchtowerPaths.confPath(ctx)));
        }
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertTrue(Files.isRegularFile(WatchtowerPaths.confPath(ctx)));
    }

    @Test
    void existingConfGetsTheTomlSeedsAndKeepsItsOwnValues() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "LOOKBACK_HOURS=7\n");
        WatchtowerSetup.ensureUserConfig(ctx);
        String text = Files.readString(conf);
        assertTrue(text.contains("LOOKBACK_HOURS=7"), text);
        assertTrue(text.contains("INCREMENTAL="), text);
        assertTrue(text.contains("LIVE_RETENTION_HOURS="), text);
    }

    @Test
    void invalidUtf8ConfStillFailsAndIsNotRewritten() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        byte[] bad = {'A', '=', (byte) 0xC3, (byte) 0x28, '\n'};
        Files.write(conf, bad);
        assertThrows(Exception.class, () -> WatchtowerSetup.ensureUserConfig(ctx));
        assertTrue(java.util.Arrays.equals(bad, Files.readAllBytes(conf)));
    }
}
