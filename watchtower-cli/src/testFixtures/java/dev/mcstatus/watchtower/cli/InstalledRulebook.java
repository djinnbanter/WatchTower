package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * Test pack for the CLI: a signed one-rule rulebook laid out the way the update step leaves it under
 * {@code <server>/watchtower/rulebook/current/}. The keys are throwaway; no shipped key is read.
 */
public final class InstalledRulebook {

    public static final String RULE_ID = "advice.test.cli-installed";
    public static final String ISSUE_ID = "issue.test.cli-disk-high";
    public static final String TITLE = "Installed rule wording";
    public static final String TEXT_ID = "text.test.cli_hello";
    public static final String TEXT_WORDS = "Hello from the installed book";

    private InstalledRulebook() {
    }

    public static KeyPair newKeys() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    public static List<byte[]> publicKeys(KeyPair pair) {
        byte[] enc = pair.getPublic().getEncoded();
        return List.of(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
    }

    /** Writes the bundle and its signature; with {@code tamper} the signature is made by another key. */
    public static void install(Path server, KeyPair signer, boolean tamper) throws Exception {
        byte[] gz = pack();
        KeyPair signingKey = tamper ? newKeys() : signer;
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(signingKey.getPrivate());
        s.update(gz);
        Path current = server.resolve("watchtower/rulebook/current");
        Files.createDirectories(current);
        Files.write(current.resolve("rulebook.json.gz"), gz);
        Files.writeString(current.resolve("rulebook.json.gz.sig"), HexFormat.of().formatHex(s.sign()),
                StandardCharsets.UTF_8);
    }

    /** Turns the installed official copy on, the way the Settings page does: {@code RULEBOOK_SOURCE=official}. */
    public static void useOfficial(Path server) throws IOException {
        Path conf = dev.mcstatus.watchtower.core.WatchtowerFiles.conf(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "RULEBOOK_SOURCE=official" + System.lineSeparator(), StandardCharsets.UTF_8);
    }

    /** Lays down {@code gz} with {@code signatureText} as its signature file; null text writes no signature. */
    public static void installRaw(Path server, byte[] gz, String signatureText) throws IOException {
        Path current = server.resolve("watchtower/rulebook/current");
        Files.createDirectories(current);
        Files.write(current.resolve("rulebook.json.gz"), gz);
        if (signatureText != null) {
            Files.writeString(current.resolve("rulebook.json.gz.sig"), signatureText, StandardCharsets.UTF_8);
        }
    }

    /** The bytes of the valid test book. */
    public static byte[] validBook() throws IOException {
        return pack();
    }

    /** Signs {@code gz} with {@code signer}, as lower-case hex. */
    public static String sign(KeyPair signer, byte[] gz) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(signer.getPrivate());
        s.update(gz);
        return HexFormat.of().formatHex(s.sign());
    }

    /** An ops cache whose disk use makes {@link #ISSUE_ID} fire. */
    public static com.google.gson.JsonObject opsCacheWithFullDisk() {
        return com.google.gson.JsonParser.parseString("{\"disk_jump\":{\"disk_use_pct\":95}}").getAsJsonObject();
    }

    /** Minimal report staging for a 1.21.1 NeoForge server in {@code server}. */
    public static com.google.gson.JsonObject reportStaging(Path server) {
        com.google.gson.JsonObject staging = new com.google.gson.JsonObject();
        com.google.gson.JsonObject meta = new com.google.gson.JsonObject();
        meta.addProperty("server_dir", server.toString());
        meta.addProperty("minecraft_version", "1.21.1");
        meta.addProperty("loader", "neoforge");
        staging.add("meta", meta);
        com.google.gson.JsonObject flags = new com.google.gson.JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        com.google.gson.JsonObject optional = new com.google.gson.JsonObject();
        com.google.gson.JsonObject sample = new com.google.gson.JsonObject();
        sample.add("heap", new com.google.gson.JsonObject());
        sample.addProperty("sampled_at", "2026-11-07T11:59:00Z");
        optional.add("jvm_health_sample", sample);
        staging.add("optional", optional);
        com.google.gson.JsonObject system = new com.google.gson.JsonObject();
        system.addProperty("java_xmx_gb", 8.0);
        staging.add("system", system);
        com.google.gson.JsonObject mc = new com.google.gson.JsonObject();
        mc.addProperty("version", "1.21.1");
        mc.addProperty("cant_keep_up_count", 0);
        mc.addProperty("log_had_activity_in_window", true);
        staging.add("minecraft", mc);
        staging.add("events", new com.google.gson.JsonArray());
        return staging;
    }

    private static byte[] pack() throws IOException {
        Path root = Files.createTempDirectory("cli-rulebook-test");
        try {
            Files.writeString(root.resolve("rulebook.yaml"), "id: cli-test\nversion: \"7\"\n", StandardCharsets.UTF_8);
            Path rule = root.resolve("rules").resolve(RULE_ID.replace('.', '/') + ".yaml");
            Files.createDirectories(rule.getParent());
            Files.writeString(rule, """
                    id: %s
                    shows_on: advice
                    applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                    priority: 50
                    when: { not: { fact: safe_restart.verdict, equals: no-such-verdict } }
                    result: { verdict: ok, severity: info }
                    text: { title: %s, summary: The CLI reads the installed book. }
                    """.formatted(RULE_ID, TITLE), StandardCharsets.UTF_8);
            Path issue = root.resolve("rules").resolve(ISSUE_ID.replace('.', '/') + ".yaml");
            Files.createDirectories(issue.getParent());
            Files.writeString(issue, """
                    id: %s
                    shows_on: issues
                    applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                    priority: 50
                    when: { fact: system.disk_use_pct, above: 90 }
                    result: { severity: warning }
                    text: { title: Disk is nearly full, summary: "The disk is {system.disk_use_pct} percent full." }
                    """.formatted(ISSUE_ID), StandardCharsets.UTF_8);
            Path text = root.resolve("text/test.yaml");
            Files.createDirectories(text.getParent());
            Files.writeString(text, "- name: " + TEXT_ID + "\n  text: \"" + TEXT_WORDS + "\"\n",
                    StandardCharsets.UTF_8);
            Path out = root.resolve("out.json.gz");
            LoadResult r = RulebookLoader.bundleFolder(root, out);
            if (!r.diagnostics().isEmpty()) {
                throw new IllegalStateException("test pack did not load: " + r.diagnostics());
            }
            return Files.readAllBytes(out);
        } finally {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
