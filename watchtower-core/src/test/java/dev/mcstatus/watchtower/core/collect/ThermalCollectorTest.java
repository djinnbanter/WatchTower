package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ThermalCollectorTest {

    @Test
    void readsMockSysfsTemps() throws Exception {
        Path tmp = Files.createTempDirectory("wt-hwmon");
        Path hwmon0 = tmp.resolve("hwmon0");
        Files.createDirectories(hwmon0);
        Files.writeString(hwmon0.resolve("name"), "k10temp");
        Files.writeString(hwmon0.resolve("temp1_input"), "68500");
        Files.writeString(hwmon0.resolve("temp1_label"), "Tctl");

        JsonObject thermal = ThermalCollector.collect(tmp);
        assertTrue(thermal.get("available").getAsBoolean());
        assertEquals("sysfs", thermal.get("source").getAsString());
        assertTrue(thermal.get("package_c").getAsDouble() >= 68.0);
        assertFalse(thermal.getAsJsonArray("zones").isEmpty());
    }

    private static Path hwmonWith(String milliC) throws Exception {
        Path tmp = Files.createTempDirectory("wt-hwmon-limits");
        Path hwmon0 = tmp.resolve("hwmon0");
        Files.createDirectories(hwmon0);
        Files.writeString(hwmon0.resolve("name"), "k10temp");
        Files.writeString(hwmon0.resolve("temp1_input"), milliC);
        Files.writeString(hwmon0.resolve("temp1_label"), "Tctl");
        return tmp;
    }

    @Test
    void reportsWarnAndDangerFromTheBook() throws Exception {
        // D17: the collector reports the rulebook's thermal bands (85 warn, 95 danger), not a literal.
        JsonObject thermal = ThermalCollector.collect(hwmonWith("68500"),
                dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(
                        dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook()));
        assertEquals(85.0, thermal.get("warn_threshold_c").getAsDouble(), 0.001);
        assertEquals(95.0, thermal.get("danger_threshold_c").getAsDouble(), 0.001);
    }

    @Test
    void followsACustomResolver() throws Exception {
        var b = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        java.util.Map<String, Object> nums = new java.util.LinkedHashMap<>(b.limits());
        nums.put("limit.band.thermal_c.warn", 80.0);
        nums.put("limit.band.thermal_c.danger", 90.0);
        var moved = new dev.mcstatus.watchtower.core.rulebook.Rulebook(b.id(), b.version(), b.rules(), nums,
                b.lists(), b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower());
        JsonObject thermal = ThermalCollector.collect(hwmonWith("68500"),
                dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(moved));
        assertEquals(80.0, thermal.get("warn_threshold_c").getAsDouble(), 0.001);
        assertEquals(90.0, thermal.get("danger_threshold_c").getAsDouble(), 0.001);
    }

    @Test
    void badSensorDoesNotHideOthers() throws Exception {
        Path tmp = Files.createTempDirectory("wt-hwmon-bad");
        Path bad = tmp.resolve("hwmon0");
        Files.createDirectories(bad);
        Files.writeString(bad.resolve("name"), "broken");
        Files.writeString(bad.resolve("temp1_input"), "abc");
        Path good = tmp.resolve("hwmon1");
        Files.createDirectories(good);
        Files.writeString(good.resolve("name"), "acpitz");
        Files.writeString(good.resolve("temp1_input"), "52000");

        JsonObject thermal = ThermalCollector.collect(tmp);
        assertTrue(thermal.get("available").getAsBoolean());
        assertEquals(1, thermal.getAsJsonArray("zones").size());
        assertEquals(52.0, thermal.get("package_c").getAsDouble(), 0.01);
    }

    @Test
    void unavailableWhenNoHwmon() throws Exception {
        Path empty = Files.createTempDirectory("wt-hwmon-empty");
        JsonObject thermal = ThermalCollector.collect(empty);
        assertFalse(thermal.get("available").getAsBoolean());
        assertEquals("no_sensors", thermal.get("reason").getAsString());
    }

    @Test
    void ioErrorKeepsFlagClear() {
        Thread.interrupted();
        try {
            JsonObject out = ThermalCollector.runSensors(new dev.mcstatus.watchtower.core.fs.ProcessRunner(null, (cmd, env, merge) -> {
                throw new java.io.IOException("no sensors binary");
            }));
            assertNull(out);
            assertFalse(Thread.interrupted(), "IOException must not set the interrupt flag");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptRestoresFlag() {
        Thread.interrupted();
        try {
            JsonObject out = ThermalCollector.runSensors(new dev.mcstatus.watchtower.core.fs.ProcessRunner(null, (cmd, env, merge) -> new FakeProcess()));
            assertNull(out);
            assertTrue(Thread.interrupted(), "InterruptedException must restore the flag");
        } finally {
            Thread.interrupted();
        }
    }
}
