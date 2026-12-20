package dev.mcstatus.watchtower.core.auth;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirstPasswordTest {
    private static final Path FIXTURES = Path.of("..", "samples", "fixtures", "dashboard-auth");

    @TempDir
    Path dir;

    private DashboardAuthStore store() throws Exception {
        return new DashboardAuthStore(dir.resolve("dashboard-auth.json"), new AuthKeyStore(dir.resolve(".auth-key")));
    }

    private DashboardAuthStore storeFromFixture(String name) throws Exception {
        Path fixture = FIXTURES.resolve(name);
        Assumptions.assumeTrue(Files.isRegularFile(fixture), "missing fixture: " + fixture.toAbsolutePath());
        Files.copy(fixture, dir.resolve("dashboard-auth.json"));
        return store();
    }

    private List<String> fileLines() throws Exception {
        return Files.readAllLines(dir.resolve(FirstPassword.FILE_NAME));
    }

    @Test
    void generateUsesAlphabetAndLength() {
        String p = FirstPassword.generate(new SecureRandom());
        assertEquals(16, p.length());
        assertTrue(p.matches("[ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789]{16}"));
    }

    @Test
    void freshInstallHasNoDefaultPassword() throws Exception {
        DashboardAuthStore store = store();
        GeneratedCredentials creds = store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;

        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
        assertTrue(store.verifyPassword(ownerId, creds.password().toCharArray()));
        assertNotEquals("password", creds.password());
        assertEquals(FirstPassword.LENGTH, creds.password().length());
        assertTrue(store.mustChangePassword(ownerId));
    }

    @Test
    void firstPasswordFileWritten() throws Exception {
        GeneratedCredentials creds = store().ensureDefaultAccount();

        List<String> lines = fileLines();
        assertEquals("First sign-in password for the WatchTower dashboard. It stops working once you change it.",
                lines.get(0));
        assertEquals(creds.password(), lines.get(1));
        assertEquals(2, lines.size());
    }

    @Test
    void firstPasswordFileIsOwnerOnlyWherePosix() throws Exception {
        store().ensureDefaultAccount();
        Path file = dir.resolve(FirstPassword.FILE_NAME);
        Assumptions.assumeTrue(file.getFileSystem().supportedFileAttributeViews().contains("posix"));

        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    void consoleLineIsApprovedText() {
        assertEquals("WatchTower dashboard: first sign-in is user \"watchtower\" with the password in "
                + "watchtower/first-password.txt", FirstPassword.consoleLine("watchtower"));
        assertEquals("WatchTower dashboard: first sign-in is user \"boss\" with the password in "
                + "watchtower/first-password.txt", FirstPassword.consoleLine("boss"));
    }

    /** A non-empty directory where the file belongs: the final move and a delete both fail. */
    private Path blockFirstPasswordFile() throws Exception {
        Path target = dir.resolve(FirstPassword.FILE_NAME);
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep"), "x");
        return target;
    }

    @Test
    void failedWriteLeavesNoTempFile() throws Exception {
        blockFirstPasswordFile();

        FirstPassword.WriteException e = assertThrows(FirstPassword.WriteException.class,
                () -> FirstPassword.write(dir, "Sup3rSecretPw12345"));

        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME + ".tmp")));
        // The message is the cause's own message and nothing else, so the password cannot be in it.
        assertNotNull(e.getCause());
        assertEquals(e.getCause().getMessage(), e.getMessage());
        assertFalse(e.getMessage().contains("Sup3rSecretPw12345"));
    }

    @Test
    void freshInstallWriteFailureMakesNoAccount() throws Exception {
        blockFirstPasswordFile();
        DashboardAuthStore store = store();

        assertThrows(FirstPassword.WriteException.class, store::ensureDefaultAccount);

        assertFalse(store.exists());
        assertFalse(Files.exists(dir.resolve("dashboard-auth.json")));
        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME + ".tmp")));
    }

    @Test
    void resetWriteFailureKeepsOldPassword() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "user-chosen-secret".toCharArray());
        blockFirstPasswordFile();

        assertThrows(IOException.class, () -> store.resetAccountPassword(ownerId, false));

        assertTrue(store.verifyPassword(ownerId, "user-chosen-secret".toCharArray()));
        assertFalse(store.mustChangePassword(ownerId));
        assertFalse(Files.isRegularFile(dir.resolve(FirstPassword.FILE_NAME)));
        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME + ".tmp")));
        assertTrue(store().verifyPassword(ownerId, "user-chosen-secret".toCharArray()));
    }

    @Test
    void resetSaveFailureRemovesTheNewFileAndKeepsOldHash() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "user-chosen-secret".toCharArray());
        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
        // Saving needs to replace dashboard-auth.json; a non-empty directory there makes the save fail.
        Path auth = dir.resolve("dashboard-auth.json");
        Files.delete(auth);
        Files.createDirectories(auth);
        Files.writeString(auth.resolve("keep"), "x");

        assertThrows(IOException.class, () -> store.resetAccountPassword(ownerId, true));

        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
        assertTrue(store.verifyPassword(ownerId, "user-chosen-secret".toCharArray()));
        assertFalse(store.mustChangePassword(ownerId));
    }

    @Test
    void failedDeleteIsReportedOnceWithoutThePassword() throws Exception {
        DashboardAuthStore store = store();
        List<String> warnings = new ArrayList<>();
        store.setWarningSink(warnings::add);
        GeneratedCredentials creds = store.ensureDefaultAccount();
        Files.delete(dir.resolve(FirstPassword.FILE_NAME));
        blockFirstPasswordFile();

        store.setPassword(store.ownerAccount().id, "my-own-new-password".toCharArray());

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("first-password.txt"), warnings.get(0));
        assertFalse(warnings.get(0).contains(creds.password()));
        assertFalse(warnings.get(0).contains("my-own-new-password"));
    }

    @Test
    void fileDeletedAfterChange() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        assertTrue(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));

        store.setPassword(store.ownerAccount().id, "my-own-new-password".toCharArray());

        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
    }

    @Test
    void anotherAccountChangingItsPasswordKeepsTheOwnersFile() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);

        store.setPassword(store.findByUsername("marco").id, "marcos-own-password".toCharArray());

        assertTrue(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
    }

    @Test
    void resetWritesNewRandom() throws Exception {
        DashboardAuthStore store = store();
        GeneratedCredentials first = store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "user-chosen-secret".toCharArray());
        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));

        GeneratedCredentials reset = store.resetAccountPassword(ownerId, false);

        assertNotEquals(first.password(), reset.password());
        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
        assertTrue(store.verifyPassword(ownerId, reset.password().toCharArray()));
        assertTrue(store.mustChangePassword(ownerId));
        assertEquals(reset.password(), fileLines().get(1));
    }

    @Test
    void resetOfAnotherAccountWritesNoFile() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "user-chosen-secret".toCharArray());
        store.createAccount("marco", AccountRole.ADMIN, ownerId);

        store.resetAccountPassword(store.findByUsername("marco").id, false);

        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
    }

    @Test
    void legacyDefaultUpgradedAtBoot() throws Exception {
        DashboardAuthStore store = storeFromFixture("schema1-default-password.json");
        String ownerId = store.ownerAccount().id;
        // load() alone leaves the file as it was; only the boot step changes it
        assertTrue(store.verifyPassword(ownerId, "password".toCharArray()));
        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));

        assertTrue(store.upgradeLegacyDefaultPassword());

        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
        assertTrue(store.verifyPassword(ownerId, fileLines().get(1).toCharArray()));
        assertTrue(store.mustChangePassword(ownerId));
        // the upgrade is persisted
        assertFalse(store().verifyPassword(ownerId, "password".toCharArray()));
    }

    @Test
    void changedPasswordNotUpgraded() throws Exception {
        DashboardAuthStore store = storeFromFixture("schema1-plain.json");
        String ownerId = store.ownerAccount().id;
        assertFalse(store.mustChangePassword(ownerId));

        assertFalse(store.upgradeLegacyDefaultPassword());

        assertFalse(Files.exists(dir.resolve(FirstPassword.FILE_NAME)));
        assertNotNull(store.ownerAccount().password);
    }

    @Test
    void mustChangeWithAnotherPasswordNotUpgraded() throws Exception {
        DashboardAuthStore store = store();
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        String random = fileLines().get(1);

        assertFalse(store.upgradeLegacyDefaultPassword());

        assertTrue(store.verifyPassword(ownerId, random.toCharArray()));
    }
}
