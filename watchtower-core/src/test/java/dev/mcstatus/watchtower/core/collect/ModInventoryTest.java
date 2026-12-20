package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModInventoryTest {

    private static final String SKIP_LINE =
            "Skipped watchtower-cli jar in mods/ (it is a tool, not a mod).";

    private static final String REAL_TOML = String.join("\n",
            "modLoader=\"javafml\"", "loaderVersion=\"[1,)\"", "license=\"MIT\"",
            "[[mods]]", "modId=\"realmod\"", "version=\"1.0\"", "");

    @TempDir
    Path server;

    @Test
    void skipsCliJar() throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        writeJar(mods.resolve("watchtower-cli-1.2.0.jar"), "watchtower-cli", null);
        writeJar(mods.resolve("realmod-1.0.jar"), null,
                "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n"
                        + "[[mods]]\nmodId=\"realmod\"\nversion=\"1.0\"\n");

        List<String> lines = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                lines.add(r.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(ModJarMetadataReader.class.getName());
        Level before = log.getLevel();
        log.setLevel(Level.ALL);
        log.addHandler(handler);
        JsonArray snapshot;
        try {
            snapshot = ModsInventoryDiff.buildSnapshot(server.toString(), null, false);
        } finally {
            log.removeHandler(handler);
            log.setLevel(before);
        }

        List<String> jars = new ArrayList<>();
        snapshot.forEach(e -> jars.add(e.getAsJsonObject().get("jar").getAsString()));
        assertEquals(List.of("realmod-1.0.jar"), jars);
        assertEquals(1, lines.stream().filter(SKIP_LINE::equals).count(), "one log line: " + lines);
        assertTrue(lines.size() == 1, "only that line: " + lines);
    }

    @Test
    void otherCallersDoNotSeeCliJar() throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        writeJar(mods.resolve("watchtower-cli-1.2.0.jar"), "watchtower-cli", null);
        writeJar(mods.resolve("realmod-1.0.jar"), null, REAL_TOML);
        List<String> jars = new ArrayList<>();
        ModJarMetadataReader.readFromModsDir(server.toString()).forEach(e -> jars.add(e.jarFile()));
        assertEquals(List.of("realmod-1.0.jar"), jars);
        assertEquals(1, ModJarMetadataReader.listModsFromDir(server.toString()).size());
    }

    private static void writeJar(Path jar, String title, String toml) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (title != null) {
            mf.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_TITLE, title);
        }
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream jos = new JarOutputStream(out, mf)) {
            if (toml != null) {
                jos.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
                jos.write(toml.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
    }
}
