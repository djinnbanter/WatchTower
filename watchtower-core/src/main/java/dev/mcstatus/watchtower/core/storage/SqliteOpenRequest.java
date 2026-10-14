package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.Path;
import java.util.List;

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
        long quickCheckThresholdBytes,
        SqlitePragmas.PragmaReader pragmaReader,
        List<SqliteMigrations.Step> migrations,
        String fileStoreTypeOverride) {

    public static final int DEFAULT_WAL_LIMIT_MB = 32;
    public static final long DEFAULT_QUICK_CHECK_THRESHOLD_BYTES = 256L * 1024L * 1024L;

    public static SqliteOpenRequest defaults(Path watchtowerDir, SqliteDriverLoader.ResourceSource source) {
        return new SqliteOpenRequest(watchtowerDir, watchtowerDir.resolve(WatchtowerFiles.NATIVE_DIR), source, false,
                DEFAULT_WAL_LIMIT_MB, DEFAULT_QUICK_CHECK_THRESHOLD_BYTES, SqlitePragmas.DEFAULT,
                SqliteMigrations.STEPS, null);
    }

    public SqliteOpenRequest withNativeDir(Path v) {
        return new SqliteOpenRequest(watchtowerDir, v, source, allowNetworkFs, walLimitMb,
                quickCheckThresholdBytes, pragmaReader, migrations, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withAllowNetworkFs(boolean v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, v, walLimitMb,
                quickCheckThresholdBytes, pragmaReader, migrations, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withWalLimitMb(int v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, v,
                quickCheckThresholdBytes, pragmaReader, migrations, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withQuickCheckThresholdBytes(long v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                v, pragmaReader, migrations, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withPragmaReader(SqlitePragmas.PragmaReader v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckThresholdBytes, v, migrations, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withMigrations(List<SqliteMigrations.Step> v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckThresholdBytes, pragmaReader, v, fileStoreTypeOverride);
    }

    public SqliteOpenRequest withFileStoreTypeOverride(String v) {
        return new SqliteOpenRequest(watchtowerDir, nativeDir, source, allowNetworkFs, walLimitMb,
                quickCheckThresholdBytes, pragmaReader, migrations, v);
    }
}
