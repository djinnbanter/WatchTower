package dev.mcstatus.watchtower.core.auth;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

/**
 * The random first sign-in password and the one file that holds it. The password is never logged: the console
 * gets {@link #consoleLine}, which only names the file.
 */
public final class FirstPassword {
    public static final String FILE_NAME = "first-password.txt";
    public static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    public static final int LENGTH = 16;
    public static final String FILE_HEADER =
            "First sign-in password for the WatchTower dashboard. It stops working once you change it.";
    /** The one console line about the first password. Names the owner account, never the password. */
    public static String consoleLine(String username) {
        return "WatchTower dashboard: first sign-in is user \"" + username
                + "\" with the password in watchtower/first-password.txt";
    }

    private FirstPassword() {
    }

    public static String generate(SecureRandom rng) {
        StringBuilder sb = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            sb.append(ALPHABET.charAt(rng.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    public static Path path(Path watchtowerDir) {
        return watchtowerDir.resolve(FILE_NAME);
    }

    /** The file could not be written. The message is the cause's message only, never the password. */
    public static final class WriteException extends IOException {
        private static final long serialVersionUID = 1L;

        WriteException(IOException cause) {
            super(cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName(), cause);
        }
    }

    /**
     * Writes the header line and the password. Where the file system has a POSIX view the temp file is created
     * owner-only (rw-------) before the password goes in, and a permission failure is an error. {@link SafeFiles}
     * removes the temp file on any failure. Windows inherits the folder ACL.
     */
    public static Path write(Path watchtowerDir, String password) throws IOException {
        Path target = path(watchtowerDir);
        try {
            SafeFiles.writeString(target, FILE_HEADER + System.lineSeparator() + password + System.lineSeparator(),
                    Durability.SYNC, true);
            return target;
        } catch (IOException e) {
            throw new WriteException(e);
        }
    }

    /** Removes the file this flow created. A missing file is fine. Returns the failure reason, or null on success. */
    public static String delete(Path watchtowerDir) {
        try {
            Files.deleteIfExists(path(watchtowerDir));
            return null;
        } catch (IOException e) {
            return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }
    }
}
