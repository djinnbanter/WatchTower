package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.core.auth.AuthKeyStore;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.auth.FirstPassword;
import dev.mcstatus.watchtower.core.auth.GeneratedCredentials;
import dev.mcstatus.watchtower.core.auth.LoginRateLimiter;
import dev.mcstatus.watchtower.core.auth.SessionManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;

/** Per-server dashboard auth services (initialized on server start). */
public final class DashboardAuthServices {
    private static Path auditPath;
    /** The world whose handle holds the audit log. Null until {@link #init} (or the test seam) sets it. */
    private static Path auditServerDir;
    private static DashboardAuthStore authStore;
    private static AuthKeyStore keyStore;
    private static SessionManager sessionManager;
    private static LoginRateLimiter rateLimiter;
    private static FailedLoginAudit failedLoginAudit;
    static final String SWEEP_JOB = "auth-sweep";
    private static volatile JobHandle sweeper;
    private static boolean freshAccountCreated;
    private static String unavailableReason;
    private static String firstPasswordFailure;

    private DashboardAuthServices() {
    }

    public static void init(ServerContext server) throws IOException {
        freshAccountCreated = false;
        unavailableReason = null;
        firstPasswordFailure = null;
        auditPath = WatchtowerPaths.auditLogPath(server);
        auditServerDir = server.serverDirectory();
        try {
            keyStore = new AuthKeyStore(WatchtowerPaths.authKeyPath(server));
            authStore = new DashboardAuthStore(WatchtowerPaths.dashboardAuthPath(server), keyStore);
            authStore.setWarningSink(message -> ModRuntime.logger().warn(message));
            sessionManager = new SessionManager(keyStore);
            rateLimiter = new LoginRateLimiter();
            failedLoginAudit = new FailedLoginAudit(DashboardAudit::recordFailedPasswordBurst);
            startSweeper();

            if (authStore.migrationWriteFailure() != null) {
                ModRuntime.logger().warn(
                        "[Watchtower] Account file could not be saved. Running from memory this boot; "
                                + "fix disk permissions on watchtower/dashboard-auth.json"
                );
            }

            boolean firstPasswordWritten;
            try {
                firstPasswordWritten = authStore.alignPendingDefaultPassword();
                if (authStore.upgradeLegacyDefaultPassword()) {
                    firstPasswordWritten = true;
                }
                if (!authStore.exists()) {
                    GeneratedCredentials creds = authStore.ensureDefaultAccount();
                    if (creds != null) {
                        freshAccountCreated = true;
                        firstPasswordWritten = true;
                    }
                }
            } catch (FirstPassword.WriteException e) {
                // Fails closed: no first password is set that nobody can read.
                String text = "WatchTower dashboard: could not write watchtower/" + FirstPassword.FILE_NAME + " ("
                        + e.getMessage() + "). The first sign-in password was not set, so the dashboard stays off. "
                        + "Fix the folder permissions and restart the server.";
                firstPasswordFailure = text;
                ModRuntime.logger().error(text);
                markUnavailable(text);
                return;
            }
            if (firstPasswordWritten) {
                // The password itself never reaches a log: it is only in watchtower/first-password.txt.
                ModRuntime.logger().warn(FirstPassword.consoleLine(ownerName(authStore)));
            }

            String legacyToken = ModRuntime.config().dashboardAuthToken();
            if (legacyToken != null && !legacyToken.isBlank()) {
                ModRuntime.logger().warn(
                        "dashboardAuthToken is deprecated since 1.0.0. Use username/password login instead"
                );
            }
        } catch (IOException e) {
            markUnavailable(e.toString());
            throw e;
        }
    }

    public static void shutdown() {
        stopSweeper();
        if (failedLoginAudit != null && auditPath != null) {
            failedLoginAudit.flushAll();
        }
        failedLoginAudit = null;
        if (sessionManager != null) {
            sessionManager.revokeAll();
        }
        authStore = null;
        keyStore = null;
        sessionManager = null;
        rateLimiter = null;
        auditPath = null;
        auditServerDir = null;
        unavailableReason = null;
        firstPasswordFailure = null;
        freshAccountCreated = false;
    }

    /** Once a minute: drops expired sessions, forgets old sign-in failures, writes finished failed-login rows. */
    private static void startSweeper() {
        stopSweeper();
        // A server job: sign-ins outlive a world switch, so only the server stop ends the sweep.
        try {
            sweeper = CurrentJobs.get().periodic(SWEEP_JOB, Owner.SERVER, Duration.ofSeconds(60),
                    Duration.ofSeconds(60), DashboardAuthServices::sweepNow);
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Sign-in sweep not scheduled: {}", refused.toString());
        }
    }

    private static void stopSweeper() {
        JobHandle job = sweeper;
        sweeper = null;
        if (job != null) {
            job.cancel();
        }
    }

    /** One sweep pass; the scheduler runs it every minute and a test can run it at once. */
    static void sweepNow() {
        try {
            Instant now = Instant.now();
            SessionManager sessions = sessionManager;
            if (sessions != null) {
                sessions.sweepExpired(now);
            }
            LoginRateLimiter limiter = rateLimiter;
            if (limiter != null) {
                limiter.sweep(now.getEpochSecond());
            }
            FailedLoginAudit audit = failedLoginAudit;
            if (audit != null) {
                audit.flush(now.getEpochSecond());
            }
        } catch (RuntimeException e) {
            // A failed pass must not stop the schedule.
        }
    }

    static boolean sweeperRunningForTest() {
        JobHandle job = sweeper;
        return job != null && job.isActive();
    }

    /** Test seam: points audit rows at a temp file without starting the auth services. */
    static void setAuditPathForTest(Path path) {
        auditPath = path;
        auditServerDir = path == null ? null : serverDirOfAuditLog(path);
    }

    /** The server folder whose standard audit log is {@code path}; a test seam path must be one. */
    private static Path serverDirOfAuditLog(Path path) {
        Path root = path.toAbsolutePath().normalize().getParent();
        Path dir = root == null ? null : root.getParent();
        if (dir == null || !dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(dir).toAbsolutePath().normalize()
                .equals(path.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("Not a standard audit log path: " + path);
        }
        return dir;
    }

    /**
     * The audit store for this world: the storage handle's stable view, so a rebind to memory is followed without
     * a new lookup (D31). Throws IllegalStateException before init and once the handle is closed.
     */
    static dev.mcstatus.watchtower.core.audit.AuditStore auditStore() {
        Path dir = auditServerDir;
        if (dir == null) {
            throw new IllegalStateException("The audit log is not set up yet.");
        }
        return WatchtowerStorage.handle(dir).audit();
    }

    public static Path auditPath() {
        return auditPath;
    }

    public static void markUnavailable(String reason) {
        unavailableReason = reason;
    }

    public static boolean isUnavailable() {
        return unavailableReason != null || authStore == null || sessionManager == null;
    }

    public static String unavailableReason() {
        return unavailableReason != null ? unavailableReason : "Dashboard auth is not initialized";
    }

    public static DashboardAuthStore store() {
        return authStore;
    }

    public static SessionManager sessions() {
        return sessionManager;
    }

    public static LoginRateLimiter rateLimiter() {
        return rateLimiter;
    }

    static FailedLoginAudit failedLoginAudit() {
        return failedLoginAudit;
    }

    public static boolean wasFreshAccountCreated() {
        return freshAccountCreated;
    }

    /**
     * Resets the owner's password to a new random one, signs everyone out and tells the console where the
     * password is. The password goes only to watchtower/first-password.txt, never to a log.
     *
     * @throws IllegalStateException if auth is not running or there is no owner account
     */
    public static void resetOwnerPassword(boolean clear2fa) throws IOException {
        resetOwnerPassword(clear2fa, "console");
    }

    /** The reset command from the console or a player; the audit row names who ran it. */
    public static void resetOwnerPassword(boolean clear2fa, String actor) throws IOException {
        DashboardAuthStore store = authStore;
        if (store == null) {
            throw new IllegalStateException("Dashboard auth is not initialized.");
        }
        var owner = store.ownerAccount();
        if (owner == null) {
            throw new IllegalStateException("No owner account found.");
        }
        store.resetAccountPassword(owner.id, clear2fa);
        invalidateAllSessions();
        // The console is the way back in while someone is keeping the owner locked out.
        rateLimiter().clearAccount(owner.username);
        DashboardAudit.recordCommand("account_password_reset", actor, owner.username,
                clear2fa ? "clear_2fa=true" : null);
        ModRuntime.logger().warn(FirstPassword.consoleLine(owner.username));
    }

    private static String ownerName(DashboardAuthStore store) {
        var owner = store.ownerAccount();
        return owner != null ? owner.username : dev.mcstatus.watchtower.core.auth.DashboardAuthRecord.DEFAULT_USERNAME;
    }

    /** What the 503 answer says when the dashboard accounts are not usable. */
    public static String authUnavailableMessage() {
        if (firstPasswordFailure != null) {
            return firstPasswordFailure;
        }
        return "Dashboard accounts could not be loaded. Check the server log, then run "
                + "/watchtower dashboard reset-password to rebuild the owner account.";
    }

    public static void invalidateAllSessions() {
        if (sessionManager != null) {
            sessionManager.revokeAll();
        }
    }
}
