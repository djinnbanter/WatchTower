package dev.mcstatus.watchtower.core;

import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Makes a directory link for the escape tests. A test is skipped, with a message, only when the OS
 * refuses to create the link (a symlink first, then a directory junction on Windows).
 */
public final class TestLinks {

    private TestLinks() {
    }

    public static Path dirLink(Path link, Path target) throws IOException, InterruptedException {
        String symlinkRefusal;
        try {
            Files.createSymbolicLink(link, target);
            System.out.println("TestLinks: created a symlink " + link);
            return link;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            symlinkRefusal = e.toString();
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (p.waitFor() == 0 && Files.isDirectory(link)) {
                System.out.println("TestLinks: created a junction " + link);
                return link;
            }
        }
        Assumptions.abort("SKIPPED: the OS refused to create a link (" + symlinkRefusal + ")");
        return null;
    }
}
