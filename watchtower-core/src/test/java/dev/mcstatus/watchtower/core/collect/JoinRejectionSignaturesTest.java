package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.log.JoinRejectionSignatures;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JoinRejectionSignaturesTest {

    private static String load(String name) throws Exception {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path c : List.of(
                cwd.resolve("samples/fixtures/join-clinic").resolve(name),
                cwd.resolve("../samples/fixtures/join-clinic").resolve(name),
                cwd.resolve("../../samples/fixtures/join-clinic").resolve(name))) {
            if (Files.isRegularFile(c)) {
                return Files.readString(c).strip();
            }
        }
        throw new IllegalStateException("fixture not found: " + name);
    }

    @Test
    void mismatchedChannelParsesModIds() throws Exception {
        var hit = JoinRejectionSignatures.match(load("neoforge-mismatched-channel.log"));
        assertNotNull(hit);
        assertEquals("mismatched_channel", hit.kind());
        assertTrue(hit.modIds().contains("create"));
        assertTrue(hit.modIds().contains("flywheel"));
        assertFalse(hit.player().isBlank());
    }

    @Test
    void missingModParsesModIds() throws Exception {
        var hit = JoinRejectionSignatures.match(load("neoforge-missing-mod.log"));
        assertNotNull(hit);
        assertEquals("missing_mod", hit.kind());
        assertTrue(hit.modIds().contains("create"));
        assertTrue(hit.modIds().contains("jei"));
    }

    @Test
    void fabricWrongVersionParsesModId() throws Exception {
        var hit = JoinRejectionSignatures.match(load("fabric-mod-rejection.log"));
        assertNotNull(hit);
        assertEquals("wrong_version", hit.kind());
        assertTrue(hit.modIds().stream().anyMatch(id -> id.contains("fabric")));
    }

    @Test
    void ordinaryTimeoutDoesNotMatch() throws Exception {
        assertNull(JoinRejectionSignatures.match(load("ordinary-timeout.log")));
    }

    @Test
    void incompatibleClientWithGameProfileHashIsUnknownPack() {
        String line = "[03Nov2025 06:43:07.515] [Netty Server IO #1/INFO] [net.minecraft.server.network.ServerConnectionListener/]: "
                + "com.mojang.authlib.GameProfile@6500b18[id=<null>,name=Steve,properties={},legacy=false] "
                + "lost connection: Incompatible client! Please use NeoForge 21.1.77";
        var hit = JoinRejectionSignatures.match(line);
        assertNotNull(hit);
        assertEquals("unknown_pack", hit.kind());
        assertTrue(hit.modIds().isEmpty(), "ids: " + hit.modIds());
        assertEquals("Steve", hit.player());
        // near-miss: a real mod mismatch line with a profile hash stays wrong_version
        var near = JoinRejectionSignatures.match(
                "com.mojang.authlib.GameProfile@6500b18[id=<null>,name=Steve,properties={},legacy=false] "
                        + "lost connection: Mod mismatch: create@6.0.10 required, client has 6.0.9");
        assertNotNull(near);
        assertEquals("wrong_version", near.kind());
        assertEquals(List.of("create"), near.modIds(), "the profile hash is not a mod, the real mod still is");
    }

    @Test
    void forgeMismatchedModChannelListIsMismatchedChannel() {
        var hit = JoinRejectionSignatures.match(
                "Steve lost connection: Connection closed - mismatched mod channel list");
        assertNotNull(hit);
        assertEquals("mismatched_channel", hit.kind());
        // near-miss: a plain closed connection is not a join rejection
        assertNull(JoinRejectionSignatures.match("Steve lost connection: Connection closed"));
    }

    @Test
    void missingModStepsAreTheNewText() {
        var hit = JoinRejectionSignatures.match(
                "Steve lost connection: You are missing required mods: mobsbegone. Please install them to join this server.");
        assertNotNull(hit);
        assertEquals("missing_mod", hit.kind());
        assertEquals("If the client lacks a mod the server has, install it at the server's version. "
                        + "If the client has a mod the server lacks, remove it from the client. "
                        + "If that mod belongs in the pack, add it to the server instead.",
                JoinRejectionSignatures.fixStepsFor("missing_mod").get(0));
    }
}
