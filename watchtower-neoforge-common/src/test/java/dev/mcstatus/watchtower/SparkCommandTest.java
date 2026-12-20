package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.SparkCommand;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SparkCommandTest {

    @Test
    void onlyTwoSparkCommandsExistWithTheirExactText() {
        assertEquals(List.of("PROFILER_START", "PROFILER_STOP_SAVE"),
                Arrays.stream(SparkCommand.values()).map(Enum::name).toList());
        assertEquals("spark profiler start", SparkCommand.PROFILER_START.command());
        assertEquals("spark profiler stop --save-to-file", SparkCommand.PROFILER_STOP_SAVE.command());
    }

    @Test
    void serverContextTakesASparkCommandNotAString() throws Exception {
        Method m = ServerContext.class.getMethod("runSparkCommand", SparkCommand.class);
        assertEquals(boolean.class, m.getReturnType());
        boolean hasOldMethod = Arrays.stream(ServerContext.class.getMethods())
                .anyMatch(x -> x.getName().equals("runConsoleCommand"));
        assertFalse(hasOldMethod, "ServerContext must not run free-text console commands");
        assertTrue(ServerContext.class.isInterface());
    }
}
