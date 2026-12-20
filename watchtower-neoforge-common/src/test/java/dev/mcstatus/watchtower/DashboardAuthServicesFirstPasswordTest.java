package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.WatchtowerStorageTest.Entry;
import dev.mcstatus.watchtower.WatchtowerStorageTest.RecordingLogger;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.AuthKeyStore;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.auth.FirstPassword;
import dev.mcstatus.watchtower.core.auth.PasswordHasher;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.event.Level;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R37 task 2: what the boot step prints and writes for the first sign-in password. */
class DashboardAuthServicesFirstPasswordTest {
    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private ServerContext bind(RecordingLogger log) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            switch (method.getName()) {
                case "serverDirectory":
                    return server;
                case "logger":
                    return log;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "stub server";
                default:
                    break;
            }
            Class<?> type = method.getReturnType();
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0;
            }
            return null;
        };
        ServerContext ctx = (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, handler);
        ModRuntime.set(ctx, null);
        return ctx;
    }

    private Path firstPasswordFile() {
        return WatchtowerFiles.root(server).resolve(FirstPassword.FILE_NAME);
    }

    private static List<String> allText(RecordingLogger log) {
        return log.entries.stream().map(Entry::text).toList();
    }

    @Test
    void freshBootWritesTheFileAndLogsOnlyTheApprovedWarn() throws Exception {
        RecordingLogger log = new RecordingLogger();
        DashboardAuthServices.init(bind(log));

        assertTrue(Files.isRegularFile(firstPasswordFile()));
        String password = Files.readAllLines(firstPasswordFile()).get(1);
        List<String> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).map(Entry::text).toList();
        assertEquals(List.of("WatchTower dashboard: first sign-in is user \"watchtower\" with the password in "
                + "watchtower/first-password.txt"), warns);
        for (String line : allText(log)) {
            assertFalse(line.contains(password), line);
            assertFalse(line.contains("password: "), line);
        }
        assertFalse(DashboardAuthServices.store().verifyPassword(
                DashboardAuthServices.store().ownerAccount().id, "password".toCharArray()));
    }

    @Test
    void bootUpgradesAnUnchangedLegacyDefault() throws Exception {
        RecordingLogger log = new RecordingLogger();
        Path authPath = WatchtowerFiles.dashboardAuth(server);
        Files.createDirectories(authPath.getParent());
        DashboardAuthRecord legacy = DashboardAuthRecord.freshDefault(DashboardAuthRecord.DEFAULT_USERNAME,
                PasswordHasher.hashPassword("password".toCharArray()));
        Files.writeString(authPath, new com.google.gson.Gson().toJson(legacy), StandardCharsets.UTF_8);

        DashboardAuthServices.init(bind(log));

        DashboardAuthStore store = DashboardAuthServices.store();
        assertFalse(store.verifyPassword(store.ownerAccount().id, "password".toCharArray()));
        String password = Files.readAllLines(firstPasswordFile()).get(1);
        assertTrue(store.verifyPassword(store.ownerAccount().id, password.toCharArray()));
        assertEquals(1, log.entries.stream().filter(e -> e.level() == Level.WARN
                && e.text().contains("first-password.txt")).count());
        for (String line : allText(log)) {
            assertFalse(line.contains(password), line);
        }
    }

    @Test
    void bootLeavesAChangedPasswordAlone() throws Exception {
        RecordingLogger log = new RecordingLogger();
        Path authPath = WatchtowerFiles.dashboardAuth(server);
        Files.createDirectories(authPath.getParent());
        DashboardAuthStore seed = new DashboardAuthStore(authPath, new AuthKeyStore(WatchtowerFiles.authKey(server)));
        seed.ensureDefaultAccount();
        seed.setPassword(seed.ownerAccount().id, "my-own-new-password".toCharArray());
        assertFalse(Files.exists(firstPasswordFile()));

        DashboardAuthServices.init(bind(log));

        assertFalse(Files.exists(firstPasswordFile()));
        assertEquals(0, log.entries.stream().filter(e -> e.text().contains("first-password.txt")).count());
        assertTrue(DashboardAuthServices.store().verifyPassword(
                DashboardAuthServices.store().ownerAccount().id, "my-own-new-password".toCharArray()));
    }

    private String filePassword() throws Exception {
        return Files.readAllLines(firstPasswordFile()).get(1);
    }

    private static void assertNoLineHolds(RecordingLogger log, String secret) {
        for (Entry e : log.entries) {
            assertFalse(e.text().contains(secret), e.text());
            if (e.error() != null) {
                assertFalse(String.valueOf(e.error().getMessage()).contains(secret));
            }
        }
    }

    private void blockFirstPasswordFile() throws Exception {
        Path target = firstPasswordFile();
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep"), "x");
    }

    private void writeLegacyDefault() throws Exception {
        Path authPath = WatchtowerFiles.dashboardAuth(server);
        Files.createDirectories(authPath.getParent());
        DashboardAuthRecord legacy = DashboardAuthRecord.freshDefault(DashboardAuthRecord.DEFAULT_USERNAME,
                PasswordHasher.hashPassword("password".toCharArray()));
        Files.writeString(authPath, new com.google.gson.Gson().toJson(legacy), StandardCharsets.UTF_8);
    }

    @Test
    void passwordNeverLogged() throws Exception {
        RecordingLogger log = new RecordingLogger();
        DashboardAuthServices.init(bind(log));
        String first = filePassword();
        DashboardAuthServices.resetOwnerPassword(false);
        String reset = filePassword();
        assertFalse(first.equals(reset));

        assertNoLineHolds(log, first);
        assertNoLineHolds(log, reset);
        assertFalse(log.entries.stream().anyMatch(e -> e.text().toLowerCase().contains("password: ")));
        // the legacy upgrade path, too
        DashboardAuthServices.shutdown();
        Files.delete(WatchtowerFiles.dashboardAuth(server));
        Files.delete(firstPasswordFile());
        writeLegacyDefault();
        RecordingLogger log2 = new RecordingLogger();
        DashboardAuthServices.init(bind(log2));
        assertNoLineHolds(log2, filePassword());
    }

    @Test
    void writeFailureLogsOneErrorAndKeepsDashboardOff() throws Exception {
        blockFirstPasswordFile();
        RecordingLogger log = new RecordingLogger();

        DashboardAuthServices.init(bind(log));

        List<Entry> errors = log.entries.stream().filter(e -> e.level() == Level.ERROR).toList();
        assertEquals(1, errors.size());
        String text = errors.get(0).text();
        assertTrue(text.startsWith("WatchTower dashboard: could not write watchtower/first-password.txt ("), text);
        assertTrue(text.endsWith("). The first sign-in password was not set, so the dashboard stays off. "
                + "Fix the folder permissions and restart the server."), text);
        assertEquals(null, errors.get(0).error());
        assertEquals(0, log.entries.stream().filter(e -> e.text().equals(FirstPassword.consoleLine("watchtower"))).count());
        assertTrue(DashboardAuthServices.isUnavailable());
        assertEquals(text, DashboardAuthServices.authUnavailableMessage());
        assertFalse(DashboardAuthServices.authUnavailableMessage().contains("reset-password"));
        assertFalse(Files.exists(WatchtowerFiles.dashboardAuth(server)));
        assertFalse(Files.exists(WatchtowerFiles.root(server).resolve(FirstPassword.FILE_NAME + ".tmp")));
    }

    @Test
    void unavailableMessageKeepsTheRebuildHintForOtherFailures() {
        DashboardAuthServices.markUnavailable("Dashboard accounts could not be loaded.");
        assertTrue(DashboardAuthServices.authUnavailableMessage().contains("reset-password"));
    }

    @Test
    void resetSeamWritesTheFileAndLogsOnlyTheWarn() throws Exception {
        RecordingLogger log = new RecordingLogger();
        DashboardAuthServices.init(bind(log));
        String first = filePassword();
        DashboardAuthStore store = DashboardAuthServices.store();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "my-own-new-password".toCharArray());
        assertFalse(Files.exists(firstPasswordFile()));
        var session = DashboardAuthServices.sessions().createSession(ownerId, "watchtower", AccountRole.OWNER,
                false, false, false, 3600);
        log.entries.clear();

        DashboardAuthServices.resetOwnerPassword(false);

        String reset = filePassword();
        assertEquals(FirstPassword.FILE_HEADER, Files.readAllLines(firstPasswordFile()).get(0));
        assertTrue(store.verifyPassword(ownerId, reset.toCharArray()));
        assertFalse(store.verifyPassword(ownerId, "my-own-new-password".toCharArray()));
        assertTrue(store.mustChangePassword(ownerId));
        assertEquals(List.of(FirstPassword.consoleLine("watchtower")),
                log.entries.stream().filter(e -> e.level() == Level.WARN).map(Entry::text).toList());
        assertEquals(1, log.entries.size());
        assertNoLineHolds(log, reset);
        assertFalse(reset.equals(first));
        assertEquals(null, DashboardAuthServices.sessions().get(session.sessionId()));
    }


    @Test
    void resetSeamWritesAnAuditRowNamingTheActor() throws Exception {
        DashboardAuthServices.init(bind(new RecordingLogger()));
        DashboardAuthServices.resetOwnerPassword(true, "Steve");

        var store = dev.mcstatus.watchtower.core.audit.AuditStores.at(DashboardAuthServices.auditPath());
        store.flush();
        var rows = store.recent(20).stream().filter(r -> r.event().equals("account_password_reset")).toList();
        assertEquals(1, rows.size());
        assertEquals("Steve", rows.get(0).actor());
        assertEquals("watchtower", rows.get(0).target());
        assertEquals("clear_2fa=true", rows.get(0).detail());
    }
    @Test
    void resetSeamNamesWhatIsMissing() {
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> DashboardAuthServices.resetOwnerPassword(false));
        assertEquals("Dashboard auth is not initialized.", e.getMessage());
    }

    @Test
    void secondBootChangesNothing() throws Exception {
        DashboardAuthServices.init(bind(new RecordingLogger()));
        String first = filePassword();
        long stamp = Files.getLastModifiedTime(firstPasswordFile()).toMillis();
        DashboardAuthServices.shutdown();

        RecordingLogger second = new RecordingLogger();
        DashboardAuthServices.init(bind(second));

        assertEquals(first, filePassword());
        assertEquals(stamp, Files.getLastModifiedTime(firstPasswordFile()).toMillis());
        assertEquals(0, second.entries.stream().filter(e -> e.text().contains("first-password.txt")).count());
        assertTrue(DashboardAuthServices.store().verifyPassword(
                DashboardAuthServices.store().ownerAccount().id, first.toCharArray()));
    }

    @Test
    void secondBootAfterTheUpgradeDoesNotUpgradeAgain() throws Exception {
        writeLegacyDefault();
        DashboardAuthServices.init(bind(new RecordingLogger()));
        String upgraded = filePassword();
        long stamp = Files.getLastModifiedTime(firstPasswordFile()).toMillis();
        DashboardAuthServices.shutdown();

        RecordingLogger second = new RecordingLogger();
        DashboardAuthServices.init(bind(second));

        assertEquals(upgraded, filePassword());
        assertEquals(stamp, Files.getLastModifiedTime(firstPasswordFile()).toMillis());
        assertEquals(0, second.entries.stream().filter(e -> e.text().contains("first-password.txt")).count());
        assertTrue(DashboardAuthServices.store().verifyPassword(
                DashboardAuthServices.store().ownerAccount().id, upgraded.toCharArray()));
    }

    @Test
    void failedDeleteLogsOneWarnNamingTheFile() throws Exception {
        RecordingLogger log = new RecordingLogger();
        DashboardAuthServices.init(bind(log));
        String first = filePassword();
        Files.delete(firstPasswordFile());
        blockFirstPasswordFile();
        log.entries.clear();

        DashboardAuthServices.store().setPassword(DashboardAuthServices.store().ownerAccount().id,
                "my-own-new-password".toCharArray());

        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertEquals(1, warns.size());
        assertTrue(warns.get(0).text().contains("first-password.txt"), warns.get(0).text());
        assertNoLineHolds(log, first);
        assertNoLineHolds(log, "my-own-new-password");
    }
}
