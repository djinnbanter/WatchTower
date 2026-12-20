package dev.mcstatus.watchtower.core;

import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * Failure injection for write tests: makes new files in a folder fail (Windows ACL deny, POSIX r-x), so a write
 * that goes through a uniquely named temp file fails at the temp, whatever that temp is called. Existing files stay
 * writable, which is what separates a temp-and-move write from an in-place one. Same technique as
 * {@code SafeFilesTest.readOnlyFolderNoTemp}.
 */
public final class TestFolderFault implements AutoCloseable {

    private final Runnable undo;

    private TestFolderFault(Runnable undo) {
        this.undo = undo;
    }

    /** Skips the test as root (folder permissions are not enforced) and fails it if the OS ignores the deny. */
    public static TestFolderFault denyNewFiles(Path dir) throws IOException {
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")),
                "running as root: folder permissions are not enforced");
        Runnable undo;
        AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            List<AclEntry> after = new ArrayList<>(before);
            after.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY)
                    .setPrincipal(Files.getOwner(dir))
                    .setPermissions(AclEntryPermission.ADD_FILE, AclEntryPermission.ADD_SUBDIRECTORY).build());
            acl.setAcl(after);
            undo = () -> {
                try {
                    acl.setAcl(before);
                } catch (IOException ignored) {
                    // temp folder cleanup would report it
                }
            };
        } else {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
            undo = () -> {
                try {
                    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
                } catch (IOException ignored) {
                    // same
                }
            };
        }
        try {
            Files.createFile(dir.resolve(".fault-probe"));
            Files.deleteIfExists(dir.resolve(".fault-probe"));
            undo.run();
            throw new AssertionError("this OS or user ignores the read-only folder");
        } catch (AccessDeniedException expected) {
            return new TestFolderFault(undo);
        }
    }

    /** Puts the folder back. Safe to call twice. */
    @Override
    public void close() {
        undo.run();
    }
}
