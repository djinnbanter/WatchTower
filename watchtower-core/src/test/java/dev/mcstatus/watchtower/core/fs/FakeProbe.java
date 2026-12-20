package dev.mcstatus.watchtower.core.fs;

import java.io.PrintStream;
import java.util.Arrays;

/** Test main run as a child process by ProcessRunnerTest. */
public final class FakeProbe {

    private FakeProbe() {
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length == 0 ? "" : args[0];
        switch (mode) {
            case "exit" -> {
                System.out.println("hello out");
                System.err.println("hello err");
                System.exit(3);
            }
            case "stderr" -> {
                System.err.println("only err");
                System.err.flush();
            }
            case "big" -> {
                byte[] chunk = new byte[8192];
                Arrays.fill(chunk, (byte) 'x');
                PrintStream out = new PrintStream(System.out, false);
                for (int written = 0; written < 5 * 1024 * 1024; written += chunk.length) {
                    out.write(chunk, 0, chunk.length);
                }
                out.flush();
            }
            case "bigerr" -> {
                byte[] chunk = new byte[8192];
                Arrays.fill(chunk, (byte) 'e');
                for (int written = 0; written < 5 * 1024 * 1024; written += chunk.length) {
                    System.err.write(chunk, 0, chunk.length);
                }
                System.err.flush();
            }
            case "env" -> System.out.println("LC_ALL=" + System.getenv("LC_ALL") + ";X=" + System.getenv("WT_X"));
            case "tree" -> {
                String javaBin = ProcessHandle.current().info().command().orElse("java");
                String cp = System.getProperty("java.class.path");
                Process child = new ProcessBuilder(javaBin, "-cp", cp, FakeProbe.class.getName(), "sleep")
                        .inheritIO().start();
                System.out.println(child.pid());
                System.out.flush();
                Thread.sleep(60_000);
            }
            case "du1" -> {
                System.out.println("du: cannot access '/w/gone': No such file or directory");
                System.out.println("4096\t/w");
                System.exit(1);
            }
            case "df1" -> {
                System.out.println("Filesystem     1024-blocks      Used Available Capacity Mounted on");
                System.out.println("/dev/sda1        104857600  52428800  52428800      50% /");
                System.exit(1);
            }
            case "stdin" -> {
                System.in.readAllBytes();
                System.out.println("eof");
            }
            case "lines" -> {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i <= 100_000; i++) {
                    sb.append("line-").append(i).append('\n');
                }
                System.out.print(sb);
                System.out.flush();
            }
            case "sleep" -> Thread.sleep(60_000);
            default -> System.exit(9);
        }
    }
}
