package dev.mcstatus.watchtower.core.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** R53 T2: one place for display zone, machine stamps and date patterns (D-100: no conf key). */
class TimesTest {

    private final TimeZone savedZone = TimeZone.getDefault();
    private final Locale savedLocale = Locale.getDefault();

    @AfterEach
    void restore() {
        TimeZone.setDefault(savedZone);
        Locale.setDefault(savedLocale);
    }

    @Test
    void isoRoundTrip() {
        Instant t = Instant.parse("2026-11-16T10:15:30.123Z");
        assertEquals("2026-11-16T10:15:30.123Z", Times.iso(t));
        assertEquals(Optional.of(t), Times.parseIso(Times.iso(t)));
        assertEquals(Optional.empty(), Times.parseIso("not a time"));
        assertEquals(Optional.empty(), Times.parseIso(null));
        assertEquals(Optional.of(Instant.parse("2026-11-16T10:00:00Z")), Times.parseIso("2026-11-16T12:00:00+02:00"));
    }

    @Test
    void machineStampStaysUtcWhateverTheZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
        assertEquals("1970-01-01T00:00:00Z", Times.iso(Instant.EPOCH));
    }

    /** The seam follows the system zone, and display text is cut in that zone and nowhere else. */
    @Test
    void displayUsesOneZoneSeam() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
        assertEquals(ZoneId.of("Asia/Tokyo"), Times.displayZone());
        assertEquals("1970-01-01 09:00:00", Times.display(Instant.EPOCH));
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
        assertEquals(ZoneId.of("America/New_York"), Times.displayZone());
        assertEquals("1969-12-31 19:00:00", Times.display(Instant.EPOCH));
        // The old display helper goes through the same seam.
        assertEquals("1969-12-31 19:00:00", TimeParse.fmtTime("1970-01-01T00:00:00Z"));
    }

    @Test
    void patternsIgnoreHostLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        assertEquals("Nov 16", Times.pattern("MMM dd").format(LocalDate.of(2026, 11, 16)));
        assertEquals("2026-11-16_10-15-30",
                Times.pattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneOffset.UTC)
                        .format(Instant.parse("2026-11-16T10:15:30Z")));
    }

    /** Display and filename stamps must call the seam, not the zone directly (A2 and the coordinator ruling). */
    @Test
    void displayAndFilenameSitesCallTheSeam() throws IOException {
        Path repo = Path.of("").toAbsolutePath();
        while (repo != null && !Files.isRegularFile(repo.resolve("settings.gradle"))) {
            repo = repo.getParent();
        }
        assertNotNull(repo, "settings.gradle not found");
        String core = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
        String wnf = "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java";
        Map<String, Integer> expected = Map.of(
                core + "util/TimeParse.java", 1,
                core + "report/engine/ReportConfig.java", 1,
                core + "report/engine/ReportEngine.java", 1,
                core + "report/dr/DrBundlePackager.java", 1,
                core + "report/support/SupportComposer.java", 1,
                core + "report/support/SupportBundlePackager.java", 1,
                core + "config/ModConfigService.java", 1,
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/StorageQuarantine.java", 1,
                wnf, 1);
        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            String src = Files.readString(repo.resolve(e.getKey()), StandardCharsets.UTF_8);
            assertEquals(e.getValue().intValue(), src.split("Times\\.displayZone\\(\\)", -1).length - 1,
                    e.getKey() + " calls the display seam");
        }
        for (String pure : new String[] {core + "util/TimeParse.java", wnf}) {
            assertFalse(Files.readString(repo.resolve(pure), StandardCharsets.UTF_8).contains("ZoneId.systemDefault()"),
                    pure + " has no direct system zone");
        }
    }
}
