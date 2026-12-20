package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.Path;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Everything {@link SqliteEngine#open} needs. Production code uses {@link #defaults}; tests change
 * single fields through the {@code with...} copies.
 */
public record SqliteOpenRequest(
        Path watchtowerDir,
        Path nativeDir,
        SqliteDriverLoader.ResourceSource source,
        boolean allowNetworkFs,
        int walLimitMb,
        long quickCheckCapMs,
        SqlitePragmas.PragmaReader pragmaReader,
        List<SqliteMigrations.Step> migrations,
        String fileStoreTypeOverride,
        LongSupplier freeBytes,
        int preMigrateKeep) {

    public static final int DEFAULT_WAL_LIMIT_MB = 32;
    public static final long DEFAULT_QUICK_CHECK_CAP_MS = 30_000L;
    /** How many {@code pre-migrate-*.db} backups stay when nothing in {@code watchtower.conf} says otherwise. */
    public static final int DEFAULT_PRE_MIGRATE_KEEP = 3;

    public static SqliteOpenRequest defaults(Path watchtowerDir, SqliteDriverLoader.ResourceSource source) {
        return new SqliteOpenRequest(watchtowerDir, watchtowerDir.resolve(WatchtowerFiles.NATIVE_DIR), source, false,
                DEFAULT_WAL_LIMIT_MB, DEFAULT_QUICK_CHECK_CAP_MS,
                SqlitePragmas.DEFAULT,
                SqliteMigrations.STEPS, null, null, DEFAULT_PRE_MIGRATE_KEEP);
    }

    public SqliteOpenRequest withNativeDir(Path v) {
        return new SqliteOpenRequest(watchtowerDir, v, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, pragmaReader, migrations, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    public SqliteOpenRequest withAllowNetworkFs(boolean v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, v, walLimitMb,
                quickCheckCapMs, pragmaReader, migrations, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    public SqliteOpenRequest withWalLimitMb(int v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, v,
                quickCheckCapMs, pragmaReader, migrations, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    public SqliteOpenRequest withPragmaReader(SqlitePragmas.PragmaReader v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, v, migrations, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    public SqliteOpenRequest withMigrations(List<SqliteMigrations.Step> v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, pragmaReader, v, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    public SqliteOpenRequest withFileStoreTypeOverride(String v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, pragmaReader, migrations, v, freeBytes, preMigrateKeep);
    }

    /** Tests: the free disk space the pre-migrate backup rule sees. Null (the default) reads the real disk. */
    public SqliteOpenRequest withFreeBytes(LongSupplier v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, pragmaReader, migrations, fileStoreTypeOverride, v, preMigrateKeep);
    }

    public SqliteOpenRequest withQuickCheckCapMs(long v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                v, pragmaReader, migrations, fileStoreTypeOverride, freeBytes, preMigrateKeep);
    }

    /** How many pre-migrate backups to keep; a value under 1 is stored as the default. */
    public SqliteOpenRequest withPreMigrateKeep(int v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckCapMs, pragmaReader, migrations, fileStoreTypeOverride, freeBytes,
                v < 1 ? DEFAULT_PRE_MIGRATE_KEEP : v);
    }
}
