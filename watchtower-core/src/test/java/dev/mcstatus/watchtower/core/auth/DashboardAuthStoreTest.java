package dev.mcstatus.watchtower.core.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardAuthStoreTest {

    @TempDir
    Path tempDir;

    // RC A8 (tidy-up L315): a non-owner reset before R37 kept the old shared default. Boot locks it.
    private static final String OLD_DEFAULT = "password";

    /** Owner with a chosen password, "marco" still on the old default, "nina" with her own password. */
    private DashboardAuthStore legacyNonOwnerStore(List<String> log) throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "owner-chosen-secret".toCharArray());
        store.createAccount("marco", AccountRole.ADMIN, ownerId);
        store.createAccount("nina", AccountRole.VIEWER, ownerId);
        store.setPassword(store.findByUsername("nina").id, "nina-chosen-secret".toCharArray());

        com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(Files.readString(authPath))
                .getAsJsonObject();
        for (com.google.gson.JsonElement el : root.getAsJsonArray("accounts")) {
            com.google.gson.JsonObject a = el.getAsJsonObject();
            if ("marco".equals(a.get("username").getAsString())) {
                a.add("password", new com.google.gson.Gson().toJsonTree(
                        PasswordHasher.hashPassword(OLD_DEFAULT.toCharArray())));
                a.addProperty("must_change_password", true);
                a.add("password_changed_at", com.google.gson.JsonNull.INSTANCE);
            }
        }
        Files.writeString(authPath, root.toString());
        DashboardAuthStore reloaded = new DashboardAuthStore(authPath, keys);
        reloaded.setWarningSink(log::add);
        assertTrue(reloaded.verifyPassword(reloaded.findByUsername("marco").id, OLD_DEFAULT.toCharArray()),
                "setup: marco opens with the old default");
        return reloaded;
    }

    @Test
    void bootLocksANonOwnerStillOnTheOldDefault() throws Exception {
        List<String> log = new java.util.ArrayList<>();
        DashboardAuthStore store = legacyNonOwnerStore(log);
        String marco = store.findByUsername("marco").id;

        store.upgradeLegacyDefaultPassword();

        assertFalse(store.verifyPassword(marco, OLD_DEFAULT.toCharArray()), "the old default no longer signs in");
        assertTrue(store.mustChangePassword(marco));
        assertFalse(new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"),
                new AuthKeyStore(tempDir.resolve(".auth-key"))).verifyPassword(marco, OLD_DEFAULT.toCharArray()),
                "the lock is saved");
        assertEquals(1, log.size(), log.toString());
        assertTrue(log.get(0).contains("\"marco\"") && log.get(0).contains("Accounts"), log.get(0));
    }

    @Test
    void bootLockLeavesTheOwnerAndRealPasswordsAlone() throws Exception {
        List<String> log = new java.util.ArrayList<>();
        DashboardAuthStore store = legacyNonOwnerStore(log);

        store.upgradeLegacyDefaultPassword();

        assertTrue(store.verifyPassword(store.ownerAccount().id, "owner-chosen-secret".toCharArray()));
        assertFalse(store.mustChangePassword(store.ownerAccount().id));
        String nina = store.findByUsername("nina").id;
        assertTrue(store.verifyPassword(nina, "nina-chosen-secret".toCharArray()));
        assertFalse(store.mustChangePassword(nina));
        assertTrue(log.stream().noneMatch(line -> line.contains("nina")), log.toString());
    }

    @Test
    void secondBootChangesNothingAndLogsNothing() throws Exception {
        List<String> log = new java.util.ArrayList<>();
        DashboardAuthStore store = legacyNonOwnerStore(log);
        store.upgradeLegacyDefaultPassword();
        String marcoHash = new com.google.gson.Gson().toJson(store.findByUsername("marco").password);
        String fileAfterFirst = Files.readString(tempDir.resolve("dashboard-auth.json"));
        log.clear();

        assertFalse(store.upgradeLegacyDefaultPassword());

        assertEquals(marcoHash, new com.google.gson.Gson().toJson(store.findByUsername("marco").password),
                "the second boot does not re-lock");
        assertEquals(fileAfterFirst, Files.readString(tempDir.resolve("dashboard-auth.json")));
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void bootLockLogsNoSecret() throws Exception {
        List<String> log = new java.util.ArrayList<>();
        DashboardAuthStore store = legacyNonOwnerStore(log);
        PasswordHasher.HashRecord before = store.findByUsername("marco").password;

        store.upgradeLegacyDefaultPassword();

        PasswordHasher.HashRecord after = store.findByUsername("marco").password;
        assertFalse(log.isEmpty(), "the lock is logged");
        for (String line : log) {
            for (String secret : new String[] {before.hash(), before.salt(), after.hash(), after.salt()}) {
                assertFalse(line.contains(secret), "a log line holds a hash or salt");
            }
            assertFalse(line.toLowerCase(java.util.Locale.ROOT).contains("password: "), line);
            assertFalse(line.contains("'" + OLD_DEFAULT + "'") || line.contains("\"" + OLD_DEFAULT + "\""), line);
        }
    }

    @Test
    void ensureDefaultAccountCreatesFile() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        Path keyPath = tempDir.resolve(".auth-key");
        AuthKeyStore keys = new AuthKeyStore(keyPath);
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);

        assertFalse(store.exists());
        GeneratedCredentials creds = store.ensureDefaultAccount();
        assertNotNull(creds);
        assertTrue(store.exists());
        // spec R37 3.1: a fresh install has a random first password, never the old shared one
        assertEquals(16, creds.password().length());
        assertFalse("password".equals(creds.password()));
        String ownerId = store.ownerAccount().id;
        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
        assertTrue(store.verifyPassword(ownerId, creds.password().toCharArray()));
        assertTrue(store.mustChangePassword(ownerId));
    }

    @Test
    void setPasswordClearsMustChange() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;

        store.setPassword(ownerId, "new-password-123".toCharArray());
        assertFalse(store.mustChangePassword(ownerId));
        assertTrue(store.verifyPassword(ownerId, "new-password-123".toCharArray()));
    }

    @Test
    void resetPasswordRegenerates() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "user-chosen-secret".toCharArray());

        GeneratedCredentials reset = store.resetAccountPassword(ownerId, false);
        assertNotNull(reset);
        // spec R37 3.1: a reset gives a new random password, not "password"
        assertEquals(16, reset.password().length());
        assertFalse("password".equals(reset.password()));
        assertTrue(store.mustChangePassword(ownerId));
        assertTrue(store.verifyPassword(ownerId, reset.password().toCharArray()));
        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
        assertFalse(store.verifyPassword(ownerId, "user-chosen-secret".toCharArray()));
    }

    @Test
    void alignPendingDefaultPasswordDoesNotOverwriteExistingHash() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        String legacyRandom = PasswordHasher.generatePassword(20);
        DashboardAuthRecord record = DashboardAuthRecord.freshDefault(
                DashboardAuthRecord.DEFAULT_USERNAME,
                PasswordHasher.hashPassword(legacyRandom.toCharArray())
        );
        Files.writeString(
                authPath,
                new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(record)
                        + System.lineSeparator()
        );

        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        String ownerId = store.ownerAccount().id;
        assertTrue(store.verifyPassword(ownerId, legacyRandom.toCharArray()));
        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));

        assertFalse(store.alignPendingDefaultPassword());
        assertTrue(store.verifyPassword(ownerId, legacyRandom.toCharArray()));
        assertFalse(store.verifyPassword(ownerId, "password".toCharArray()));
    }

    @Test
    void alignPendingDefaultPasswordSeedsWhenHashMissing() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        DashboardAuthRecord owner = store.ownerAccount();
        owner.password = null;
        assertTrue(store.mustChangePassword(owner.id));

        assertTrue(store.alignPendingDefaultPassword());
        // spec R37 3.1: the seeded first password is random and lives in the first-password file
        assertFalse(store.verifyPassword(owner.id, "password".toCharArray()));
        String seeded = Files.readAllLines(tempDir.resolve("first-password.txt")).get(1);
        assertTrue(store.verifyPassword(owner.id, seeded.toCharArray()));
    }

    @Test
    void totpSetupAndVerify() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        GeneratedCredentials creds = store.ensureDefaultAccount();
        assertNotNull(creds);
        String ownerId = store.ownerAccount().id;

        String secret = store.beginTotpSetup(ownerId);
        assertNotNull(secret);
        TotpService totp = store.totpService();
        String code = totp.buildOtpAuthUri("Watchtower", store.ownerAccount().username, secret);
        assertTrue(code.startsWith("otpauth://"));

        // Generate current TOTP code using library internals is hard in test;
        // use TimeBasedOneTimePasswordGenerator alternative - we'll verify via dev.samstevens
        dev.samstevens.totp.code.DefaultCodeGenerator gen =
                new dev.samstevens.totp.code.DefaultCodeGenerator(dev.samstevens.totp.code.HashingAlgorithm.SHA1);
        long counter = System.currentTimeMillis() / 1000 / 30;
        String currentCode = gen.generate(secret, counter);

        RecoveryCodeService.GeneratedCodes recovery = store.confirmTotpSetup(ownerId, currentCode);
        assertEquals(8, recovery.plainCodes().size());
        assertTrue(store.totpEnabled(ownerId));
        // The code that confirmed setup is spent; the next step's code works.
        assertFalse(store.verifyTotpCode(ownerId, currentCode));
        assertTrue(store.verifyTotpCode(ownerId, gen.generate(secret, counter + 1)));
    }

    @Test
    void recoveryCodeSingleUse() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        String secret = store.beginTotpSetup(ownerId);
        dev.samstevens.totp.code.DefaultCodeGenerator gen =
                new dev.samstevens.totp.code.DefaultCodeGenerator(dev.samstevens.totp.code.HashingAlgorithm.SHA1);
        long counter = System.currentTimeMillis() / 1000 / 30;
        String currentCode = gen.generate(secret, counter);
        RecoveryCodeService.GeneratedCodes recovery = store.confirmTotpSetup(ownerId, currentCode);
        String plain = recovery.plainCodes().get(0);

        assertTrue(store.verifyTotpOrRecovery(ownerId, plain));
        assertFalse(store.verifyTotpOrRecovery(ownerId, plain));
    }

    @Test
    void schema1FileMigratesToOwnerAccount() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        // Legacy schema 1 shape: credential fields at the top level.
        String legacy = "{\"schema\":1,\"username\":\"ella\",\"password\":"
                + new com.google.gson.Gson().toJson(PasswordHasher.hashPassword("keep-this-pw".toCharArray()))
                + ",\"must_change_password\":false,\"totp_enabled\":false,"
                + "\"recovery_code_hashes\":[],\"created_at\":\"2026-01-01T00:00:00Z\"}";
        Files.writeString(authPath, legacy);

        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);

        assertEquals(1, store.accounts().size());
        DashboardAuthRecord owner = store.findByUsername("ella");
        assertNotNull(owner);
        assertEquals(AccountRole.OWNER, AccountRole.fromWire(owner.role));
        assertNotNull(owner.id);
        assertFalse(owner.disabled);
        assertTrue(store.verifyPassword(owner.id, "keep-this-pw".toCharArray()));
        // Migration is persisted, not recomputed each boot.
        assertTrue(Files.readString(authPath).contains("\"accounts\""));
        assertTrue(new DashboardAuthStore(authPath, keys).verifyPassword(owner.id, "keep-this-pw".toCharArray()));
    }

    @Test
    void migrationKeepsForcedPasswordChangeAndDefaultPassword() throws Exception {
        // An install that never completed first login must still sign in with watchtower/password.
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthRecord legacy = DashboardAuthRecord.freshDefault(
                DashboardAuthRecord.DEFAULT_USERNAME,
                PasswordHasher.hashPassword("password".toCharArray()));
        legacy.role = null;
        legacy.id = null;
        Files.writeString(authPath, new com.google.gson.Gson().toJson(legacy));

        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        DashboardAuthRecord owner = store.ownerAccount();

        assertNotNull(owner);
        assertEquals(AccountRole.OWNER, AccountRole.fromWire(owner.role));
        assertTrue(store.mustChangePassword(owner.id));
        assertTrue(store.verifyPassword(owner.id, "password".toCharArray()));
        assertFalse(store.alignPendingDefaultPassword());
    }

    @Test
    void migrationKeeps2faAndRecoveryCodesWorking() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));

        // Build a 2FA-enabled schema 1 file the way 1.1.x wrote it.
        DashboardAuthStore seed = new DashboardAuthStore(authPath, keys);
        seed.ensureDefaultAccount();
        String seedOwner = seed.ownerAccount().id;
        String secret = seed.beginTotpSetup(seedOwner);
        dev.samstevens.totp.code.DefaultCodeGenerator gen =
                new dev.samstevens.totp.code.DefaultCodeGenerator(dev.samstevens.totp.code.HashingAlgorithm.SHA1);
        String code = gen.generate(secret, System.currentTimeMillis() / 1000 / 30);
        RecoveryCodeService.GeneratedCodes codes = seed.confirmTotpSetup(seedOwner, code);
        DashboardAuthRecord flat = seed.ownerAccount();
        flat.id = null;
        flat.role = null;
        Files.writeString(authPath, new com.google.gson.Gson().toJson(flat));

        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        String ownerId = store.ownerAccount().id;

        assertTrue(store.totpEnabled(ownerId));
        assertTrue(store.verifyTotpCode(ownerId, gen.generate(secret, System.currentTimeMillis() / 1000 / 30)));
        assertTrue(store.verifyTotpOrRecovery(ownerId, codes.plainCodes().get(0)));
    }

    @Test
    void schema2KeepsLegacyOwnerMirrorSoOlderBuildsStillParse() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "owner-real-pw".toCharArray());
        store.createAccount("marco", AccountRole.ADMIN, ownerId);

        // A pre-1.1.18 build reads the flat top-level fields and ignores "accounts".
        DashboardAuthRecord asOldBuildSeesIt = new com.google.gson.Gson()
                .fromJson(Files.readString(authPath), DashboardAuthRecord.class);
        assertNotNull(asOldBuildSeesIt.password);
        assertEquals(store.ownerAccount().username, asOldBuildSeesIt.username);
        assertTrue(PasswordHasher.verify("owner-real-pw".toCharArray(), asOldBuildSeesIt.password));
        assertFalse(asOldBuildSeesIt.must_change_password);
    }

    @Test
    void migrationWritesOneTimeBackupOfTheOriginalFile() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        Path backup = tempDir.resolve("dashboard-auth.json.pre-1.1.18.bak");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthRecord legacy = DashboardAuthRecord.freshDefault(
                "ella", PasswordHasher.hashPassword("keep-this-pw".toCharArray()));
        legacy.id = null;
        legacy.role = null;
        String original = new com.google.gson.Gson().toJson(legacy);
        Files.writeString(authPath, original);

        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        assertEquals(original, Files.readString(backup).trim());

        // Re-opening an already-migrated file must not overwrite the backup.
        store.setPassword(store.ownerAccount().id, "changed-since".toCharArray());
        new DashboardAuthStore(authPath, keys);
        assertEquals(original, Files.readString(backup).trim());
    }

    @Test
    void createAccountReturnsTempPasswordAndForcesChange() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;

        GeneratedCredentials creds = store.createAccount("marco", AccountRole.ADMIN, ownerId);

        assertEquals("marco", creds.username());
        DashboardAuthRecord created = store.findByUsername("marco");
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire(created.role));
        assertTrue(store.mustChangePassword(created.id));
        assertTrue(store.verifyPassword(created.id, creds.password().toCharArray()));
        assertEquals(ownerId, created.created_by);
    }

    @Test
    void duplicateUsernameRejectedCaseInsensitively() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        store.createAccount("marco", AccountRole.ADMIN, store.ownerAccount().id);
        assertThrows(IllegalArgumentException.class,
                () -> store.createAccount("MARCO", AccountRole.VIEWER, store.ownerAccount().id));
    }

    @Test
    void lastEnabledOwnerCannotBeDemotedDisabledOrDeleted() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);

        assertThrows(IllegalStateException.class, () -> store.setRole(ownerId, AccountRole.VIEWER));
        assertThrows(IllegalStateException.class, () -> store.setDisabled(ownerId, true));
        assertThrows(IllegalStateException.class, () -> store.deleteAccount(ownerId));
    }

    @Test
    void secondOwnerAllowsFirstToStepDown() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String firstOwner = store.ownerAccount().id;
        GeneratedCredentials second = store.createAccount("nina", AccountRole.OWNER, firstOwner);

        store.setRole(firstOwner, AccountRole.ADMIN);

        assertEquals("nina", store.ownerAccount().username);
        assertEquals(AccountRole.ADMIN, AccountRole.fromWire(store.findById(firstOwner).role));
        assertTrue(store.verifyPassword(store.findByUsername("nina").id, second.password().toCharArray()));
    }

    @Test
    void disabledAccountNotFoundByUsername() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        store.createAccount("marco", AccountRole.ADMIN, store.ownerAccount().id);
        String marcoId = store.findByUsername("marco").id;

        store.setDisabled(marcoId, true);

        assertNull(store.findByUsername("marco"));
        assertNotNull(store.findById(marcoId));
    }

    @Test
    void totpIsPerAccount() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);
        String marcoId = store.findByUsername("marco").id;

        String secret = store.beginTotpSetup(ownerId);
        dev.samstevens.totp.code.DefaultCodeGenerator gen =
                new dev.samstevens.totp.code.DefaultCodeGenerator(dev.samstevens.totp.code.HashingAlgorithm.SHA1);
        store.confirmTotpSetup(ownerId, gen.generate(secret, System.currentTimeMillis() / 1000 / 30));

        assertTrue(store.totpEnabled(ownerId));
        assertFalse(store.totpEnabled(marcoId));
    }

    @Test
    void resetAccountPasswordForcesChangeAndKeepsOtherAccounts() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);
        String marcoId = store.findByUsername("marco").id;
        store.setPassword(marcoId, "marco-chosen-pw".toCharArray());

        GeneratedCredentials reset = store.resetAccountPassword(marcoId, false);

        assertTrue(store.verifyPassword(marcoId, reset.password().toCharArray()));
        assertFalse(store.verifyPassword(marcoId, "marco-chosen-pw".toCharArray()));
        assertTrue(store.mustChangePassword(marcoId));
        // the owner keeps the random first password; "password" no longer exists (spec R37 3.1)
        String ownerFirst = Files.readAllLines(tempDir.resolve("first-password.txt")).get(1);
        assertTrue(store.verifyPassword(ownerId, ownerFirst.toCharArray()));
    }

    @Test
    void setMinecraftLinkStoresNormalizedUuidAndName() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;

        store.setMinecraftLink(ownerId, "069a79f444e94726a5befca90e38aaf5", "Notch");

        DashboardAuthRecord owner = store.findById(ownerId);
        assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5", owner.minecraft_uuid);
        assertEquals("Notch", owner.minecraft_name);
    }

    @Test
    void clearMinecraftLinkRemovesFields() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.setMinecraftLink(ownerId, "069a79f4-44e9-4726-a5be-fca90e38aaf5", "Notch");

        store.clearMinecraftLink(ownerId);

        assertNull(store.findById(ownerId).minecraft_uuid);
        assertNull(store.findById(ownerId).minecraft_name);
    }

    @Test
    void setMinecraftLinkRejectsInvalidUuid() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        assertThrows(IllegalArgumentException.class,
                () -> store.setMinecraftLink(store.ownerAccount().id, "not-a-uuid", "Steve"));
    }

    @Test
    void setMinecraftLinkRejectsDuplicateOnEnabledAccount() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);
        String marcoId = store.findByUsername("marco").id;
        String uuid = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
        store.setMinecraftLink(ownerId, uuid, "Notch");

        assertThrows(IllegalArgumentException.class,
                () -> store.setMinecraftLink(marcoId, uuid, "Notch"));
    }

    @Test
    void updateAppearancePersistsThemeAndAccent() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, "black", "teal");
        DashboardAuthRecord r = store.findById(ownerId);
        assertEquals("black", r.ui_theme);
        assertEquals("teal", r.ui_accent);

        // Reload from disk
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        DashboardAuthRecord again = reloaded.findById(ownerId);
        assertEquals("black", again.ui_theme);
        assertEquals("teal", again.ui_accent);
    }

    @Test
    void updateAppearanceRejectsInvalid() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        assertThrows(IllegalArgumentException.class,
                () -> store.updateAppearance(ownerId, "neon", "signal"));
        assertThrows(IllegalArgumentException.class,
                () -> store.updateAppearance(ownerId, "dark", "hotpink"));
    }

    @Test
    void zoneOnlySaveKeepsThemeAndAccent() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, "black", "teal", null);
        store.updateAppearance(ownerId, "", "", "Asia/Tokyo");
        DashboardAuthRecord r = store.findById(ownerId);
        assertEquals("black", r.ui_theme);
        assertEquals("teal", r.ui_accent);
        assertEquals("Asia/Tokyo", r.ui_timezone);

        // A theme-only save keeps the zone.
        store.updateAppearance(ownerId, "light", null, null);
        assertEquals("Asia/Tokyo", store.findById(ownerId).ui_timezone);
        assertEquals("light", store.findById(ownerId).ui_theme);

        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        assertEquals("Asia/Tokyo", reloaded.findById(ownerId).ui_timezone);
    }

    @Test
    void clearZoneUnsetsItAndKeepsThemeAndAccent() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, "black", "teal", "Asia/Tokyo");
        store.updateAppearance(ownerId, null, null, null, true);
        DashboardAuthRecord r = store.findById(ownerId);
        assertNull(r.ui_timezone);
        assertEquals("black", r.ui_theme);
        assertEquals("teal", r.ui_accent);
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        assertNull(reloaded.findById(ownerId).ui_timezone);
    }

    @Test
    void clearZoneOnUnsetAccountIsAllowedAndOthersAreUntouched() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("vera", AccountRole.VIEWER, ownerId);
        String viewerId = store.findByUsername("vera").id;
        store.updateAppearance(ownerId, null, null, "Europe/Paris");
        store.updateAppearance(viewerId, null, null, null, true);
        assertNull(store.findById(viewerId).ui_timezone);
        assertEquals("Europe/Paris", store.findById(ownerId).ui_timezone);
    }

    @Test
    void blankOrAbsentZoneLeavesItAsIs() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, "Asia/Tokyo");
        store.updateAppearance(ownerId, "dark", null, "  ", false);
        store.updateAppearance(ownerId, "light", null, null, false);
        assertEquals("Asia/Tokyo", store.findById(ownerId).ui_timezone);
    }

    @Test
    void clearZoneWithThemeSavesBoth() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, "Asia/Tokyo");
        store.updateAppearance(ownerId, "dark", null, null, true);
        assertNull(store.findById(ownerId).ui_timezone);
        assertEquals("dark", store.findById(ownerId).ui_theme);
    }

    @Test
    void badZoneRefused() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, "Europe/Paris");
        for (String bad : new String[] {"Mars/Base", "+05:00", "GMT+2", "europe/paris", "Not a zone"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> store.updateAppearance(ownerId, null, null, bad), bad);
            assertTrue(e.getMessage().contains("time zone"), e.getMessage());
        }
        assertEquals("Europe/Paris", store.findById(ownerId).ui_timezone);
    }

    @Test
    void nothingToSaveRefused() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        assertThrows(IllegalArgumentException.class, () -> store.updateAppearance(ownerId, null, " ", ""));
    }

    @Test
    void zoneTrimmedAndUtcAccepted() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, " UTC ");
        assertEquals("UTC", store.findById(ownerId).ui_timezone);
    }

    @Test
    void displayPrefsDefaultWhenNeverSet() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        DashboardAuthRecord r = store.findById(store.ownerAccount().id);
        assertEquals("comfortable", r.densityOrDefault());
        assertFalse(r.scanlinesOn());
        assertEquals("24h", r.clockOrDefault());
        assertNull(r.ui_density);
        assertNull(r.ui_scanlines);
        assertNull(r.ui_clock);
    }

    @Test
    void displayPrefsSaveAndRoundTrip() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, null, false, "compact", Boolean.TRUE, "12h");
        DashboardAuthRecord r = store.findById(ownerId);
        assertEquals("compact", r.densityOrDefault());
        assertTrue(r.scanlinesOn());
        assertEquals("12h", r.clockOrDefault());

        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        DashboardAuthRecord again = reloaded.findById(ownerId);
        assertEquals("compact", again.densityOrDefault());
        assertTrue(again.scanlinesOn());
        assertEquals("12h", again.clockOrDefault());

        // Each value the board offers is accepted, and an unsent field keeps what was saved.
        for (String density : new String[] {"compact", "comfortable", "roomy"}) {
            store.updateAppearance(ownerId, null, null, null, false, density, null, null);
            assertEquals(density, store.findById(ownerId).densityOrDefault());
        }
        for (String clock : new String[] {"24h", "12h", "off"}) {
            store.updateAppearance(ownerId, null, null, null, false, null, null, clock);
            assertEquals(clock, store.findById(ownerId).clockOrDefault());
        }
        store.updateAppearance(ownerId, null, null, null, false, null, Boolean.FALSE, null);
        assertFalse(store.findById(ownerId).scanlinesOn());
        assertEquals("off", store.findById(ownerId).clockOrDefault());
        assertEquals("roomy", store.findById(ownerId).densityOrDefault());
    }

    @Test
    void displayPrefsRejectInvalidAndChangeNothing() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, null, false, "roomy", Boolean.TRUE, "off");
        assertThrows(IllegalArgumentException.class,
                () -> store.updateAppearance(ownerId, null, null, null, false, "tiny", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> store.updateAppearance(ownerId, "dark", null, null, false, null, null, "25h"));
        DashboardAuthRecord r = store.findById(ownerId);
        assertEquals("roomy", r.densityOrDefault());
        assertEquals("off", r.clockOrDefault());
        assertNull(r.ui_theme);
    }

    @Test
    void scanlinesAloneCountsAsSomethingToSave() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, null, null, null, false, null, Boolean.TRUE, null);
        assertTrue(store.findById(ownerId).scanlinesOn());
    }

    @Test
    void oldRecordWithoutDisplayPrefsReadsDefaults() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, "dark", "signal");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        DashboardAuthRecord r = reloaded.findById(ownerId);
        assertEquals("comfortable", r.densityOrDefault());
        assertFalse(r.scanlinesOn());
        assertEquals("24h", r.clockOrDefault());
    }

    @Test
    void oldRecordLoads() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.updateAppearance(ownerId, "dark", "signal");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore reloaded = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"), keys);
        assertEquals("dark", reloaded.findById(ownerId).ui_theme);
        assertNull(reloaded.findById(ownerId).ui_timezone);
    }

    @Test
    void viewerSavesOwnZoneOnly() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("vera", AccountRole.VIEWER, ownerId);
        String viewerId = store.findByUsername("vera").id;
        store.updateAppearance(viewerId, null, null, "America/Chicago");
        assertEquals("America/Chicago", store.findById(viewerId).ui_timezone);
        assertNull(store.findById(ownerId).ui_timezone);
    }

    @Test
    void setCapabilitiesGrantsAdminMutateAndClearsOwnerExtras() throws Exception {
        DashboardAuthStore store = freshStoreWithOwner();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.ADMIN, ownerId);
        String marcoId = store.findByUsername("marco").id;

        assertFalse(AccountCapabilities.canMutateMods(store.findById(marcoId)));
        store.setCapabilities(marcoId, List.of(AccountCapabilities.MODS_MUTATE, "unknown"));
        assertEquals(List.of(AccountCapabilities.MODS_MUTATE), store.findById(marcoId).capabilities);
        assertTrue(AccountCapabilities.canMutateMods(store.findById(marcoId)));

        store.setCapabilities(ownerId, List.of(AccountCapabilities.MODS_MUTATE));
        assertTrue(store.findById(ownerId).capabilities.isEmpty());
        assertTrue(AccountCapabilities.canMutateMods(store.findById(ownerId)));
    }

    @Test
    void concurrentTotpEnrollDoesNotDropOwnerRole() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.setPassword(ownerId, "owner-secret-1".toCharArray());
        SessionManager sessions = new SessionManager(keys);

        int loops = 80;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> boom = new java.util.concurrent.atomic.AtomicReference<>();

        pool.submit(() -> {
            try {
                start.await();
                for (int i = 0; i < loops; i++) {
                    store.beginTotpSetup(ownerId);
                }
            } catch (Throwable t) {
                boom.compareAndSet(null, t);
            }
        });
        pool.submit(() -> {
            try {
                start.await();
                for (int i = 0; i < loops; i++) {
                    DashboardAuthRecord acc = store.findByUsername("watchtower");
                    AccountRole role = AccountRole.fromWire(acc.role);
                    sessions.createSession(acc.id, acc.username, role, false, false, true, 60);
                    store.recordLogin(acc.id);
                }
            } catch (Throwable t) {
                boom.compareAndSet(null, t);
            }
        });

        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS));
        if (boom.get() != null) {
            throw new AssertionError(boom.get());
        }

        DashboardAuthStore reloaded = new DashboardAuthStore(authPath, keys);
        assertEquals(AccountRole.OWNER, AccountRole.fromWire(reloaded.ownerAccount().role));
        assertEquals(AccountRole.OWNER, AccountRole.fromWire(store.ownerAccount().role));
    }

    private DashboardAuthStore freshStoreWithOwner() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        return store;
    }

    /** Makes the next save fail: the account file's path becomes a folder that is not empty. */
    private static void breakSaves(Path authPath) throws Exception {
        Files.delete(authPath);
        Files.createDirectories(authPath);
        Files.writeString(authPath.resolve("keep"), "x");
    }

    @Test
    void failedSaveRollsBackTheInMemoryAccounts() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        DashboardAuthStore store = new DashboardAuthStore(authPath, new AuthKeyStore(tempDir.resolve(".auth-key")));
        store.ensureDefaultAccount();
        String ownerId = store.ownerAccount().id;
        store.createAccount("marco", AccountRole.VIEWER, ownerId);
        String marcoId = store.findByUsername("marco").id;
        store.setPassword(marcoId, "marco-first-secret".toCharArray());
        breakSaves(authPath);

        assertThrows(java.io.IOException.class, () -> store.createAccount("newbie", AccountRole.VIEWER, ownerId));
        assertNull(store.findByUsername("newbie"), "an account that was never saved must not exist");

        assertThrows(java.io.IOException.class, () -> store.setRole(marcoId, AccountRole.ADMIN));
        assertEquals(AccountRole.VIEWER, AccountRole.fromWire(store.findByUsername("marco").role));

        assertThrows(java.io.IOException.class,
                () -> store.setPassword(marcoId, "marco-second-secret".toCharArray()));
        assertTrue(store.verifyPassword(marcoId, "marco-first-secret".toCharArray()));
        assertFalse(store.verifyPassword(marcoId, "marco-second-secret".toCharArray()));
    }

    // ---- Every method that changes an account puts the whole record back when the save fails. ----

    private DashboardAuthStore rollbackStore;
    private Path rollbackAuthPath;
    private String rollbackOwnerId;
    private String rollbackMarcoId;

    private void seedRollbackStore() throws Exception {
        rollbackAuthPath = tempDir.resolve("dashboard-auth.json");
        rollbackStore = new DashboardAuthStore(rollbackAuthPath, new AuthKeyStore(tempDir.resolve(".auth-key")));
        rollbackStore.ensureDefaultAccount();
        rollbackOwnerId = rollbackStore.ownerAccount().id;
        rollbackStore.createAccount("marco", AccountRole.VIEWER, rollbackOwnerId);
        rollbackMarcoId = rollbackStore.findByUsername("marco").id;
    }

    /** Breaks saves, runs the change, and checks that every account is exactly as it was. */
    private void assertWholeFileRolledBack(org.junit.jupiter.api.function.Executable change) throws Exception {
        com.google.gson.Gson gson = new com.google.gson.Gson();
        String before = gson.toJson(rollbackStore.accounts());
        breakSaves(rollbackAuthPath);
        assertThrows(java.io.IOException.class, change);
        assertEquals(before, gson.toJson(rollbackStore.accounts()), "the failed save left the accounts as they were");
    }

    @Test
    void failedSaveRestoresCreateAccount() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.createAccount("newbie", AccountRole.VIEWER, rollbackOwnerId));
    }

    @Test
    void failedSaveRestoresSetRoleAndItsCapabilities() throws Exception {
        seedRollbackStore();
        rollbackStore.setRole(rollbackMarcoId, AccountRole.ADMIN);
        rollbackStore.setCapabilities(rollbackMarcoId, List.of(AccountCapabilities.MODS_MUTATE));
        assertWholeFileRolledBack(() -> rollbackStore.setRole(rollbackMarcoId, AccountRole.OWNER));
        assertEquals(List.of(AccountCapabilities.MODS_MUTATE), rollbackStore.findById(rollbackMarcoId).capabilities);
    }

    @Test
    void failedSaveRestoresSetPasswordAndMustChange() throws Exception {
        seedRollbackStore();
        assertTrue(rollbackStore.mustChangePassword(rollbackMarcoId), "a new account must change its password");
        assertWholeFileRolledBack(() -> rollbackStore.setPassword(rollbackMarcoId, "marco-new-secret".toCharArray()));
        assertTrue(rollbackStore.mustChangePassword(rollbackMarcoId));
    }

    @Test
    void failedSaveRestoresSetDisabled() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.setDisabled(rollbackMarcoId, true));
        assertFalse(rollbackStore.findById(rollbackMarcoId).disabled);
    }

    @Test
    void failedSaveRestoresRecordLogin() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.recordLogin(rollbackMarcoId));
        assertNull(rollbackStore.findById(rollbackMarcoId).last_login_at);
    }

    @Test
    void failedSaveRestoresAlignPendingDefaultPasswordAndDropsTheNewFirstPasswordFile() throws Exception {
        seedRollbackStore();
        rollbackStore.ownerAccount().password = null;
        com.google.gson.Gson gson = new com.google.gson.Gson();
        String before = gson.toJson(rollbackStore.accounts());
        breakSaves(rollbackAuthPath);
        assertThrows(java.io.IOException.class, () -> rollbackStore.alignPendingDefaultPassword());
        assertEquals(before, gson.toJson(rollbackStore.accounts()));
        assertFalse(Files.exists(tempDir.resolve("first-password.txt")), "a password that never took effect leaves no file");
    }

    @Test
    void failedSaveRestoresUpgradeLegacyDefaultPasswordAndDropsTheNewFirstPasswordFile() throws Exception {
        seedRollbackStore();
        rollbackStore.ownerAccount().password = PasswordHasher.hashPassword(OLD_DEFAULT.toCharArray());
        com.google.gson.Gson gson = new com.google.gson.Gson();
        String before = gson.toJson(rollbackStore.accounts());
        breakSaves(rollbackAuthPath);
        assertThrows(java.io.IOException.class, () -> rollbackStore.upgradeLegacyDefaultPassword());
        assertEquals(before, gson.toJson(rollbackStore.accounts()));
        assertTrue(rollbackStore.verifyPassword(rollbackOwnerId, OLD_DEFAULT.toCharArray()));
        assertFalse(Files.exists(tempDir.resolve("first-password.txt")));
    }

    @Test
    void failedSaveRestoresDeleteAccount() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.deleteAccount(rollbackMarcoId));
        assertNotNull(rollbackStore.findByUsername("marco"));
    }

    @Test
    void failedSaveRestoresChangeUsername() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.changeUsername(rollbackMarcoId, "marco2"));
        assertEquals("marco", rollbackStore.findById(rollbackMarcoId).username);
    }

    @Test
    void failedSaveRestoresSetMinecraftLink() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.setMinecraftLink(rollbackMarcoId,
                "069a79f4-44e9-4726-a5be-fca90e38aaf5", "Notch"));
        assertNull(rollbackStore.findById(rollbackMarcoId).minecraft_uuid);
    }

    @Test
    void failedSaveRestoresClearMinecraftLink() throws Exception {
        seedRollbackStore();
        rollbackStore.setMinecraftLink(rollbackMarcoId, "069a79f4-44e9-4726-a5be-fca90e38aaf5", "Notch");
        assertWholeFileRolledBack(() -> rollbackStore.clearMinecraftLink(rollbackMarcoId));
        assertNotNull(rollbackStore.findById(rollbackMarcoId).minecraft_uuid);
    }

    @Test
    void failedSaveRestoresUpdateAppearance() throws Exception {
        seedRollbackStore();
        String theme = rollbackStore.findById(rollbackMarcoId).ui_theme;
        assertWholeFileRolledBack(() -> rollbackStore.updateAppearance(rollbackMarcoId, "dark", null));
        assertEquals(theme, rollbackStore.findById(rollbackMarcoId).ui_theme);
    }

    @Test
    void failedSaveRestoresSetCapabilities() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() ->
                rollbackStore.setCapabilities(rollbackMarcoId, List.of(AccountCapabilities.MODS_MUTATE)));
        assertTrue(rollbackStore.findById(rollbackMarcoId).capabilities.isEmpty());
    }

    @Test
    void failedSaveRestoresBeginTotpSetup() throws Exception {
        seedRollbackStore();
        assertWholeFileRolledBack(() -> rollbackStore.beginTotpSetup(rollbackMarcoId));
        assertNull(rollbackStore.findById(rollbackMarcoId).totp_pending_secret_enc);
    }

    private static final dev.samstevens.totp.code.DefaultCodeGenerator TOTP_GEN =
            new dev.samstevens.totp.code.DefaultCodeGenerator(dev.samstevens.totp.code.HashingAlgorithm.SHA1);

    @Test
    void failedSaveRestoresConfirmTotpSetup() throws Exception {
        seedRollbackStore();
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_900_000_000L);
        rollbackStore.setClockForTest(now::get);
        String secret = rollbackStore.beginTotpSetup(rollbackMarcoId);
        String code = TOTP_GEN.generate(secret, now.get() / 30);
        assertWholeFileRolledBack(() -> rollbackStore.confirmTotpSetup(rollbackMarcoId, code));
        assertFalse(rollbackStore.totpEnabled(rollbackMarcoId), "2FA is not on when its save failed");
    }

    /** Marco with 2FA on and a known password, then the file broken. Returns the code for a later step. */
    private String marcoWithTotpOn(java.util.concurrent.atomic.AtomicLong now, long laterBySeconds) throws Exception {
        seedRollbackStore();
        rollbackStore.setClockForTest(now::get);
        rollbackStore.setPassword(rollbackMarcoId, "marco-known-secret".toCharArray());
        String secret = rollbackStore.beginTotpSetup(rollbackMarcoId);
        rollbackStore.confirmTotpSetup(rollbackMarcoId, TOTP_GEN.generate(secret, now.get() / 30));
        now.addAndGet(laterBySeconds);
        return TOTP_GEN.generate(secret, now.get() / 30);
    }

    @Test
    void failedSaveRestoresDisableTotp() throws Exception {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_900_000_000L);
        String code = marcoWithTotpOn(now, 90);
        assertWholeFileRolledBack(() -> rollbackStore.disableTotp("sess-1", rollbackMarcoId,
                "marco-known-secret".toCharArray(), code));
        assertTrue(rollbackStore.totpEnabled(rollbackMarcoId), "2FA stays on when the save that turns it off failed");
    }

    @Test
    void failedSaveRestoresRegenerateRecoveryCodes() throws Exception {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_900_000_000L);
        String code = marcoWithTotpOn(now, 90);
        assertWholeFileRolledBack(() -> rollbackStore.regenerateRecoveryCodes("sess-1", rollbackMarcoId,
                "marco-known-secret".toCharArray(), code));
    }

    // Beta.4 task 7.1: spacing and motion are saved with the font; density keeps its own rules.
    @Test
    void spacingMotionAndDensityRoundTrip() throws Exception {
        Path authPath = tempDir.resolve("dashboard-auth.json");
        AuthKeyStore keys = new AuthKeyStore(tempDir.resolve(".auth-key"));
        DashboardAuthStore store = new DashboardAuthStore(authPath, keys);
        store.ensureDefaultAccount();
        String id = store.ownerAccount().id;
        store.updateAppearance(id, null, null, null, false, "compact", null, null, null, "roomy", "reduce");
        DashboardAuthStore reloaded = new DashboardAuthStore(authPath, keys);
        DashboardAuthRecord r = reloaded.findById(id);
        assertEquals("roomy", r.ui_spacing);
        assertEquals("reduce", r.ui_motion);
        assertEquals("compact", r.ui_density);
    }

    @Test
    void anUnknownSpacingOrMotionFallsBackToTheDefault() throws Exception {
        DashboardAuthStore store = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"),
                new AuthKeyStore(tempDir.resolve(".auth-key")));
        store.ensureDefaultAccount();
        String id = store.ownerAccount().id;
        store.updateAppearance(id, null, null, null, false, null, null, null, null, "huge", "wobbly");
        assertEquals("normal", store.findById(id).ui_spacing);
        assertEquals("system", store.findById(id).ui_motion);
    }

    @Test
    void anOldLoginFileLoadsWithTheDefaults() throws Exception {
        DashboardAuthStore store = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"),
                new AuthKeyStore(tempDir.resolve(".auth-key")));
        store.ensureDefaultAccount();
        DashboardAuthRecord r = store.ownerAccount();
        assertNull(r.ui_spacing);
        assertNull(r.ui_motion);
        assertEquals("normal", r.spacingOrDefault());
        assertEquals("system", r.motionOrDefault());
        assertEquals("comfortable", r.densityOrDefault());
    }
}
