package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R50 (plan Task 4, spec 3.3): {@code ProcessBuilder} appears only in {@code core/fs/ProcessRunner.java}. Every
 * other process launch goes through the runner (and {@code Runtime.getRuntime().exec} is banned everywhere), which owns timeouts, output readers and the PATH lookup.
 */
class ProcessRunnerArchTest {

    private static final Pattern PROCESS_BUILDER = Pattern.compile("\\bProcessBuilder\\b");
    /** {@code Runtime.getRuntime().exec(} starts a process without the runner's timeout, readers and caps. */
    private static final Pattern RUNTIME_EXEC = Pattern.compile("\\bgetRuntime\\s*\\(\\s*\\)\\s*\\.\\s*exec\\s*\\(");
    private static final String RUNNER = "watchtower-core/dev/mcstatus/watchtower/core/fs/ProcessRunner.java";

    @Test
    void onlyProcessRunnerBuildsProcesses() throws IOException {
        List<String> found = new ArrayList<>();
        boolean runnerSeen = false;
        for (ArchSources.Source s : ArchSources.all()) {
            Matcher m = PROCESS_BUILDER.matcher(s.code());
            if (RUNNER.equals(s.rel())) {
                runnerSeen = m.find();
                continue;
            }
            while (m.find()) {
                found.add(s.rel() + " (line " + ArchSources.lineOf(s.code(), m.start()) + ")");
            }
            Matcher x = RUNTIME_EXEC.matcher(s.code());
            while (x.find()) {
                found.add(s.rel() + " Runtime.exec (line " + ArchSources.lineOf(s.code(), x.start()) + ")");
            }
        }
        assertTrue(runnerSeen, "ProcessRunner no longer builds processes; check the path " + RUNNER);
        assertTrue(found.isEmpty(), "launch processes through core/fs/ProcessRunner:\n  " + String.join("\n  ", found));
    }

    @Test
    void theCheckSeesProcessBuilder() {
        String code = ArchSources.codeOnly(String.join("\n",
                "class X {",
                "  // new ProcessBuilder(a) in a comment",
                "  void a() { new ProcessBuilder(\"ls\").start(); }",
                "  void b() { new java.lang.ProcessBuilder(cmd); }",
                "  void c() { Runtime.getRuntime().exec(cmd); }",
                "  void d() { Runtime.getRuntime ( ) . exec(new String[] {\"ls\"}); }",
                "  // Runtime.getRuntime().exec(cmd) in a comment",
                "  void e() { Runtime.getRuntime().halt(1); Runtime.getRuntime().availableProcessors(); }",
                "}"));
        Matcher m = PROCESS_BUILDER.matcher(code);
        int n = 0;
        while (m.find()) {
            n++;
        }
        assertEquals(2, n);
        Matcher x = RUNTIME_EXEC.matcher(code);
        int e = 0;
        while (x.find()) {
            e++;
        }
        assertEquals(2, e);
    }
}
