package dev.mcstatus.watchtower.core.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** On-disk dashboard account record (Gson-serializable). */
public final class DashboardAuthRecord {
    public static final int SCHEMA = 1;
    public static final String DEFAULT_USERNAME = "watchtower";

    public int schema = SCHEMA;
    public String id;
    public String username = DEFAULT_USERNAME;
    public String role = AccountRole.OWNER.wire();
    public boolean disabled = false;
    public PasswordHasher.HashRecord password;
    public boolean must_change_password = true;
    public boolean totp_enabled = false;
    public String totp_secret_enc;
    /** A new secret waiting for its first good code. Optional; absent in older files. */
    public String totp_pending_secret_enc;
    /** When the pending secret was made (ISO-8601). A pending setup older than 10 minutes is refused. */
    public String totp_pending_at;
    public List<String> recovery_code_hashes = new ArrayList<>();
    public String created_at;
    public String password_changed_at;
    public String created_by;
    public String last_login_at;
    /** Optional linked Minecraft player UUID (lowercase dashed). Empty/null = unlinked. */
    public String minecraft_uuid;
    /** Last known Minecraft name for display (max 16). */
    public String minecraft_name;
    /** UI theme mode: light|dark|black|system. Null → client default dark. */
    public String ui_theme;
    /** UI accent preset id. Null → signal. */
    public String ui_accent;
    /** Time zone name for showing times (a name like Europe/Paris). Null means the browser's own zone. */
    public String ui_timezone;
    /** Board spacing: compact|comfortable|roomy. Null reads as comfortable. */
    public String ui_density;
    /** Scanline overlay on the Desk. Null (never saved, or an old record) reads as off. */
    public Boolean ui_scanlines;
    /** Header clock: 24h|12h|off. Null reads as 24h. */
    public String ui_clock;
    /** Spacing between blocks: normal|roomy. Null reads as normal. */
    public String ui_spacing;
    /** Motion: system (follow the device) or reduce. Null reads as system. */
    public String ui_motion;
    /** Interface font: watchtower, system, atkinson or opendyslexic. Null reads as watchtower. */
    public String ui_font;
    /**
     * Optional capability flags (e.g. {@code mods.mutate}). Owner ignores this list —
     * Owners always have every known capability. Non-owners default empty.
     */
    public List<String> capabilities = new ArrayList<>();

    public DashboardAuthRecord() {
    }

    public String spacingOrDefault() {
        return "roomy".equals(ui_spacing) ? "roomy" : "normal";
    }

    public String motionOrDefault() {
        return "reduce".equals(ui_motion) ? "reduce" : "system";
    }

    public String densityOrDefault() {
        return ui_density == null || ui_density.isBlank() ? "comfortable" : ui_density;
    }

    public boolean scanlinesOn() {
        return Boolean.TRUE.equals(ui_scanlines);
    }

    public String clockOrDefault() {
        return ui_clock == null || ui_clock.isBlank() ? "24h" : ui_clock;
    }

    public static DashboardAuthRecord freshDefault(String username, PasswordHasher.HashRecord passwordHash) {
        DashboardAuthRecord r = new DashboardAuthRecord();
        r.username = username;
        r.password = passwordHash;
        r.must_change_password = true;
        r.created_at = Instant.now().toString();
        return r;
    }

    public static DashboardAuthRecord newAccount(
            String username, AccountRole role, PasswordHasher.HashRecord passwordHash, String createdByAccountId) {
        DashboardAuthRecord r = new DashboardAuthRecord();
        r.id = "acc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        r.username = username;
        r.role = role.wire();
        r.password = passwordHash;
        r.must_change_password = true;
        r.created_at = Instant.now().toString();
        r.created_by = createdByAccountId;
        return r;
    }
}
