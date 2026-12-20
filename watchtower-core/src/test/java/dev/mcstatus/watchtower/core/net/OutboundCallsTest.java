package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundCallsTest {

    @Test
    void everyInventoryCallIsDeclared() {
        List<String> names = OutboundCalls.ALL.stream().map(OutboundCall::name).toList();
        assertEquals(List.of("modrinth-file", "modrinth-lookup", "spark-bytebin", "update-check",
                "rulebook", "mod-metadata", "player-avatars", "backup-s3"), names);
        assertEquals(names.size(), new HashSet<>(names).size(), "names are unique");
    }

    @Test
    void everyCallHasARealConfKeyAndLimits() {
        for (OutboundCall c : OutboundCalls.ALL) {
            ConfKey k = ConfKeys.find(c.confKey().name()).orElse(null);
            assertNotNull(k, c.name() + " conf key is in ConfKeys");
            assertEquals(c.confKey(), k, c.name());
            assertFalse(c.sends().isBlank(), c.name() + " says what it sends");
            assertTrue(c.timeout().toMillis() > 0, c.name());
            assertTrue(c.maxBytes() > 0, c.name());
            assertTrue(!c.hosts().isEmpty() || !c.addressKeys().isEmpty(), c.name() + " has a host source");
        }
    }

    @Test
    void declaredDefaultMatchesTheConfDefault() {
        for (OutboundCall c : OutboundCalls.ALL) {
            assertEquals(c.defaultOn(), c.isOn(WatchtowerConf.empty()), c.name());
        }
    }

    @Test
    void newKeysDefaultOff() {
        assertEquals("false", ConfKeys.SPARK_BYTEBIN_IMPORT.defaultValue());
        assertEquals("false", ConfKeys.PLAYER_AVATARS.defaultValue());
        assertEquals(ConfKey.Type.BOOL, ConfKeys.SPARK_BYTEBIN_IMPORT.type());
        assertEquals(ConfKey.Type.BOOL, ConfKeys.PLAYER_AVATARS.type());
        Set<String> keys = new HashSet<>();
        for (OutboundCall c : OutboundCalls.ALL) {
            keys.add(c.confKey().name());
        }
        assertTrue(keys.contains("SPARK_BYTEBIN_IMPORT"));
        assertFalse(OutboundCalls.SPARK_BYTEBIN.isOn(WatchtowerConf.empty()));
        assertTrue(OutboundCalls.SPARK_BYTEBIN.isOn(WatchtowerConf.parse("SPARK_BYTEBIN_IMPORT=true")));
    }

    @Test
    void avatarsAreADeclaredCallOffByDefault() {
        assertEquals("crafthead.net", OutboundCalls.PLAYER_AVATARS.hosts().iterator().next());
        assertFalse(OutboundCalls.PLAYER_AVATARS.isOn(WatchtowerConf.empty()));
        assertTrue(OutboundCalls.PLAYER_AVATARS.isOn(WatchtowerConf.parse("PLAYER_AVATARS=true")));
    }

    @Test
    void gatesReadTheConfTheWayTheCallersDoToday() {
        assertFalse(OutboundCalls.RULEBOOK.isOn(WatchtowerConf.parse("RULEBOOK_UPDATES=yes")));
        assertTrue(OutboundCalls.RULEBOOK.isOn(WatchtowerConf.parse("RULEBOOK_UPDATES=ON")));
        assertFalse(OutboundCalls.RULEBOOK.isOn(WatchtowerConf.parse("RULEBOOK_UPDATES=off")));
    }

    /**
     * R52 T7a (D-87): nothing leaves the server until the owner turns a call on. Maintainer, 12 Dec 2026: the one
     * exception is rulebook updates, which are on by default (the setup wizard gates the first fetch).
     */
    @Test
    void allOffByDefaultExceptRulebookUpdates() {
        for (OutboundCall c : OutboundCalls.ALL) {
            if (c == OutboundCalls.RULEBOOK) {
                continue;
            }
            assertFalse(c.defaultOn(), c.name() + " is declared off by default");
            assertFalse(c.isOn(WatchtowerConf.empty()), c.name() + " is off with no conf");
        }
        assertTrue(OutboundCalls.RULEBOOK.defaultOn());
        assertTrue(OutboundCalls.RULEBOOK.isOn(WatchtowerConf.empty()));
        assertEquals("on", ConfKeys.RULEBOOK_UPDATES.defaultValue());
        assertEquals("official", ConfKeys.RULEBOOK_SOURCE.defaultValue());
        assertEquals(java.util.Set.of(dev.mcstatus.watchtower.core.update.OfficialRulebook.HOST), OutboundCalls.RULEBOOK.hosts());
        assertEquals(List.of(ConfKeys.RULEBOOK_DEV_URL, ConfKeys.INTEL_PACK_URL), OutboundCalls.RULEBOOK.addressKeys());
        assertEquals("false", ConfKeys.UPDATE_CHECK.defaultValue());
        assertEquals("false", ConfKeys.MOD_MUTATE_ENABLED.defaultValue());
        assertEquals("false", ConfKeys.MODRINTH_LOOKUP_ON_REPORT.defaultValue());
    }

    /** Board data 9a: the cloud backup check is off until both switches are on, and reads at most 1 MiB in 15 s. */
    @Test
    void backupS3CallIsOffByDefaultAndBounded() {
        OutboundCall c = OutboundCalls.BACKUP_S3_LIST;
        assertEquals("backup-s3", c.name());
        assertFalse(c.isOn(WatchtowerConf.empty()));
        assertTrue(c.isOn(WatchtowerConf.parse("BACKUP_CLOUD_CHECK_ENABLED=true")));
        assertEquals(java.time.Duration.ofSeconds(15), c.timeout());
        assertEquals(1024L * 1024L, c.maxBytes());
        assertTrue(c.hosts().isEmpty(), "the only host is the one the owner typed");
        assertEquals(List.of(ConfKeys.BACKUP_S3_ENDPOINT), c.addressKeys());
        assertEquals("false", ConfKeys.BACKUP_CLOUD_CHECK_ENABLED.defaultValue());
        assertEquals("false", ConfKeys.BACKUP_S3_ENABLED.defaultValue());
        assertTrue(ConfKeys.BACKUP_S3_ACCESS_KEY.sentence().contains("which is a secret"));
        assertTrue(ConfKeys.BACKUP_S3_SECRET_KEY.sentence().contains("which is a secret"));
    }
}
