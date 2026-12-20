package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.log.PlayerLineEvents;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The words after "lost connection:" become one of four end reasons. */
class LogPatternsEndReasonTest {

    private static final ZonedDateTime TS = ZonedDateTime.of(2026, 11, 21, 9, 0, 0, 0, ZoneId.systemDefault());
    private static final String N = "[21Nov2026 09:00:00.000] [Server thread/INFO] [minecraft/ServerGamePacketListenerImpl]: ";

    @Test
    void plainDisconnectIsLeft() {
        assertEquals("left", PlayerEndReason.classify("Disconnected"));
        assertEquals("left", PlayerEndReason.classify(""));
        assertEquals("left", PlayerEndReason.classify("Quit"));
    }

    @Test
    void timeoutsAndBrokenConnectionsAreTimedOut() {
        assertEquals("timed_out", PlayerEndReason.classify("Timed out"));
        assertEquals("timed_out", PlayerEndReason.classify("Internal Exception: io.netty.handler.timeout.ReadTimeoutException"));
        assertEquals("timed_out", PlayerEndReason.classify("Connection reset"));
    }

    @Test
    void kicksAndBansAreKicked() {
        assertEquals("kicked", PlayerEndReason.classify("Kicked by an operator"));
        assertEquals("kicked", PlayerEndReason.classify("Flying is not enabled on this server"));
        assertEquals("kicked", PlayerEndReason.classify("You have been idle for too long!"));
        assertEquals("kicked", PlayerEndReason.classify("You are banned from this server."));
    }

    @Test
    void refusalsAreRecognised() {
        assertTrue(PlayerEndReason.isRefusal("You are not whitelisted on this server!"));
        assertTrue(PlayerEndReason.isRefusal("The server is full!"));
        assertTrue(PlayerEndReason.isRefusal("Failed to connect to server: Incompatible mod set"));
        assertFalse(PlayerEndReason.isRefusal("Timed out"));
        assertFalse(PlayerEndReason.isRefusal("Disconnected"));
    }

    @Test
    void lostConnectionLineCarriesReasonAndTheRealName() {
        PlayerTracker.PlayerRawEvent ev = PlayerLineEvents.fromLine(N + "Alice lost connection: Timed out", TS);
        assertNotNull(ev);
        assertEquals("leave", ev.action());
        assertEquals("?", ev.name());
        assertEquals("timed_out", ev.reason());
        assertEquals("Alice", ev.reasonFor());
        PlayerTracker.PlayerRawEvent withIp = PlayerLineEvents.fromLine(
                N + "Bob[/10.0.0.5:5555] lost connection: Kicked by an operator", TS);
        assertNotNull(withIp);
        assertEquals("Bob", withIp.reasonFor());
        assertEquals("kicked", withIp.reason());
    }

    @Test
    void leftTheGameLineHasNoReasonOfItsOwn() {
        PlayerTracker.PlayerRawEvent ev = PlayerLineEvents.fromLine(
                "[21Nov2026 09:00:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Alice left the game", TS);
        assertNotNull(ev);
        assertNull(ev.reason());
    }

    @Test
    void fixtureLinesGiveFourReasons() throws Exception {
        List<String> got = new ArrayList<>();
        for (String line : Files.readAllLines(fixture().resolve("logs/latest.log"))) {
            ZonedDateTime ts = CollectSupport.parseLogTs(line);
            PlayerTracker.PlayerRawEvent ev = PlayerLineEvents.fromLine(line, ts);
            if (ev != null && ev.reasonFor() != null) {
                got.add(ev.reasonFor() + ":" + ev.reason() + ":" + PlayerEndReason.isRefusal(line));
            }
        }
        assertEquals(List.of("Alice:left:false", "Bob:timed_out:false", "Dave:left:true", "Carol:kicked:false"), got);
    }

    static Path fixture() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p : new Path[] {
                cwd.resolve("samples/fixtures/player-end-reasons"),
                cwd.resolve("../samples/fixtures/player-end-reasons"),
                cwd.resolve("../../samples/fixtures/player-end-reasons")}) {
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        throw new IllegalStateException("missing fixture player-end-reasons");
    }
}
