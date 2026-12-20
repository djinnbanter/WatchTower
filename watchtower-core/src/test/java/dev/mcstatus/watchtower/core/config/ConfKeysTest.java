package dev.mcstatus.watchtower.core.config;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfKeysTest {

    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    @Test
    void everyKeyHasSentence() {
        for (ConfKey k : ConfKeys.ALL) {
            assertNotNull(k.sentence(), k.name());
            assertFalse(k.sentence().isBlank(), k.name());
            String sentence = k.sentence().strip();
            assertTrue(sentence.endsWith("."), k.name() + " sentence should end with a full stop");
            assertTrue(Character.isUpperCase(sentence.charAt(0)), k.name() + " sentence should start with a capital");
            assertTrue(sentence.split("\\s+").length >= 3, k.name() + " sentence is a fragment: " + sentence);
        }
    }

    /** R14 T12 (Q4): the baseline setting says what it does today. No issue is raised anywhere. */
    @Test
    void baselineThresholdTextSaysWhatItDoesToday() {
        String sentence = ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT.sentence();
        assertFalse(sentence.toLowerCase().contains("raises an issue"), sentence);
        assertFalse(sentence.contains("percent change"), sentence);
        assertFalse(sentence.contains("weekly summary"), sentence);
        assertTrue(sentence.contains("slower than the baseline"), sentence);
        assertTrue(sentence.contains("No Desk page shows this comparison yet"), sentence);
        assertTrue(sentence.contains("does not raise an issue"), sentence);
        assertTrue(sentence.contains("1 to 100"), sentence);
        assertEquals(1.0, ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT.min());
        assertEquals(100.0, ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT.max());
    }

    @Test
    void defaultsWithinRange() {
        for (ConfKey k : ConfKeys.ALL) {
            assertNotNull(k.defaultValue(), k.name());
            switch (k.type()) {
                case INT -> {
                    int d = Integer.parseInt(k.defaultValue());
                    if (k.min() != null) {
                        assertTrue(d >= k.min(), k.name() + " default below min");
                    }
                    if (k.max() != null) {
                        assertTrue(d <= k.max(), k.name() + " default above max");
                    }
                }
                case DOUBLE -> {
                    double d = Double.parseDouble(k.defaultValue());
                    if (k.min() != null) {
                        assertTrue(d >= k.min(), k.name() + " default below min");
                    }
                    if (k.max() != null) {
                        assertTrue(d <= k.max(), k.name() + " default above max");
                    }
                }
                case BOOL -> assertTrue(k.defaultValue().equals("true") || k.defaultValue().equals("false"), k.name());
                default -> {
                }
            }
            if (k.clampOnRead()) {
                assertTrue(k.min() != null || k.max() != null, k.name() + " clamps on read but has no range");
            }
            if (k.min() != null && k.max() != null) {
                assertTrue(k.min() <= k.max(), k.name());
            }
        }
    }

    @Test
    void namesUnique() {
        Set<String> seen = new HashSet<>();
        for (ConfKey k : ConfKeys.ALL) {
            assertTrue(seen.add(k.name()), "duplicate " + k.name());
        }
    }

    @Test
    void concreteNamesAreValidConfKeys() {
        for (ConfKey k : ConfKeys.ALL) {
            if (!k.pattern()) {
                assertTrue(NAME.matcher(k.name()).matches(), k.name());
            }
        }
    }

    @Test
    void everyPublicKeyFieldIsInAll() throws IllegalAccessException {
        Set<String> inAll = new HashSet<>();
        for (ConfKey k : ConfKeys.ALL) {
            inAll.add(k.name());
        }
        int fields = 0;
        for (Field f : ConfKeys.class.getDeclaredFields()) {
            if (Modifier.isPublic(f.getModifiers()) && Modifier.isStatic(f.getModifiers())
                    && f.getType() == ConfKey.class) {
                fields++;
                ConfKey k = (ConfKey) f.get(null);
                assertEquals(f.getName(), k.name(), "field name matches key name");
                assertTrue(inAll.contains(k.name()), f.getName() + " missing from ALL");
            }
        }
        assertEquals(ConfKeys.ALL.size() - 1, fields, "every key but the pattern entry has a field");
    }

    @Test
    void keyCountPinned() {
        long concrete = ConfKeys.ALL.stream().filter(k -> !k.pattern()).count();
        assertEquals(179L, concrete);
        assertEquals(1, ConfKeys.ALL.stream().filter(ConfKey::pattern).count());
    }

    @Test
    void runningModDefaultsWin() {
        assertEquals("12", ConfKeys.LOG_GZIP_COUNT.defaultValue(), "fromMap says 5, the running mod injects 12");
        assertEquals("wall_clock", ConfKeys.REPORT_SCHEDULE_MODE.defaultValue(), "the template writes off; code defaults to wall clock");
        assertEquals("24", ConfKeys.LIVE_RAW_HOURS.defaultValue());
        assertEquals("5", ConfKeys.DISK_JUMP_PCT.defaultValue());
        assertEquals("10", ConfKeys.DISK_JUMP_GB.defaultValue());
        assertEquals("2160", ConfKeys.LIVE_RETENTION_HOURS.defaultValue());
    }

    @Test
    void clampOnReadKeysAreExactlyTheOnesReadersClampToday() {
        Set<String> clamped = new LinkedHashSet<>();
        for (ConfKey k : ConfKeys.ALL) {
            if (k.clampOnRead()) {
                clamped.add(k.name());
            }
        }
        assertEquals(Set.of("LOOKBACK_HOURS", "BACKUP_STALE_HOURS", "STARTUP_PROFILE_BOOT_DELAY_SEC",
                "MODS_DEEP_MAX_JARS_PER_WAKE", "PLAYER_DIRECTORY_POLL_SEC",
                "STORAGE_SQLITE_WAL_SIZE_LIMIT_MB", "STORAGE_SQLITE_WRITER_TIMEOUT_MS",
                "SCORECARD_LOW_TPS_MINUTES_24H", "LIVE_RETENTION_HOURS",
                "BACKUP_RUNNING_MAX_HOURS", "BACKUP_VERIFY_WARN_FILES", "PLAYER_HISTORY_DAYS"), clamped);
        assertEquals(1.0, ConfKeys.LOOKBACK_HOURS.min());
        assertEquals(720.0, ConfKeys.LOOKBACK_HOURS.max());
        // 15 keys carry a range that only the settings save applies.
        long saveOnly = ConfKeys.ALL.stream()
                .filter(k -> !k.clampOnRead() && (k.min() != null || k.max() != null)).count();
        assertEquals(25, saveOnly);
        assertFalse(ConfKeys.OPS_POLL_SEC.clampOnRead());
        assertEquals(15.0, ConfKeys.OPS_POLL_SEC.min());
        assertEquals(3600.0, ConfKeys.OPS_POLL_SEC.max());
    }

    @Test
    void deadKeysStayOut() {
        for (String name : List.of("OVERLAP_MINUTES", "LOG_TAIL_LINES", "REPORT_DIR")) {
            assertEquals(Optional.empty(), ConfKeys.find(name), name);
        }
    }

    @Test
    void liveRawHoursClampIsAnExceptionNamedOnTheKey() {
        assertFalse(ConfKeys.LIVE_RAW_HOURS.clampOnRead());
        assertNotNull(ConfKeys.LIVE_RAW_HOURS.note());
        assertTrue(ConfKeys.LIVE_RAW_HOURS.note().contains("engine"));
    }

    @Test
    void cliBuilderOverridesAreNotedOnTheirKeys() {
        for (ConfKey k : List.of(ConfKeys.LOG_GZIP_COUNT, ConfKeys.INCREMENTAL, ConfKeys.LOOKBACK_HOURS,
                ConfKeys.FORENSICS_INDEX_ON_REPORT, ConfKeys.PANEL)) {
            assertNotNull(k.note(), k.name());
            assertTrue(k.note().toLowerCase().contains("builder"), k.name());
        }
    }

    @Test
    void packSwitchesAreBoolKeysDefaultingOn() {
        for (ConfKey k : List.of(ConfKeys.BACKUP_VERIFY_ENABLED, ConfKeys.LOG_STALE_ENABLED,
                ConfKeys.MOD_ISSUES_ENABLED)) {
            assertEquals(ConfKey.Type.BOOL, k.type());
            assertEquals("true", k.defaultValue());
        }
    }

    @Test
    void patternEntryCoversDetectorSwitches() {
        Optional<ConfKey> found = ConfKeys.find("BRAND_NEW_DETECTOR_ENABLED");
        assertTrue(found.isPresent());
        assertEquals(ConfKey.Type.BOOL, found.get().type());
        assertEquals("true", found.get().defaultValue());
        assertEquals("BRAND_NEW_DETECTOR_ENABLED", found.get().name());
        assertEquals(ConfKeys.WORLD_PRESSURE_ENABLED, ConfKeys.find("WORLD_PRESSURE_ENABLED").orElseThrow());
        assertEquals(Optional.empty(), ConfKeys.find("NOT_A_REAL_KEY"));
        assertEquals(Optional.empty(), ConfKeys.find("_ENABLED"));
    }
}
