package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.collect.PlayerTracker.PlayerRawEvent;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlayerLineEventsTest {

    private static final ZonedDateTime TS = ZonedDateTime.of(2026, 11, 21, 8, 0, 0, 0, ZoneId.systemDefault());
    private static final String I = "[21Nov2026 08:00:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: ";

    private static void check(String line, String action, String name) {
        PlayerRawEvent ev = PlayerLineEvents.fromLine(line, TS);
        assertNotNull(ev, line);
        assertEquals(action, ev.action());
        assertEquals(name, ev.name());
        assertEquals(TS, ev.when());
    }

    @Test
    void joinPlainBracketAndEntity() {
        check(I + "Alice joined the game", "join", "Alice");
        check("[21Nov2026 08:00:00.000] [Server thread/INFO]: [+] Bob", "join", "Bob");
        check(I + "Carol[/1.2.3.4:5555] logged in with entity id 12 at (1.0, 2.0, 3.0)", "join", "Carol[/1.2.3.4:5555]");
    }

    @Test
    void leaveAndDisconnect() {
        check(I + "Alice left the game", "leave", "Alice");
        check("[21Nov2026 08:00:00.000] [Server thread/INFO]: [-] Bob", "leave", "Bob");
        check(I + "Alice lost connection: Timed out", "leave", "?");
    }

    @Test
    void doneLineIsStart() {
        check(I + "Done (13.8s)! For help, type \"help\"", "server_start", "");
    }

    @Test
    void stoppingServerIsStop() {
        check(I + "Stopping server", "server_stop", "");
    }

    @Test
    void otherLineIsNull() {
        assertNull(PlayerLineEvents.fromLine(I + "Preparing level \"world\"", TS));
        assertNull(PlayerLineEvents.fromLine(I + "Alice joined the game", null));
    }
}
