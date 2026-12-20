package dev.mcstatus.watchtower.core.fs;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Test main run in a second JVM by {@link SafeFilesLockTest} and {@link SafeFilesTest}.
 * <ul>
 *   <li>{@code hold <target> <holdMillis> <readyFile>}: takes the lock, creates readyFile, holds, releases.</li>
 *   <li>{@code write <target> <text>}: takes the lock (10 s wait), writes the text, releases.</li>
 *   <li>{@code trylock <target> <waitMillis>}: exit 0 if the lock was taken, 3 if it timed out.</li>
 *   <li>{@code killwrite <target> <text>}: one SafeFiles.write; with the kill fault on, the JVM dies before the move.</li>
 * </ul>
 */
public final class LockHolderMain {

    private LockHolderMain() {
    }

    /** Starts this main in a second JVM on the test classpath (core classes, test classes, Gson). */
    static Process spawn(List<String> jvmFlags, String... args) throws Exception {
        String sep = File.pathSeparator;
        String cp = codeSource(LockHolderMain.class) + sep + codeSource(SafeFiles.class) + sep
                + codeSource(com.google.gson.Gson.class);
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(jvmFlags);
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add(LockHolderMain.class.getName());
        cmd.addAll(List.of(args));
        return new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static String codeSource(Class<?> c) throws Exception {
        return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    public static void main(String[] args) throws Exception {
        Path target = Path.of(args[1]);
        switch (args[0]) {
            case "hold" -> {
                try (SafeFiles.Lock lock = SafeFiles.lock(target, Duration.ofSeconds(10))) {
                    Files.writeString(Path.of(args[3]), "ready");
                    Thread.sleep(Long.parseLong(args[2]));
                }
            }
            case "write" -> {
                try (SafeFiles.Lock lock = SafeFiles.lock(target, Duration.ofSeconds(10))) {
                    SafeFiles.writeString(target, args[2]);
                }
            }
            case "trylock" -> {
                try (SafeFiles.Lock lock = SafeFiles.lock(target, Duration.ofMillis(Long.parseLong(args[2])))) {
                    System.exit(0);
                } catch (java.io.IOException timedOut) {
                    System.exit(3);
                }
            }
            case "killwrite" -> SafeFiles.writeString(target, args[2]);
            default -> {
                System.err.println("unknown mode " + args[0]);
                System.exit(2);
            }
        }
    }
}
