package dev.mcstatus.watchtower.core.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Load/save dashboard-auth.json (schema 2 multi-account store) and credential operations. */
public final class DashboardAuthStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final SecureRandom RNG = new SecureRandom();
    /** The retired shared default, kept only to recognise installs that never changed it. */
    private static final String LEGACY_DEFAULT_PASSWORD = "password";

    private final Path authPath;
    private final AuthKeyStore keyStore;
    private final TotpService totpService;
    private final TotpAttempts totpAttempts = new TotpAttempts();
    private java.util.function.LongSupplier clock = () -> java.time.Instant.now().getEpochSecond();
    private DashboardAuthFile file;
    private IOException migrationWriteFailed;

    public DashboardAuthStore(Path authPath, AuthKeyStore keyStore) throws IOException {
        this.authPath = authPath;
        this.keyStore = keyStore;
        this.totpService = new TotpService(keyStore);
        this.file = loadOrNull();
    }

    public synchronized boolean exists() {
        return file != null;
    }

    /** Test seam: the time used for 2FA replay, attempt limits and setup expiry, in epoch seconds. */
    public void setClockForTest(java.util.function.LongSupplier epochSeconds) {
        this.clock = epochSeconds;
    }

    /** How a sign-in code attempt ended. */
    public enum TotpSignIn { OK, INVALID, BAD_PASSWORD, CODE_REUSED, ACCOUNT_LOCKED, SESSION_REVOKED }

    /** A password or code check was refused; {@link #outcome()} says why. */
    public static final class CodeRefused extends IllegalArgumentException {
        private final TotpSignIn outcome;

        CodeRefused(TotpSignIn outcome) {
            super("Invalid password or authenticator code");
            this.outcome = outcome;
        }

        public TotpSignIn outcome() {
            return outcome;
        }
    }

    public TotpService totpService() {
        return totpService;
    }

    public IOException migrationWriteFailure() {
        return migrationWriteFailed;
    }

    public synchronized DashboardAuthRecord findByUsername(String username) {
        if (file == null || username == null) {
            return null;
        }
        String target = username.trim();
        for (DashboardAuthRecord r : file.accounts) {
            if (!r.disabled && r.username.equalsIgnoreCase(target)) {
                return r;
            }
        }
        return null;
    }

    public synchronized DashboardAuthRecord findById(String accountId) {
        if (file == null || accountId == null) {
            return null;
        }
        for (DashboardAuthRecord r : file.accounts) {
            if (accountId.equals(r.id)) {
                return r;
            }
        }
        return null;
    }

    /** Unmodifiable snapshot of all accounts, owner accounts first. */
    public synchronized List<DashboardAuthRecord> accounts() {
        if (file == null) {
            return List.of();
        }
        List<DashboardAuthRecord> sorted = new ArrayList<>(file.accounts);
        sorted.sort(Comparator.comparingInt(
                r -> AccountRole.fromWire(r.role) == AccountRole.OWNER ? 0 : 1));
        return Collections.unmodifiableList(sorted);
    }

    public synchronized DashboardAuthRecord ownerAccount() {
        if (file == null) {
            return null;
        }
        for (DashboardAuthRecord r : file.accounts) {
            if (!r.disabled && AccountRole.fromWire(r.role) == AccountRole.OWNER) {
                return r;
            }
        }
        return null;
    }

    public synchronized GeneratedCredentials ensureDefaultAccount() throws IOException {
        if (file != null) {
            return null;
        }
        String password = FirstPassword.generate(RNG);
        PasswordHasher.HashRecord hash = PasswordHasher.hashPassword(password.toCharArray());
        DashboardAuthRecord owner = DashboardAuthRecord.freshDefault(DashboardAuthRecord.DEFAULT_USERNAME, hash);
        normalize(owner);
        // File first: if it cannot be written, no account is created and the next boot tries again.
        FirstPassword.write(watchtowerDir(), password);
        file = new DashboardAuthFile();
        file.accounts.add(owner);
        save();
        return new GeneratedCredentials(owner.username, password);
    }

    public synchronized GeneratedCredentials createAccount(String username, AccountRole role, String createdByAccountId) throws IOException {
        Objects.requireNonNull(file, "No dashboard accounts");
        String trimmed = validateUsername(username);
        if (findAnyByUsername(trimmed) != null) {
            throw new IllegalArgumentException("Username already in use");
        }
        String password = PasswordHasher.generatePassword(16);
        PasswordHasher.HashRecord hash = PasswordHasher.hashPassword(password.toCharArray());
        DashboardAuthRecord created = DashboardAuthRecord.newAccount(trimmed, role, hash, createdByAccountId);
        String before = snapshot();
        file.accounts.add(created);
        saveOrRollback(before);
        return new GeneratedCredentials(trimmed, password);
    }

    public synchronized void setRole(String accountId, AccountRole role) throws IOException {
        guardLastOwner(accountId);
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.role = role.wire();
        if (role == AccountRole.OWNER) {
            r.capabilities = new ArrayList<>();
        } else if (r.capabilities == null) {
            r.capabilities = new ArrayList<>();
        }
        saveOrRollback(before);
    }

    public synchronized void setDisabled(String accountId, boolean disabled) throws IOException {
        if (disabled) {
            guardLastOwner(accountId);
        }
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.disabled = disabled;
        saveOrRollback(before);
    }

    public synchronized void deleteAccount(String accountId) throws IOException {
        guardLastOwner(accountId);
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        file.accounts.remove(r);
        saveOrRollback(before);
    }

    public synchronized GeneratedCredentials resetAccountPassword(String accountId, boolean clear2fa) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        boolean owner = AccountRole.fromWire(r.role) == AccountRole.OWNER;
        String password = FirstPassword.generate(RNG);
        PasswordHasher.HashRecord oldPassword = r.password;
        boolean oldMustChange = r.must_change_password;
        String oldChangedAt = r.password_changed_at;
        boolean oldTotpEnabled = r.totp_enabled;
        String oldTotpSecret = r.totp_secret_enc;
        String oldPendingSecret = r.totp_pending_secret_enc;
        String oldPendingAt = r.totp_pending_at;
        List<String> oldRecovery = r.recovery_code_hashes;
        // File first: if it cannot be written the old password stays and nothing changes.
        if (owner) {
            FirstPassword.write(watchtowerDir(), password);
        }
        r.password = PasswordHasher.hashPassword(password.toCharArray());
        r.must_change_password = true;
        r.password_changed_at = null;
        if (clear2fa) {
            r.totp_enabled = false;
            r.totp_secret_enc = null;
            r.totp_pending_secret_enc = null;
            r.totp_pending_at = null;
            r.recovery_code_hashes = new ArrayList<>();
        }
        try {
            save();
        } catch (IOException | RuntimeException e) {
            r.password = oldPassword;
            r.must_change_password = oldMustChange;
            r.password_changed_at = oldChangedAt;
            r.totp_enabled = oldTotpEnabled;
            r.totp_secret_enc = oldTotpSecret;
            r.totp_pending_secret_enc = oldPendingSecret;
            r.totp_pending_at = oldPendingAt;
            r.recovery_code_hashes = oldRecovery;
            if (owner) {
                // The new file holds a password that never took effect.
                FirstPassword.delete(watchtowerDir());
            }
            throw e;
        }
        return new GeneratedCredentials(r.username, password);
    }

    public synchronized void recordLogin(String accountId) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.last_login_at = Instant.now().toString();
        saveOrRollback(before);
    }

    public synchronized boolean verifyPassword(String accountId, char[] password) {
        DashboardAuthRecord r = findById(accountId);
        if (r == null || r.password == null) {
            return false;
        }
        return PasswordHasher.verify(password, r.password);
    }

    public synchronized void setPassword(String accountId, char[] newPassword) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.password = PasswordHasher.hashPassword(newPassword);
        r.must_change_password = false;
        r.password_changed_at = Instant.now().toString();
        saveOrRollback(before);
        if (AccountRole.fromWire(r.role) == AccountRole.OWNER) {
            String failure = FirstPassword.delete(watchtowerDir());
            if (failure != null) {
                warn("WatchTower dashboard: could not remove watchtower/" + FirstPassword.FILE_NAME + " (" + failure
                        + "). The password in it no longer works, so you can delete the file yourself.");
            }
        }
    }

    public synchronized void changeUsername(String accountId, String newUsername) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String trimmed = validateUsername(newUsername);
        DashboardAuthRecord existing = findAnyByUsername(trimmed);
        if (existing != null && !existing.id.equals(accountId)) {
            throw new IllegalArgumentException("Username already in use");
        }
        String before = snapshot();
        r.username = trimmed;
        saveOrRollback(before);
    }

    public synchronized void setMinecraftLink(String accountId, String uuid, String name) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String normalizedUuid = normalizeMinecraftUuid(uuid);
        String trimmedName = validateMinecraftName(name);
        for (DashboardAuthRecord other : file.accounts) {
            if (other.disabled || other.id.equals(accountId)) {
                continue;
            }
            if (normalizedUuid.equalsIgnoreCase(nullToEmpty(other.minecraft_uuid))) {
                throw new IllegalArgumentException("Minecraft player already linked to another account");
            }
        }
        String before = snapshot();
        r.minecraft_uuid = normalizedUuid;
        r.minecraft_name = trimmedName;
        saveOrRollback(before);
    }

    public synchronized void clearMinecraftLink(String accountId) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.minecraft_uuid = null;
        r.minecraft_name = null;
        saveOrRollback(before);
    }

    /** Persist dashboard appearance prefs for an account (theme and accent only; the zone is left as it is). */
    public synchronized void updateAppearance(String accountId, String theme, String accent) throws IOException {
        updateAppearance(accountId, theme, accent, null);
    }

    /**
     * Persist dashboard prefs for an account. Every field is optional: null or blank leaves the stored value as it
     * is. At least one must be given. A bad value throws
     * {@link IllegalArgumentException} and nothing is saved.
     */
    public synchronized void updateAppearance(String accountId, String theme, String accent, String timezone)
            throws IOException {
        updateAppearance(accountId, theme, accent, timezone, false);
    }

    /**
     * Same as the four-argument form, plus {@code clearTimezone}: true puts the zone back to unset (the Desk's
     * "browser default"). Clearing counts as something to save, and wins over a blank zone.
     */
    public synchronized void updateAppearance(String accountId, String theme, String accent, String timezone,
            boolean clearTimezone) throws IOException {
        updateAppearance(accountId, theme, accent, timezone, clearTimezone, null, null, null);
    }

    /**
     * Same as the five-argument form, plus the board display prefs: {@code density} (compact, comfortable, roomy),
     * {@code scanlines} (null leaves it as it is) and {@code clock} (24h, 12h, off). Null or blank leaves a stored
     * value as it is. A bad value throws {@link IllegalArgumentException} and nothing is saved.
     */
    public synchronized void updateAppearance(String accountId, String theme, String accent, String timezone,
            boolean clearTimezone, String density, Boolean scanlines, String clock) throws IOException {
        updateAppearance(accountId, theme, accent, timezone, clearTimezone, density, scanlines, clock, null);
    }

    /**
     * Same as the eight-argument form, plus {@code font} (watchtower, system, atkinson or opendyslexic). Null or blank
     * leaves the stored font as it is.
     */
    public synchronized void updateAppearance(String accountId, String theme, String accent, String timezone,
            boolean clearTimezone, String density, Boolean scanlines, String clock, String font) throws IOException {
        updateAppearance(accountId, theme, accent, timezone, clearTimezone, density, scanlines, clock, font, null, null);
    }

    /**
     * Same as the nine-argument form, plus {@code spacing} (normal or roomy) and {@code motion} (system or reduce).
     * Unlike the older fields, a value that is not one of these is saved as the default, not refused. Null or
     * blank leaves the stored value as it is.
     */
    public synchronized void updateAppearance(String accountId, String theme, String accent, String timezone,
            boolean clearTimezone, String density, Boolean scanlines, String clock, String font, String spacing,
            String motion) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String newTheme = normalizeUiTheme(theme);
        String newAccent = normalizeUiAccent(accent);
        String newZone = normalizeUiTimeZone(timezone);
        String newDensity = normalizeUiDensity(density);
        String newClock = normalizeUiClock(clock);
        String newFont = normalizeUiFont(font);
        String newSpacing = spacing == null || spacing.isBlank() ? null
                : "roomy".equals(spacing.trim().toLowerCase(Locale.ROOT)) ? "roomy" : "normal";
        String newMotion = motion == null || motion.isBlank() ? null
                : "reduce".equals(motion.trim().toLowerCase(Locale.ROOT)) ? "reduce" : "system";
        if (newTheme == null && newAccent == null && newZone == null && !clearTimezone
                && newDensity == null && scanlines == null && newClock == null && newFont == null
                && newSpacing == null && newMotion == null) {
            throw new IllegalArgumentException(RulebookText.say("text.common.appearance_nothing_to_save",
                    RulebookText.values()));
        }
        String before = snapshot();
        if (newTheme != null) {
            r.ui_theme = newTheme;
        }
        if (newAccent != null) {
            r.ui_accent = newAccent;
        }
        if (newZone != null) {
            r.ui_timezone = newZone;
        } else if (clearTimezone) {
            r.ui_timezone = null;
        }
        if (newDensity != null) {
            r.ui_density = newDensity;
        }
        if (scanlines != null) {
            r.ui_scanlines = scanlines;
        }
        if (newClock != null) {
            r.ui_clock = newClock;
        }
        if (newFont != null) {
            r.ui_font = newFont;
        }
        if (newSpacing != null) {
            r.ui_spacing = newSpacing;
        }
        if (newMotion != null) {
            r.ui_motion = newMotion;
        }
        saveOrRollback(before);
    }

    /** Null when nothing was given. */
    static String normalizeUiDensity(String density) {
        if (density == null || density.isBlank()) {
            return null;
        }
        String d = density.trim().toLowerCase(Locale.ROOT);
        if (!d.equals("compact") && !d.equals("comfortable") && !d.equals("roomy")) {
            throw new IllegalArgumentException(RulebookText.say("text.common.bad_density",
                    RulebookText.values("density", shortened(density.trim()))));
        }
        return d;
    }

    /** Null when nothing was given. */
    static String normalizeUiClock(String clock) {
        if (clock == null || clock.isBlank()) {
            return null;
        }
        String c = clock.trim().toLowerCase(Locale.ROOT);
        if (!c.equals("24h") && !c.equals("12h") && !c.equals("off")) {
            throw new IllegalArgumentException(RulebookText.say("text.common.bad_clock",
                    RulebookText.values("clock", shortened(clock.trim()))));
        }
        return c;
    }

    /** The stored font in its plain form, or null when it is not one of the fonts the Desk knows. */
    public static String knownUiFont(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        String f = stored.trim().toLowerCase(Locale.ROOT);
        return f.equals("watchtower") || f.equals("system") || f.equals("atkinson") || f.equals("opendyslexic") ? f : null;
    }

    /** Null when nothing was given. */
    static String normalizeUiFont(String font) {
        if (font == null || font.isBlank()) {
            return null;
        }
        String f = font.trim().toLowerCase(Locale.ROOT);
        if (!f.equals("watchtower") && !f.equals("system") && !f.equals("atkinson") && !f.equals("opendyslexic")) {
            throw new IllegalArgumentException(RulebookText.say("text.common.bad_font",
                    RulebookText.values("font", shortened(font.trim()))));
        }
        return f;
    }

    /** Null when nothing was given. */
    static String normalizeUiTheme(String theme) {
        if (theme == null || theme.isBlank()) {
            return null;
        }
        String t = theme.trim().toLowerCase(Locale.ROOT);
        if (!t.equals("light") && !t.equals("dark") && !t.equals("black") && !t.equals("system")) {
            throw new IllegalArgumentException(RulebookText.say("text.common.bad_theme",
                    RulebookText.values("theme", shortened(theme.trim()))));
        }
        return t;
    }

    /** Null when nothing was given; otherwise a zone name from the JDK's list, such as Europe/Paris or UTC. */
    static String normalizeUiTimeZone(String zone) {
        if (zone == null || zone.isBlank()) {
            return null;
        }
        String z = zone.trim();
        if (!ZoneId.getAvailableZoneIds().contains(z)) {
            throw new IllegalArgumentException(RulebookText.say("text.common.bad_timezone",
                    RulebookText.values("zone", shortened(z))));
        }
        return z;
    }

    private static String shortened(String value) {
        return value.length() > 64 ? value.substring(0, 64) + "..." : value;
    }

    static String normalizeUiAccent(String accent) {
        if (accent == null || accent.isBlank()) {
            return null;
        }
        String a = accent.trim().toLowerCase(Locale.ROOT);
        switch (a) {
            case "signal", "amber", "teal", "violet", "rose", "green", "coral", "slate" -> {
                return a;
            }
            default -> throw new IllegalArgumentException(RulebookText.say("text.common.bad_accent",
                    RulebookText.values("accent", shortened(accent.trim()))));
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Accepts dashed or undashed UUID; stores lowercase dashed form. */
    static String normalizeMinecraftUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new IllegalArgumentException("Minecraft UUID is required");
        }
        String raw = uuid.trim().replace("-", "").toLowerCase(Locale.ROOT);
        if (!raw.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid Minecraft UUID");
        }
        return raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" + raw.substring(12, 16)
                + "-" + raw.substring(16, 20) + "-" + raw.substring(20);
    }

    static String validateMinecraftName(String name) {
        String trimmed = name != null ? name.trim() : "";
        if (trimmed.isEmpty() || trimmed.length() > 16) {
            throw new IllegalArgumentException("Minecraft name must be 1-16 characters");
        }
        return trimmed;
    }

    /** A setup that was started more than this long ago cannot be confirmed. */
    static final long PENDING_SETUP_SECONDS = 10 * 60;

    /**
     * Starts (or restarts) 2FA setup. Only the pending fields change: an account that already has 2FA keeps its
     * working secret until the new one is confirmed.
     */
    public synchronized String beginTotpSetup(String accountId) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String secret = totpService.generateSecret();
        String before = snapshot();
        r.totp_pending_secret_enc = totpService.encryptSecret(secret);
        r.totp_pending_at = java.time.Instant.ofEpochSecond(clock.getAsLong()).toString();
        saveOrRollback(before);
        return secret;
    }

    public synchronized RecoveryCodeService.GeneratedCodes confirmTotpSetup(String accountId, String code) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        if (r.totp_pending_secret_enc == null || r.totp_pending_at == null) {
            throw new IllegalArgumentException("Invalid authenticator code");
        }
        long startedAt;
        try {
            startedAt = java.time.Instant.parse(r.totp_pending_at).getEpochSecond();
        } catch (java.time.format.DateTimeParseException e) {
            startedAt = Long.MIN_VALUE;
        }
        long now = clock.getAsLong();
        if (startedAt == Long.MIN_VALUE || now - startedAt > PENDING_SETUP_SECONDS) {
            throw new IllegalArgumentException("This 2FA setup expired. Start it again.");
        }
        String secret = totpService.decryptSecret(r.totp_pending_secret_enc);
        // The guarded check records the step, so this code is spent for sign-in, setup again, disable and regenerate.
        if (secret == null || !totpService.verifyCode(accountId, secret, code, now)) {
            throw new IllegalArgumentException("Invalid authenticator code");
        }
        String before = snapshot();
        r.totp_secret_enc = r.totp_pending_secret_enc;
        r.totp_pending_secret_enc = null;
        r.totp_pending_at = null;
        r.totp_enabled = true;
        RecoveryCodeService.GeneratedCodes codes = RecoveryCodeService.generate();
        r.recovery_code_hashes = new ArrayList<>(codes.hashes());
        saveOrRollback(before);
        return codes;
    }

    public synchronized void disableTotp(String sessionId, String accountId, char[] password, String totpOrRecovery)
            throws IOException {
        requireAccount(accountId);
        TotpSignIn outcome = checkCode(sessionId, accountId, password, totpOrRecovery, true);
        if (outcome != TotpSignIn.OK) {
            throw new CodeRefused(outcome);
        }
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        r.totp_enabled = false;
        r.totp_secret_enc = null;
        r.totp_pending_secret_enc = null;
        r.totp_pending_at = null;
        r.recovery_code_hashes = new ArrayList<>();
        saveOrRollback(before);
    }

    public synchronized RecoveryCodeService.GeneratedCodes regenerateRecoveryCodes(
            String sessionId, String accountId, char[] password, String totpCode) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        if (!r.totp_enabled) {
            throw new IllegalStateException("2FA is not enabled");
        }
        TotpSignIn outcome = checkCode(sessionId, accountId, password, totpCode, false);
        if (outcome != TotpSignIn.OK) {
            throw new CodeRefused(outcome);
        }
        RecoveryCodeService.GeneratedCodes codes = RecoveryCodeService.generate();
        String before = snapshot();
        r.recovery_code_hashes = new ArrayList<>(codes.hashes());
        saveOrRollback(before);
        return codes;
    }

    public synchronized boolean verifyTotpCode(String accountId, String code) {
        DashboardAuthRecord r = findById(accountId);
        if (r == null || !r.totp_enabled) {
            return false;
        }
        String secret = totpService.decryptSecret(r.totp_secret_enc);
        return totpService.verifyCode(accountId, secret, code, clock.getAsLong());
    }

    /** Sign-in code check: {@link #checkCode} without a password, with the finer outcomes folded to INVALID. */
    public synchronized TotpSignIn signInWithCode(String sessionId, String accountId, String code, boolean recovery)
            throws IOException {
        TotpSignIn outcome = checkCode(sessionId, accountId, null, code, recovery);
        return outcome == TotpSignIn.CODE_REUSED || outcome == TotpSignIn.BAD_PASSWORD ? TotpSignIn.INVALID : outcome;
    }

    /**
     * The one place a 2FA code (and, where given, the account password) is checked. It refuses while the account
     * is locked, verifies, counts every failure per session and per account (recovery codes and wrong passwords
     * too), and tells the caller when to revoke the session. Sign-in, setup again, disable and recovery
     * regenerate all go through here, so they share one counter. When 2FA is off only the password is checked.
     */
    public synchronized TotpSignIn checkCode(String sessionId, String accountId, char[] password, String code,
            boolean recovery) throws IOException {
        long now = clock.getAsLong();
        if (totpAttempts.accountLocked(accountId, now)) {
            return TotpSignIn.ACCOUNT_LOCKED;
        }
        TotpSignIn failure = null;
        if (password != null && !verifyPassword(accountId, password)) {
            failure = TotpSignIn.BAD_PASSWORD;
        } else if (totpEnabled(accountId)) {
            // A code that is right for the clock but refused was already used: say so.
            DashboardAuthRecord r = findById(accountId);
            String secret = r == null ? null : totpService.decryptSecret(r.totp_secret_enc);
            boolean ok = recovery ? verifyTotpOrRecovery(accountId, code) : verifyTotpCode(accountId, code);
            if (!ok) {
                failure = secret != null && totpService.verifyCodeAt(secret, code, now)
                        ? TotpSignIn.CODE_REUSED : TotpSignIn.INVALID;
            }
        }
        if (failure == null) {
            totpAttempts.clear(sessionId);
            return TotpSignIn.OK;
        }
        totpAttempts.recordFailure(sessionId, accountId, now);
        if (totpAttempts.sessionExhausted(sessionId, now)) {
            totpAttempts.clear(sessionId);
            return TotpSignIn.SESSION_REVOKED;
        }
        return failure;
    }

    /** True while the account's 2FA is locked after too many wrong tries (for the audit row). */
    public synchronized boolean totpLocked(String accountId) {
        return totpAttempts.accountLocked(accountId, clock.getAsLong());
    }

    public synchronized boolean verifyTotpOrRecovery(String accountId, String code) throws IOException {
        DashboardAuthRecord r = findById(accountId);
        if (r == null) {
            return false;
        }
        if (r.totp_enabled) {
            if (verifyTotpCode(accountId, code)) {
                return true;
            }
            List<String> hashes = new ArrayList<>(r.recovery_code_hashes);
            if (RecoveryCodeService.verifyAndConsume(code, hashes)) {
                r.recovery_code_hashes = hashes;
                // Plain save on purpose: if the write fails, a used recovery code must stay used in memory.
                save();
                return true;
            }
            return false;
        }
        return true;
    }

    public synchronized boolean totpEnabled(String accountId) {
        DashboardAuthRecord r = findById(accountId);
        return r != null && r.totp_enabled;
    }

    public synchronized boolean mustChangePassword(String accountId) {
        DashboardAuthRecord r = findById(accountId);
        return r != null && r.must_change_password;
    }

    public synchronized String buildOtpAuthUri(String issuer, String accountId) {
        DashboardAuthRecord r = findById(accountId);
        if (r == null) {
            return null;
        }
        String secret = totpService.decryptSecret(r.totp_secret_enc);
        if (secret == null) {
            return null;
        }
        return totpService.buildOtpAuthUri(issuer, r.username, secret);
    }

    /**
     * First-boot only: if the sole pending owner has no password hash yet, give it a random first password
     * and write it to the first-password file. Never overwrites an existing hash.
     */
    public synchronized boolean alignPendingDefaultPassword() throws IOException {
        DashboardAuthRecord owner = ownerAccount();
        if (owner == null || !owner.must_change_password || owner.password_changed_at != null) {
            return false;
        }
        if (owner.password != null) {
            return false;
        }
        String password = FirstPassword.generate(RNG);
        FirstPassword.write(watchtowerDir(), password);
        String before = snapshot();
        owner.password = PasswordHasher.hashPassword(password.toCharArray());
        try {
            saveOrRollback(before);
        } catch (IOException | RuntimeException e) {
            // The new file holds a password that never took effect.
            FirstPassword.delete(watchtowerDir());
            throw e;
        }
        return true;
    }

    /**
     * Boot step for installs made before the random first password: an owner who still must change the
     * password and whose hash matches the old shared default gets a random first password and the file.
     * Not part of load(), so reading an auth file never changes it.
     */
    public synchronized boolean upgradeLegacyDefaultPassword() throws IOException {
        lockLegacyDefaultNonOwners();
        DashboardAuthRecord owner = ownerAccount();
        if (owner == null || !owner.must_change_password || owner.password == null) {
            return false;
        }
        char[] legacy = LEGACY_DEFAULT_PASSWORD.toCharArray();
        try {
            if (!PasswordHasher.verify(legacy, owner.password)) {
                return false;
            }
        } finally {
            Arrays.fill(legacy, (char) 0);
        }
        String password = FirstPassword.generate(RNG);
        FirstPassword.write(watchtowerDir(), password);
        String before = snapshot();
        owner.password = PasswordHasher.hashPassword(password.toCharArray());
        owner.password_changed_at = null;
        try {
            saveOrRollback(before);
        } catch (IOException | RuntimeException e) {
            // The new file holds a password that never took effect.
            FirstPassword.delete(watchtowerDir());
            throw e;
        }
        return true;
    }

    /**
     * Boot step for non-owner accounts reset before the random first password: one that still must change the
     * password and whose hash matches the old shared default gets a random hash nobody knows, so it cannot sign
     * in until the owner resets it. One warning per account names the username only. A second boot finds no match.
     */
    private void lockLegacyDefaultNonOwners() throws IOException {
        if (file == null) {
            return;
        }
        List<DashboardAuthRecord> locked = new ArrayList<>();
        List<PasswordHasher.HashRecord> old = new ArrayList<>();
        char[] legacy = LEGACY_DEFAULT_PASSWORD.toCharArray();
        try {
            for (DashboardAuthRecord r : file.accounts) {
                if (AccountRole.fromWire(r.role) == AccountRole.OWNER || !r.must_change_password || r.password == null) {
                    continue;
                }
                if (PasswordHasher.verify(legacy, r.password)) {
                    locked.add(r);
                    old.add(r.password);
                }
            }
        } finally {
            Arrays.fill(legacy, (char) 0);
        }
        if (locked.isEmpty()) {
            return;
        }
        for (DashboardAuthRecord r : locked) {
            char[] unknown = FirstPassword.generate(RNG).toCharArray();
            try {
                r.password = PasswordHasher.hashPassword(unknown);
            } finally {
                Arrays.fill(unknown, (char) 0);
            }
        }
        try {
            save();
        } catch (IOException | RuntimeException e) {
            for (int i = 0; i < locked.size(); i++) {
                locked.get(i).password = old.get(i);
            }
            throw e;
        }
        for (DashboardAuthRecord r : locked) {
            warn("WatchTower dashboard: account \"" + r.username + "\" still had the old default password, so it"
                    + " is locked. The owner can reset its password from Accounts.");
        }
    }

    /** Where password-free warnings from this store go (the server log). Null drops them. */
    public void setWarningSink(java.util.function.Consumer<String> sink) {
        this.warningSink = sink;
    }

    private void warn(String message) {
        java.util.function.Consumer<String> sink = warningSink;
        if (sink != null) {
            sink.accept(message);
        }
    }

    private java.util.function.Consumer<String> warningSink;

    private Path watchtowerDir() {
        Path parent = authPath.toAbsolutePath().getParent();
        return parent != null ? parent : authPath.toAbsolutePath();
    }

    /** Refuses changes that would leave the install with no usable owner. */
    private void guardLastOwner(String accountId) {
        DashboardAuthRecord target = requireAccount(accountId);
        if (AccountRole.fromWire(target.role) != AccountRole.OWNER || target.disabled) {
            return;
        }
        long remaining = file.accounts.stream()
                .filter(r -> !r.id.equals(accountId))
                .filter(r -> !r.disabled)
                .filter(r -> AccountRole.fromWire(r.role) == AccountRole.OWNER)
                .count();
        if (remaining == 0) {
            throw new IllegalStateException("This is the only owner \u2014 promote someone else first");
        }
    }

    private DashboardAuthRecord requireAccount(String accountId) {
        DashboardAuthRecord r = findById(accountId);
        if (r == null) {
            throw new IllegalArgumentException("Unknown account");
        }
        return r;
    }

    private DashboardAuthRecord findAnyByUsername(String username) {
        if (file == null || username == null) {
            return null;
        }
        String target = username.trim();
        for (DashboardAuthRecord r : file.accounts) {
            if (r.username.equalsIgnoreCase(target)) {
                return r;
            }
        }
        return null;
    }

    private static String validateUsername(String username) {
        String trimmed = username != null ? username.trim() : "";
        if (trimmed.length() < 3 || trimmed.length() > 32) {
            throw new IllegalArgumentException("Username must be 3-32 characters");
        }
        if (!trimmed.matches("[a-zA-Z0-9_-]+")) {
            throw new IllegalArgumentException("Username may only contain letters, numbers, _ and -");
        }
        return trimmed;
    }

    private DashboardAuthFile loadOrNull() throws IOException {
        if (!Files.isRegularFile(authPath)) {
            return null;
        }
        String text = Files.readString(authPath, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            return null;
        }
        JsonObject root = GSON.fromJson(text, JsonObject.class);
        if (root == null) {
            throw new IOException("Invalid dashboard-auth.json");
        }
        if (root.has("accounts")) {
            DashboardAuthFile loaded = GSON.fromJson(root, DashboardAuthFile.class);
            if (loaded.accounts == null || loaded.accounts.isEmpty()) {
                throw new IOException("Invalid dashboard-auth.json: no accounts");
            }
            loaded.accounts.forEach(DashboardAuthStore::normalize);
            return loaded;
        }
        return migrateSchema1(text, root);
    }

    /** Schema 1 kept one credential at the top level; it becomes the owner account. */
    private DashboardAuthFile migrateSchema1(String originalText, JsonObject legacyRoot) throws IOException {
        DashboardAuthRecord legacy = GSON.fromJson(legacyRoot, DashboardAuthRecord.class);
        if (legacy == null || legacy.password == null) {
            throw new IOException("Invalid dashboard-auth.json");
        }
        legacy.role = AccountRole.OWNER.wire();
        legacy.disabled = false;
        normalize(legacy);
        DashboardAuthFile migrated = new DashboardAuthFile();
        migrated.accounts.add(legacy);
        this.file = migrated;
        backupOnce(originalText);
        try {
            save();
        } catch (IOException e) {
            // Run this boot on the in-memory result rather than locking the operator out.
            migrationWriteFailed = e;
        }
        return migrated;
    }

    /** One-time copy of the pre-1.1.18 file, never overwritten once it exists. */
    private void backupOnce(String originalText) {
        Path backup = authPath.resolveSibling(authPath.getFileName() + ".pre-1.1.18.bak");
        try {
            if (Files.exists(backup)) {
                return;
            }
            SafeFiles.writeString(backup, originalText, Durability.SYNC, true);
            AuthFilePermissions.restrictToOwner(backup);
        } catch (IOException | RuntimeException ignored) {
            // A missing backup must not stop the upgrade.
        }
    }

    /**
     * Persist capability flags for an account. Owner accounts always clear extras
     * (Owner has every known capability implicitly; {@code mods.mutate} is never required on disk).
     */
    public synchronized void setCapabilities(String accountId, List<String> capabilities) throws IOException {
        DashboardAuthRecord r = requireAccount(accountId);
        String before = snapshot();
        if (AccountRole.fromWire(r.role) == AccountRole.OWNER) {
            r.capabilities = new ArrayList<>();
        } else {
            r.capabilities = AccountCapabilities.normalize(capabilities);
        }
        saveOrRollback(before);
    }

    private static void normalize(DashboardAuthRecord r) {
        if (r.id == null || r.id.isBlank()) {
            r.id = "acc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        if (r.role == null || r.role.isBlank()) {
            r.role = AccountRole.VIEWER.wire();
        }
        if (r.recovery_code_hashes == null) {
            r.recovery_code_hashes = new ArrayList<>();
        }
        if (AccountRole.fromWire(r.role) == AccountRole.OWNER) {
            r.capabilities = new ArrayList<>();
        } else {
            r.capabilities = AccountCapabilities.normalize(r.capabilities);
        }
    }

    private String snapshot() {
        return GSON.toJson(file);
    }

    /** Saves; if the write fails the in-memory accounts go back to what the file still holds. */
    private void saveOrRollback(String before) throws IOException {
        try {
            save();
        } catch (IOException | RuntimeException e) {
            DashboardAuthFile restored = GSON.fromJson(before, DashboardAuthFile.class);
            restored.accounts.forEach(DashboardAuthStore::normalize);
            file = restored;
            throw e;
        }
    }

    private void save() throws IOException {
        syncLegacyMirror();
        Files.createDirectories(authPath.getParent());
        SafeFiles.writeString(authPath, GSON.toJson(file) + System.lineSeparator(), Durability.SYNC, true);
        AuthFilePermissions.restrictToOwner(authPath);
    }

    /** Keeps the schema 1 shaped owner fields in step so pre-1.1.18 builds can still read the file. */
    private void syncLegacyMirror() {
        DashboardAuthRecord owner = ownerAccount();
        if (owner == null) {
            return;
        }
        file.username = owner.username;
        file.password = owner.password;
        file.must_change_password = owner.must_change_password;
        file.totp_enabled = owner.totp_enabled;
        file.totp_secret_enc = owner.totp_secret_enc;
        file.recovery_code_hashes = owner.recovery_code_hashes != null
                ? new ArrayList<>(owner.recovery_code_hashes)
                : new ArrayList<>();
    }
}
