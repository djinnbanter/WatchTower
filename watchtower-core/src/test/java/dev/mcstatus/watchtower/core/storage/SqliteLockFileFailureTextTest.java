package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import org.junit.jupiter.api.Test;

/** The reason in the lock-file sentence must not carry the server's folder path. */
class SqliteLockFileFailureTextTest {

    @Test
    void anAccessDeniedExceptionSaysPermissionDeniedWithoutThePath() {
        String path = "D:\\servers\\pack\\watchtower\\storage\\watchtower.db.lock";
        SqliteLockFile.Attempt a = SqliteLockFile.Attempt.failed(new AccessDeniedException(path));
        assertEquals("permission denied", a.error());
        assertFalse(a.error().contains("servers"));
    }

    @Test
    void aFileSystemExceptionReasonIsKeptWithoutThePath() {
        String path = "/srv/mc/watchtower/watchtower.db.lock";
        SqliteLockFile.Attempt a = SqliteLockFile.Attempt.failed(new FileSystemException(path, null, "Read-only file system"));
        assertEquals("Read-only file system", a.error());
    }

    @Test
    void aPlainIoExceptionKeepsItsMessage() {
        assertEquals("No space left on device", SqliteLockFile.Attempt.failed(new IOException("No space left on device")).error());
    }

    @Test
    void commonFileSystemFailuresGetPlainWords() {
        String path = "/srv/mc/watchtower/watchtower.db.lock";
        assertEquals("the folder is missing", SqliteLockFile.Attempt.failed(new java.nio.file.NoSuchFileException(path)).error());
        assertEquals("a file is already there", SqliteLockFile.Attempt.failed(new java.nio.file.FileAlreadyExistsException(path)).error());
        assertEquals("a folder in the path is a file", SqliteLockFile.Attempt.failed(new java.nio.file.NotDirectoryException(path)).error());
        assertEquals("the folder is not empty", SqliteLockFile.Attempt.failed(new java.nio.file.DirectoryNotEmptyException(path)).error());
    }

    @Test
    void anUnnamedFileSystemExceptionFallsBackToTheClassName() {
        assertEquals("FileSystemException", SqliteLockFile.Attempt.failed(new FileSystemException("/srv/x")).error());
    }
}
