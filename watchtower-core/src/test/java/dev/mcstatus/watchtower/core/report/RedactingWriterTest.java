package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R52 T3: one rule set for every pack entry, player tokens per pack, counts-only report. */
class RedactingWriterTest {

    private static final String SECRET = "V4lue1234xyz";
    private static final String NOTCH_UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
    private static final String NOTCH_HEX = "069a79f444e94726a5befca90e38aaf5";
    private static final String ALEX_UUID = "6ab43178-89b9-4a6e-9e1a-0a1b2c3d4e5f";
    private static final String STRANGER_UUID = "11111111-2222-4333-8444-555555555555";

    @TempDir
    Path tmp;

    private static PlayerTokens players(boolean hide) {
        JsonObject dir = new JsonObject();
        JsonArray rows = new JsonArray();
        rows.add(row("Notch", NOTCH_UUID));
        rows.add(row("Alex", ALEX_UUID));
        dir.add("players", rows);
        return PlayerTokens.fromDirectory(dir, List.of("Notch"), hide);
    }

    private static JsonObject row(String name, String uuid) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("uuid", uuid);
        return o;
    }

    private Map<String, String> pack(PlayerTokens p, Fill fill) throws IOException {
        return pack(p, Set.of(), fill);
    }

    private Map<String, String> pack(PlayerTokens p, Set<String> modIds, Fill fill) throws IOException {
        Path zip = tmp.resolve("pack-" + System.nanoTime() + ".zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), p, modIds)) {
            fill.accept(w);
            w.commit();
        }
        return read(zip);
    }

    private static Map<String, String> read(Path zip) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            for (var en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                out.put(e.getName(), new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    @FunctionalInterface
    private interface Fill {
        void accept(RedactingWriter w) throws IOException;
    }

    @Test
    void sameRuleEveryEntry() throws IOException {
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> {
            w.addText("watchtower/conf-redacted.conf", "DISCORD_WEBHOOK=" + SECRET + "\n");
            w.addText("evidence/logs/latest.log", "[Server thread/INFO] token=" + SECRET + " ok\n");
            w.addJson("report/facts.json", JsonParser.parseString(
                    "{\"cfg\":{\"api_key\":\"" + SECRET + "\"},\"note\":\"password=" + SECRET + "\"}"));
        });
        for (var e : out.entrySet()) {
            assertFalse(e.getValue().contains(SECRET), e.getKey() + ": " + e.getValue());
        }
        assertTrue(out.get("evidence/logs/latest.log").contains("token=[REDACTED]"));
    }

    @Test
    void keyNameGapsClosed() throws IOException {
        String[] keys = {"secret_key=", "secretKey=", "private_key=", "license-key:", "signing_key=",
                "encryption_key=", "credentials=", "credential:", "passphrase=", "pwd=", "cookie=",
                "session_id=", "session-token:", "authorization:", "jwt=", "password_hash=",
                "webhook_url="};
        StringBuilder text = new StringBuilder();
        for (String k : keys) {
            text.append(k).append(' ').append(SECRET).append('\n');
        }
        text.append("GET /x Authorization: Bearer ").append(SECRET).append(" 200\n");
        Map<String, String> out = pack(PlayerTokens.keepNames(),
                w -> w.addText("watchtower/conf-redacted.conf", text.toString()));
        String got = out.get("watchtower/conf-redacted.conf");
        assertFalse(got.contains(SECRET), got);
    }

    @Test
    void looksLikeSecretKeyUsed() throws IOException {
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addJson("watchtower/state-safe.json",
                JsonParser.parseString("{\"rcon_login\":\"" + SECRET + "\",\"deep\":{\"myApikeyThing\":\""
                        + SECRET + "\",\"rcon_port\":25575,\"token_enabled\":true,\"empty_secret\":\"\"}}")));
        String got = out.get("watchtower/state-safe.json");
        assertFalse(got.contains(SECRET), got);
        JsonObject deep = JsonParser.parseString(got).getAsJsonObject().getAsJsonObject("deep");
        assertEquals(25575, deep.get("rcon_port").getAsInt());
        assertTrue(deep.get("token_enabled").getAsBoolean());
        assertEquals("", deep.get("empty_secret").getAsString());
    }

    @Test
    void ipv6Compressed() throws IOException {
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addText("evidence/logs/latest.log",
                "peer 2001:db8::1 ok\npeer fe80::1ff:fe23:4567:890a\nclass Cafe::add Foo::bar\n"));
        String got = out.get("evidence/logs/latest.log");
        assertEquals("peer [IP_REDACTED] ok\npeer [IP_REDACTED]\nclass Cafe::add Foo::bar\n", got);
    }

    /** Lock-in: SupportRedactor already handles a glued prefix; the shared rules must keep it. */
    @Test
    void ipv6GluedPrefix() throws IOException {
        Map<String, String> out = pack(PlayerTokens.keepNames(), w -> w.addText("evidence/logs/latest.log",
                "IP:2001:db8::1 and addr:2001:db8:0:0:0:0:0:1 done\n"));
        assertEquals("IP:[IP_REDACTED] and addr:[IP_REDACTED] done\n", out.get("evidence/logs/latest.log"));
    }

    @Test
    void playerNamesKeptByDefault() throws IOException {
        Map<String, String> out = pack(players(false), w -> {
            w.addText("evidence/logs/latest.log",
                    "<Notch> hi\nNotch joined the game\nUUID of player Notch is " + NOTCH_UUID + "\n");
            w.addJson("report/facts.json", JsonParser.parseString("{\"players\":[{\"name\":\"Alex\",\"uuid\":\""
                    + ALEX_UUID + "\"}]}"));
        });
        String log = out.get("evidence/logs/latest.log");
        assertTrue(log.contains("<Notch> hi"), log);
        assertTrue(log.contains("Notch joined the game"), log);
        assertTrue(log.contains("is [UUID_REDACTED]"), log);
        assertFalse(log.contains("player-"), log);
        String facts = out.get("report/facts.json");
        assertTrue(facts.contains("Alex"), facts);
        assertFalse(facts.contains(ALEX_UUID), facts);
        assertFalse(facts.contains("player-"), facts);
    }

    @Test
    void playersTokenisedWhenHidden() throws IOException {
        Map<String, String> out = pack(players(true), w -> {
            w.addText("evidence/logs/latest.log",
                    "<Notch> hi\nNotch joined the game\nUUID of player Notch is " + NOTCH_UUID + "\n");
            w.addJson("report/facts.json", JsonParser.parseString(
                    "{\"players\":[{\"name\":\"Alex\",\"uuid\":\"" + ALEX_UUID + "\"}],\"by_name\":{\"Alex\":3}}"));
        });
        String log = out.get("evidence/logs/latest.log");
        assertEquals("<player-1> hi\nplayer-1 joined the game\nUUID of player player-1 is player-1\n", log);
        String facts = out.get("report/facts.json");
        assertFalse(facts.contains("Alex"), facts);
        assertFalse(facts.contains(ALEX_UUID), facts);
        assertTrue(facts.contains("player-2"), facts);
    }

    @Test
    void tokensStableWithinPack() throws IOException {
        Map<String, String> out = pack(players(true), w -> {
            w.addText("a.txt", "Alex then Notch then Alex\n");
            w.addText("b.txt", "Notch " + NOTCH_HEX + " " + NOTCH_UUID + " Alex\n");
        });
        // Notch was registered first, so player-1; the same token follows the name and both UUID forms.
        assertEquals("player-2 then player-1 then player-2\n", out.get("a.txt"));
        assertEquals("player-1 player-1 player-1 player-2\n", out.get("b.txt"));
        // A second pack numbers from its own table.
        PlayerTokens other = PlayerTokens.hiding().addPlayer("Zed", null).addPlayer("Notch", NOTCH_UUID);
        Map<String, String> out2 = pack(other, w -> w.addText("a.txt", "Notch Zed\n"));
        assertEquals("player-2 player-1\n", out2.get("a.txt"));
    }

    @Test
    void nameEqualsModIdKeepsModId() throws IOException {
        JsonObject dir = new JsonObject();
        JsonArray rows = new JsonArray();
        rows.add(row("create", ALEX_UUID));
        rows.add(row("Notch", NOTCH_UUID));
        dir.add("players", rows);
        PlayerTokens p = PlayerTokens.fromDirectory(dir, List.of(), true);
        Map<String, String> out = pack(p, Set.of("create", "sodium"), w -> {
            w.addText("mods/mods-list.txt", "create 6.0.1\nsodium 0.6.0\nNotch-helper 1.0\n");
            w.addText("evidence/logs/latest.log",
                    "Loading mod create\nLoading jar create-1.21.1-6.0.jar\nmodid=create ok\n"
                            + "<create> hello\ncreate joined the game\ncreate[/10.0.0.7:5555] logged in\n"
                            + "Notch joined the game\n");
        });
        assertEquals("create 6.0.1\nsodium 0.6.0\nNotch-helper 1.0\n", out.get("mods/mods-list.txt"));
        assertEquals("Loading mod create\nLoading jar create-1.21.1-6.0.jar\nmodid=create ok\n"
                + "<player-1> hello\nplayer-1 joined the game\nplayer-1[/[IP_REDACTED]:5555] logged in\n"
                + "player-2 joined the game\n", out.get("evidence/logs/latest.log"));
    }

    @Test
    void secretsRedactedWithPlayers() throws IOException {
        for (boolean hide : new boolean[] {false, true}) {
            Map<String, String> out = pack(players(hide), w -> {
                w.addText("evidence/logs/latest.log",
                        "<Notch> rcon.password=" + SECRET + "\n<Alex> token: " + SECRET + "\n");
                w.addText("watchtower/conf-redacted.conf", "API_KEY=" + SECRET + "\n");
                w.addJson("report/facts.json", JsonParser.parseString(
                        "{\"chat\":\"Notch said webhook=" + SECRET + "\",\"auth_token\":\"" + SECRET + "\"}"));
            });
            for (var e : out.entrySet()) {
                assertFalse(e.getValue().contains(SECRET), "hide=" + hide + " " + e.getKey() + ": " + e.getValue());
            }
            assertEquals(hide, !out.get("evidence/logs/latest.log").contains("Notch"));
        }
    }

    @Test
    void nonPlayerUuidStaysRedacted() throws IOException {
        Map<String, String> out = pack(players(true), w -> w.addText("evidence/logs/latest.log",
                "stranger " + STRANGER_UUID + " and " + STRANGER_UUID.replace("-", "") + " vs " + NOTCH_UUID + "\n"));
        assertEquals("stranger [UUID_REDACTED] and [UUID_REDACTED] vs player-1\n",
                out.get("evidence/logs/latest.log"));
    }

    @Test
    void undashedUuidMatched() throws IOException {
        // Directory holds a dashed id and a log holds the undashed form, and the other way round (R31 roster).
        Map<String, String> out = pack(players(true), w -> w.addText("a.txt", NOTCH_HEX + "\n"));
        assertEquals("player-1\n", out.get("a.txt"));
        PlayerTokens undashedDir = PlayerTokens.hiding().addPlayer("Notch", NOTCH_HEX);
        Map<String, String> out2 = pack(undashedDir, w -> w.addText("a.txt", NOTCH_UUID + "\n"));
        assertEquals("player-1\n", out2.get("a.txt"));
    }

    @Test
    void reportHasCountsOnly() throws IOException {
        Path zip = tmp.resolve("report.zip");
        String reportJson;
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), players(true), Set.of())) {
            w.addText("evidence/logs/latest.log",
                    "Notch joined from 10.1.2.3 token=" + SECRET + " id " + STRANGER_UUID + "\n");
            w.addJson("report/facts.json", JsonParser.parseString("{\"api_key\":\"" + SECRET + "\",\"n\":\"Alex\"}"));
            reportJson = w.report().toJson().toString();
            w.commit();
        }
        for (String value : new String[] {SECRET, "Notch", "Alex", "10.1.2.3", STRANGER_UUID, NOTCH_UUID}) {
            assertFalse(reportJson.contains(value), value + " leaked into " + reportJson);
        }
        JsonObject json = JsonParser.parseString(reportJson).getAsJsonObject();
        assertTrue(json.getAsJsonObject("rules").get("secret").getAsLong() >= 2);
        assertEquals(1, json.getAsJsonObject("rules").get("ipv4").getAsLong());
        assertTrue(json.getAsJsonObject("files").has("evidence/logs/latest.log"));
        Map<String, String> entries = read(zip);
        assertTrue(entries.containsKey("redaction.json"));
        for (String value : new String[] {SECRET, "Notch", "10.1.2.3"}) {
            assertFalse(entries.get("redaction.json").contains(value));
        }
    }

    @Test
    void closeWithoutCommitWritesNothing() throws IOException {
        Path dir = Files.createDirectory(tmp.resolve("out"));
        Path zip = dir.resolve("never.zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(), Set.of())) {
            w.addText("a.txt", "x\n");
        }
        try (var s = Files.list(dir)) {
            assertEquals(0, s.count());
        }
    }
}
