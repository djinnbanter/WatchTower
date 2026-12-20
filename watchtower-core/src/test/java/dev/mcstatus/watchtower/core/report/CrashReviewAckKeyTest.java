package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R22: the same five rows as `isAcked matches Java` in groups.test.ts. */
class CrashReviewAckKeyTest {

    @Test
    void ackKeysMatchJava() {
        check("crash-1.txt", "crash-reports/crash-1.txt", true);
        check("crash-reports/crash-1.txt", "crash-1.txt", true);
        check("crash-reports/crash-1.txt", "crash-reports/crash-1.txt", true);
        check("other.txt", "crash-1.txt", false);
        check(null, "crash-1.txt", false);
    }

    private static void check(String key, String file, boolean expected) {
        JsonObject acks = new JsonObject();
        if (key != null) {
            acks.add(key, new JsonObject());
        }
        assertEquals(expected, CrashReviewState.isCrashAcked(acks, file), key + " / " + file);
    }
}
