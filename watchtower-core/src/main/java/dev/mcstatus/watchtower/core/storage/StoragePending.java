package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.util.Map;

/** Which engine move the conf still waits to make. Pure: it reads a conf and keeps nothing. */
public final class StoragePending {

    /** The value of {@code STORAGE_IMPORT} and {@code STORAGE_EXPORT} while a move waits for the next start. */
    public static final String PENDING = "pending";

    private StoragePending() {
    }

    /** True when {@code key} in {@code conf} says "pending", ignoring case and edge spaces. */
    public static boolean isPending(Map<String, String> conf, ConfKey key) {
        String v = conf.get(key.name());
        return v != null && PENDING.equalsIgnoreCase(v.strip());
    }

    /** "import", "export", or null. A null conf (unreadable) gives null. */
    public static String of(WatchtowerConf conf) {
        if (conf == null) {
            return null;
        }
        Map<String, String> present = conf.present();
        if (isPending(present, ConfKeys.STORAGE_IMPORT)) {
            return "import";
        }
        return isPending(present, ConfKeys.STORAGE_EXPORT) ? "export" : null;
    }
}
