package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotWriterBestEffortTest {

    @Test
    void platformWriteStaysBestEffort() throws Exception {
        Path source = Path.of("src/main/java/dev/mcstatus/watchtower/SnapshotWriter.java");
        String text = Files.readString(source, StandardCharsets.UTF_8);

        int platformStart = text.indexOf("void writePlatformStamp");
        assertTrue(platformStart >= 0, "writePlatformStamp must exist");
        int platformEnd = text.indexOf("\n    private static double round1", platformStart);
        assertTrue(platformEnd > platformStart, "writePlatformStamp body must be bounded");
        String platformMethod = text.substring(platformStart, platformEnd);
        assertTrue(platformMethod.contains("catch"), "platform write must stay inside try/catch");

        int writeStart = text.indexOf("public static void write(");
        assertTrue(writeStart >= 0, "write must exist");
        int writeEnd = text.indexOf("void writePlatformStamp", writeStart);
        String writeMethod = text.substring(writeStart, writeEnd);
        assertTrue(writeMethod.contains("write(\"snapshot\""),
                "snapshot write must happen in write()");
        assertFalse(platformMethod.contains("write(\"snapshot\""),
                "snapshot write must not be inside writePlatformStamp");
    }
}
