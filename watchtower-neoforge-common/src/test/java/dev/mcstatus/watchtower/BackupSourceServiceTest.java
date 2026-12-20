package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.BackupSourceRoutes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupSourceServiceTest {

    @TempDir
    Path dir;

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void routesAreOwnerOnlyWithTheFourVerbs() {
        List<Route> routes = BackupSourceRoutes.routes(null);
        assertEquals(2, routes.size());
        for (Route r : routes) {
            assertEquals(Access.ROLE_OWNER, r.access(), r.path());
        }
        assertEquals(Set.of("DELETE", "GET", "PUT"), routes.get(0).methods());
        assertEquals("/api/backups/sources", routes.get(0).path());
        assertEquals(Set.of("POST"), routes.get(1).methods());
        assertEquals("/api/backups/sources/check", routes.get(1).path());
    }

    @Test
    void putWritesTheConfAndTheAnswerNeverHoldsTheKeys() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        Files.writeString(conf, "LOG_GZIP_COUNT=12\n");
        BackupSourceService.apply(conf, json("""
                {"enabled":true,"endpoint":"s3.us-west-004.backblazeb2.com","region":"us-west-004",
                 "bucket":"ironvale-backups","prefix":"world","access_key":"AKIDEXAMPLE","secret_key":"s3cr3tvalue"}"""));
        String text = Files.readString(conf);
        assertTrue(text.contains("BACKUP_S3_BUCKET=ironvale-backups"), text);
        assertTrue(text.contains("BACKUP_S3_SECRET_KEY=s3cr3tvalue"), text);
        assertTrue(text.contains("LOG_GZIP_COUNT=12"), "other lines keep their place:\n" + text);

        JsonObject view = BackupSourceService.view(WatchtowerConf.parse(text), Map.of());
        String answer = view.toString();
        assertFalse(answer.contains("AKIDEXAMPLE"), answer);
        assertFalse(answer.contains("s3cr3tvalue"), answer);
        JsonObject s = view.getAsJsonArray("sources").get(0).getAsJsonObject();
        assertTrue(s.get("has_secret").getAsBoolean());
        assertEquals("ironvale-backups", s.get("bucket").getAsString());
        assertFalse(s.has("access_key"));
        assertFalse(s.has("secret_key"));
        assertFalse(view.get("check_enabled").getAsBoolean(), "the global switch is Internet use's, not this PUT's");
    }

    @Test
    void anAbsentFieldIsLeftAndABlankSecretClears() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        BackupSourceService.apply(conf, json("{\"bucket\":\"b1\",\"access_key\":\"A\",\"secret_key\":\"S\"}"));
        BackupSourceService.apply(conf, json("{\"region\":\"eu-1\"}"));
        String text = Files.readString(conf);
        assertTrue(text.contains("BACKUP_S3_BUCKET=b1"), text);
        assertTrue(text.contains("BACKUP_S3_REGION=eu-1"), text);
        BackupSourceService.apply(conf, json("{\"secret_key\":\"\"}"));
        JsonObject s = BackupSourceService.view(WatchtowerConf.parse(Files.readString(conf)), Map.of())
                .getAsJsonArray("sources").get(0).getAsJsonObject();
        assertFalse(s.get("has_secret").getAsBoolean());
    }

    @Test
    void anEndpointWithASchemeOrSlashIsRefused() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        assertThrows(BackupSourceService.Refused.class,
                () -> BackupSourceService.apply(conf, json("{\"endpoint\":\"https://s3.example.com\"}")));
        assertThrows(BackupSourceService.Refused.class,
                () -> BackupSourceService.apply(conf, json("{\"endpoint\":\"s3.example.com/bucket\"}")));
        assertFalse(Files.exists(conf), "a refused request writes nothing");
    }

    @Test
    void endpointsThatPointBackAtThisMachineAreRefused() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        for (String bad : new String[] {"localhost", "LocalHost:9000", "minio.localhost", "127.0.0.1", "127.1.2.3:9000",
                "169.254.169.254", "0.0.0.0", "0.1.2.3", "300.1.1.1", "1.2.3", "1.2.3.4.5", "10", "s3.example.net:0",
                "s3.example.net:65536", "s3.example.net:99999"}) {
            assertThrows(BackupSourceService.Refused.class,
                    () -> BackupSourceService.apply(conf, json("{\"endpoint\":\"" + bad + "\"}")), bad);
        }
        assertFalse(Files.exists(conf), "a refused request writes nothing");
    }

    @Test
    void aLanHostIsAllowedOnPurposeForSelfHostedStorage() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        for (String ok : new String[] {"10.0.0.5:9000", "172.16.4.2", "192.168.1.20:9000", "minio.lan:9000"}) {
            BackupSourceService.apply(conf, json("{\"endpoint\":\"" + ok + "\"}"));
            assertTrue(Files.readString(conf).contains("BACKUP_S3_ENDPOINT=" + ok), ok);
        }
    }

    @Test
    void aTrailingPort443IsDroppedAndOtherPortsStay() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        BackupSourceService.apply(conf, json("{\"endpoint\":\"s3.example.net:443\"}"));
        String saved = Files.readString(conf);
        assertTrue(saved.contains("BACKUP_S3_ENDPOINT=s3.example.net"), saved);
        assertFalse(saved.contains(":443"), saved);
        BackupSourceService.apply(conf, json("{\"endpoint\":\"s3.example.net:9000\"}"));
        assertTrue(Files.readString(conf).contains("BACKUP_S3_ENDPOINT=s3.example.net:9000"), Files.readString(conf));
    }

    @Test
    void enabledThatIsNotABooleanIsABadValueAndNullLeavesItAlone() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        for (String bad : new String[] {"\"abc\"", "1", "{}", "[]"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> BackupSourceService.apply(conf, json("{\"enabled\":" + bad + "}")), bad);
            assertFalse(e instanceof BackupSourceService.Refused, "a plain bad value, which the route answers with 400");
        }
        BackupSourceService.apply(conf, json("{\"enabled\":null,\"region\":\"eu-1\"}"));
        assertFalse(Files.readString(conf).contains("BACKUP_S3_ENABLED"), Files.readString(conf));
        BackupSourceService.apply(conf, json("{\"enabled\":true}"));
        assertTrue(Files.readString(conf).contains("BACKUP_S3_ENABLED=true"));
    }

    @Test
    void theTooManyCodeHasWords() {
        assertTrue(BackupSourceService.errorText("too_many").contains("prefix"));
    }

    @Test
    void removeBlanksTheSourceAndForgetsItsResults() throws Exception {
        Path conf = dir.resolve("watchtower.conf");
        Path state = dir.resolve("state.json");
        BackupSourceService.apply(conf, json("{\"enabled\":true,\"bucket\":\"b1\",\"access_key\":\"A\",\"secret_key\":\"S\"}"));
        new BackupSourceStore(state).record(new SourceResult("s3", "Cloud storage", SourceResult.OK, 1,
                "2026-12-09T03:00:00Z", 1L, "2026-12-09T12:00:00Z", null));
        BackupSourceService.remove(conf, state);
        JsonObject s = BackupSourceService.view(WatchtowerConf.parse(Files.readString(conf)),
                new BackupSourceStore(state).read()).getAsJsonArray("sources").get(0).getAsJsonObject();
        assertFalse(s.get("enabled").getAsBoolean());
        assertFalse(s.get("has_secret").getAsBoolean());
        assertEquals("", s.get("bucket").getAsString());
        assertFalse(s.has("last"));
    }

    @Test
    void anErrorResultShowsWordsNotACode() {
        SourceResult bad = new SourceResult("s3", "Cloud storage", SourceResult.ERROR, 0, null, null,
                "2026-12-09T12:00:00Z", "refused_keys");
        JsonObject j = BackupSourceService.resultJson(bad);
        assertFalse(j.has("error_code"));
        assertTrue(j.get("error").getAsString().length() > 10, j.toString());
    }

    /** The shape file the Desk is built from names no key field. */
    @Test
    void theWireShapeNamesNoSecretField() throws Exception {
        Path shape = WireShapeRecorder.repoRoot().resolve("contracts").resolve("wire").resolve("backups-sources.shape.json");
        String text = Files.readString(shape);
        assertTrue(text.contains("has_secret"), text);
        assertFalse(text.contains("access_key"), text);
        assertFalse(text.contains("secret_key"), text);
    }
}
