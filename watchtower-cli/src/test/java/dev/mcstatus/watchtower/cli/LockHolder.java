package dev.mcstatus.watchtower.cli;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Holds an exclusive lock on a file the way Minecraft holds {@code session.lock}, in its own process, until
 * stdin closes. A second lock in the test JVM would throw instead of showing a held lock.
 */
public final class LockHolder {

    private LockHolder() {
    }

    public static void main(String[] args) throws IOException {
        try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            System.out.println(lock != null ? "locked" : "refused");
            System.out.flush();
            System.in.read();
        }
    }
}
