package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.storage.StorageFilesystemCheck.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class StorageFilesystemCheckTest {

    private static final String P = "C:\\server\\watchtower";

    @Test
    void networkTypesAreRefusedUnlessAllowed() {
        String[] types = {"nfs", "nfs4", "cifs", "smb", "smbfs", "smb2", "smb3", "9p", "gluster", "glusterfs",
                "ceph", "fuse", "fuse.sshfs", "FUSE.rclone", " NFS "};
        for (String t : types) {
            assertEquals(Verdict.REFUSED_NETWORK, StorageFilesystemCheck.classify(P, t, false), t);
            assertEquals(Verdict.OK, StorageFilesystemCheck.classify(P, t, true), t);
        }
    }

    @Test
    void fuseblkIsLocalDiskAndWarnsEitherWay() {
        for (String t : new String[] {"fuseblk", "FUSEBLK"}) {
            assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, t, false), t);
            assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, t, true), t);
        }
    }

    @Test
    void uncPathIsRefusedRegardlessOfTypeUnlessAllowed() {
        String unc = "\\\\host\\share\\x";
        assertEquals(Verdict.REFUSED_NETWORK, StorageFilesystemCheck.classify(unc, "ntfs", false));
        assertEquals(Verdict.REFUSED_NETWORK, StorageFilesystemCheck.classify(unc, null, false));
        assertEquals(Verdict.OK, StorageFilesystemCheck.classify(unc, "ntfs", true));
    }

    @Test
    void knownLocalTypesAreOk() {
        for (String t : new String[] {"ntfs", "refs", "ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "apfs", "hfs",
                "tmpfs", "f2fs"}) {
            assertEquals(Verdict.OK, StorageFilesystemCheck.classify(P, t, false), t);
        }
    }

    @Test
    void unknownBlankAndNullTypesWarn() {
        assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, "overlay", false));
        assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, "weird", false));
        assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, null, false));
        assertEquals(Verdict.WARN_UNKNOWN, StorageFilesystemCheck.classify(P, "  ", false));
    }

    @Test
    void typeOfReturnsSomethingForARealFolder(@TempDir Path dir) {
        assertNotNull(StorageFilesystemCheck.typeOf(dir));
    }
}
