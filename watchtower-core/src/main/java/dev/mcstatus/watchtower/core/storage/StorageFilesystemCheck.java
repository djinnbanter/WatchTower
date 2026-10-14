package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** Decides whether the watchtower folder sits on a filesystem SQLite can safely use. */
public final class StorageFilesystemCheck {

    public enum Verdict { OK, WARN_UNKNOWN, REFUSED_NETWORK }

    private static final Set<String> NETWORK_TYPES = Set.of(
            "nfs", "nfs4", "cifs", "smb", "smbfs", "smb2", "smb3", "9p", "gluster", "glusterfs", "ceph");

    private static final Set<String> LOCAL_TYPES = Set.of(
            "ntfs", "refs", "ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "apfs", "hfs", "tmpfs", "f2fs");

    private StorageFilesystemCheck() {
    }

    public static Verdict classify(String absolutePath, String fileStoreType, boolean allowNetwork) {
        String type = fileStoreType == null ? "" : fileStoreType.trim().toLowerCase(Locale.ROOT);
        boolean unc = absolutePath != null && absolutePath.startsWith("\\\\");
        // fuseblk is a local NTFS/exFAT disk on Linux, so it is not a network type.
        boolean network = unc || NETWORK_TYPES.contains(type)
                || (type.startsWith("fuse") && !type.equals("fuseblk"));
        if (network) {
            return allowNetwork ? Verdict.OK : Verdict.REFUSED_NETWORK;
        }
        if (LOCAL_TYPES.contains(type)) {
            return Verdict.OK;
        }
        return Verdict.WARN_UNKNOWN;
    }

    /** The filesystem type of the folder, or null when it cannot be read. */
    public static String typeOf(Path dir) {
        try {
            return Files.getFileStore(dir).type();
        } catch (IOException e) {
            return null;
        }
    }
}
