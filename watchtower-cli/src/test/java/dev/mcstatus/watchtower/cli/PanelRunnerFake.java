package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.fs.Launcher;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

/** Test help: a Crafty layout on disk, and a process runner whose every command answers with one daemon row. */
final class PanelRunnerFake {

    private PanelRunnerFake() {
    }

    static final class Done extends Process {
        private final String out;

        Done(String out) {
            this.out = out;
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(out.getBytes(StandardCharsets.UTF_8)); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
    }

    /** Creates crafty/servers/uuid-1 under {@code temp} and returns the server folder. */
    static Path craftyServer(Path temp) throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid-1");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");
        return serverDir;
    }

    static <T> T withRunningDaemon(Supplier<T> body) {
        ProcessRunner before = ProcessRunner.shared();
        try {
            Launcher l = (cmd, env, merge) -> new Done("777 /usr/bin/python3 main.py\n");
            ProcessRunner.useShared(new ProcessRunner(null, l));
            return body.get();
        } finally {
            ProcessRunner.useShared(before);
        }
    }
}
