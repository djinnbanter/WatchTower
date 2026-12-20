package dev.mcstatus.watchtower.core.mods;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The one check every change to {@code mods/} goes through (disable, enable, swap, batch, install, quarantine,
 * undo). A change is allowed only when the file, after the path is cleaned and followed to its real place, sits
 * inside {@code mods/}, is a {@code .jar} or {@code .jar.disabled}, and is not WatchTower's own jar.
 * A refusal carries plain words for the person (from {@code rulebook/text/mod-changes.yaml}), never a stack trace.
 * The own-jar test by name also catches a third-party jar called {@code watchtower-something.jar}; the mod file test
 * (modId = watchtower) is the exact one. A false refusal is the safe side.
 */
public final class Mutations {

    /** Reason codes, also written to the audit row detail. */
    public static final String OUTSIDE_MODS = "outside_mods";
    public static final String NOT_A_JAR = "not_a_jar";
    public static final String WATCHTOWER_JAR = "watchtower_jar";
    public static final String UNREADABLE = "unreadable_path";

    private static final Pattern SELF_NAME =
            Pattern.compile("^watchtower([-_+.].*)?\\.jar(\\.disabled)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SELF_TOML_ID =
            Pattern.compile("modId\\s*=\\s*[\"']watchtower[\"']");
    /** A Windows or UNC path up to its last folder, or a Unix path up to its last folder: only the file name stays. */
    private static final Pattern WIN_DIRS =
            Pattern.compile("(?:[A-Za-z]:[\\\\/]|\\\\\\\\)(?:[^\\\\/:*?\"<>|\\r\\n]+[\\\\/])*");
    private static final Pattern UNIX_DIRS = Pattern.compile("(?<![\\w.:/])/(?:[^\\s/:'\"]+/)+");
    private static final String[] TOML_PATHS = {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"};


    private Mutations() {
    }

    /** The answer: {@code ok}, or a short code and a plain sentence. */
    public record Decision(boolean ok, String code, String message) {
        static Decision yes() {
            return new Decision(true, null, null);
        }

        static Decision no(String code, String message) {
            return new Decision(false, code, message);
        }
    }

    /** Uses the built-in test for WatchTower's own jar. */
    public static Decision allowed(Path target, Path modsDir) {
        return allowed(target, modsDir, Mutations::looksLikeWatchtowerJar);
    }

    /**
     * @param isWatchtowerJar says whether a real jar path is WatchTower itself; it is only asked about a path
     *                        already known to be inside {@code mods/}
     */
    public static Decision allowed(Path target, Path modsDir, Predicate<Path> isWatchtowerJar) {
        if (target == null || modsDir == null) {
            return Decision.no(UNREADABLE, RulebookText.say("text.mods.mutation.unreadable", RulebookText.values()));
        }
        Path realMods;
        Path real;
        try {
            realMods = modsDir.toAbsolutePath().normalize().toRealPath();
            Path cleaned = target.toAbsolutePath().normalize();
            if (Files.isSymbolicLink(cleaned) && !Files.exists(cleaned)) {
                // A link that goes nowhere is not "a file about to be written": a write through it lands where it points.
                return danglingLink(cleaned, realMods);
            }
            if (Files.exists(cleaned)) {
                real = cleaned.toRealPath();
            } else {
                // A file about to be written (install, swap target): follow the folder it will land in.
                Path parent = cleaned.getParent();
                if (parent == null || !Files.exists(parent)) {
                    return Decision.no(OUTSIDE_MODS, outside());
                }
                real = parent.toRealPath().resolve(cleaned.getFileName().toString());
            }
        } catch (IOException | RuntimeException e) {
            return Decision.no(UNREADABLE, RulebookText.say("text.mods.mutation.unreadable", RulebookText.values()));
        }
        if (!real.startsWith(realMods) || real.equals(realMods)) {
            return Decision.no(OUTSIDE_MODS, outside());
        }
        String name = real.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".jar") && !name.endsWith(".jar.disabled")) {
            return Decision.no(NOT_A_JAR, RulebookText.say("text.mods.mutation.not_a_jar", RulebookText.values()));
        }
        boolean self = isWatchtowerJar != null && isWatchtowerJar.test(real);
        if (self) {
            return Decision.no(WATCHTOWER_JAR, RulebookText.say("text.mods.mutation.own_jar", RulebookText.values()));
        }
        return Decision.yes();
    }

    private static Decision danglingLink(Path link, Path realMods) throws IOException {
        Path to = link.getParent().resolve(Files.readSymbolicLink(link)).normalize();
        Path toParent = to.getParent();
        if (toParent != null && Files.exists(toParent) && to.getFileName() != null) {
            to = toParent.toRealPath().resolve(to.getFileName().toString());
        }
        // Pointing outside mods/ is a refusal for that reason; a link inside mods/ that leads nowhere cannot be judged.
        return to.startsWith(realMods)
                ? Decision.no(UNREADABLE, RulebookText.say("text.mods.mutation.unreadable", RulebookText.values()))
                : Decision.no(OUTSIDE_MODS, outside());
    }

    private static String outside() {
        return RulebookText.say("text.mods.mutation.outside", RulebookText.values());
    }

    /** The plain sentence for a file step that failed on the disk. It names the file, never the folders. */
    public static String ioReason(Throwable e) {
        if (e instanceof dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore.BrokenIndexException) {
            return e.getMessage();
        }
        String why = null;
        if (e instanceof FileSystemException fse) {
            String file = fse.getFile() != null ? stripPaths(fse.getFile()) : null;
            String reason = fse.getReason() != null ? stripPaths(fse.getReason()) : null;
            why = (reason != null && !reason.isBlank() ? reason : plainClass(e))
                    + (file != null && !file.isBlank() ? " (" + file + ")" : "");
        } else if (e != null && e.getMessage() != null && !e.getMessage().isBlank()) {
            why = stripPaths(e.getMessage());
        }
        if (why == null || why.isBlank()) {
            why = RulebookText.say("text.mods.mutation.io_unknown", RulebookText.values());
        }
        return RulebookText.say("text.mods.mutation.io_failed", RulebookText.values("why", why));
    }

    private static String plainClass(Throwable e) {
        String n = e.getClass().getSimpleName().replace("Exception", "");
        return n.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    }

    /** Cuts every folder off a path in the text and keeps the file name (C:\a\b.jar and /a/b.jar both become b.jar). */
    public static String stripPaths(String text) {
        if (text == null) {
            return null;
        }
        return UNIX_DIRS.matcher(WIN_DIRS.matcher(text).replaceAll("")).replaceAll("");
    }

    /** WatchTower's own jar: named like it, or its mod file says the mod id is watchtower. */
    public static boolean looksLikeWatchtowerJar(Path jar) {
        if (jar == null || jar.getFileName() == null) {
            return false;
        }
        if (SELF_NAME.matcher(jar.getFileName().toString()).matches()) {
            return true;
        }
        if (!Files.isRegularFile(jar)) {
            return false;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (String path : TOML_PATHS) {
                ZipEntry entry = zip.getEntry(path);
                if (entry != null && entry.getSize() < 1_000_000) {
                    try (var in = zip.getInputStream(entry)) {
                        String toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        if (SELF_TOML_ID.matcher(toml).find()) {
                            return true;
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException notAZip) {
            return false;
        }
        return false;
    }
}
