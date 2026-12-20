package dev.mcstatus.watchtower.core.report;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * AMP pack, 25 Nov 2026: Java 21.0.13.1 and mod versions such as 21.1.0.14 have four numbers, so the IPv4
 * rule turned them into [IP_REDACTED]. Versions stay readable; real addresses are still removed.
 */
class RedactionVersionNumbersTest {

    private static String r(String s) {
        return RedactionRules.standard().redactLine(s, null, RedactionReport.Counter.NONE);
    }

    @Test
    void javaVersionInCrashReportStays() {
        assertEquals("\tJava Version: 21.0.13.1, Eclipse Adoptium", r("\tJava Version: 21.0.13.1, Eclipse Adoptium"));
    }

    @Test
    void javaVersionInLogStays() {
        assertEquals("JVM identified as Eclipse Adoptium OpenJDK 64-Bit Server VM 21.0.13.1+2-LTS",
                r("JVM identified as Eclipse Adoptium OpenJDK 64-Bit Server VM 21.0.13.1+2-LTS"));
        assertEquals("starting: java version 21.0.13.1 by Eclipse Adoptium; OS Linux",
                r("starting: java version 21.0.13.1 by Eclipse Adoptium; OS Linux"));
    }

    @Test
    void javaVersionInEnvironmentJsonStays() {
        assertEquals("  \"java_version\": \"21.0.13.1\",", r("  \"java_version\": \"21.0.13.1\","));
    }

    @Test
    void modVersionInJarNameStays() {
        assertEquals("\t\tBiomesOPlenty-neoforge-1.21.1-21.1.0.14.jar       |Biomes O' Plenty",
                r("\t\tBiomesOPlenty-neoforge-1.21.1-21.1.0.14.jar       |Biomes O' Plenty"));
        assertEquals("Found mod file \"Clumps-neoforge-1.21.1-19.0.0.1.jar\" [locator]",
                r("Found mod file \"Clumps-neoforge-1.21.1-19.0.0.1.jar\" [locator]"));
    }

    @Test
    void modVersionColumnInModsListStays() {
        assertEquals("biomesoplenty\t21.1.0.14\tBiomes O' Plenty", r("biomesoplenty\t21.1.0.14\tBiomes O' Plenty"));
        assertEquals("terrablender\t4.1.0.8\tTerraBlender", r("terrablender\t4.1.0.8\tTerraBlender"));
    }

    @Test
    void modVersionColumnInCrashReportModListStays() {
        String row = "\t\tBiomesOPlenty-neoforge-1.21.1-21.1.0.14.jar       |Biomes O' Plenty              "
                + "|biomesoplenty                 |21.1.0.14            |Manifest: NOSIGNATURE";
        assertEquals(row, r(row));
        String bare = "|biomesoplenty |21.1.0.14 |Manifest";
        assertEquals(bare, r(bare));
        String clumps = "\t\tClumps-neoforge-1.21.1-19.0.0.1.jar               |Clumps                        "
                + "|clumps                        |19.0.0.1             |Manifest: NOSIGNATURE";
        assertEquals(clumps, r(clumps));
    }

    /** latest.log prints the mod list as "name version (id)" under the "Mod List" block; AMP pack 25 Nov (defect 7). */
    @Test
    void modVersionInLatestLogModListLineStays() {
        String[] rows = {
                "\t\tBiomes O' Plenty 21.1.0.14 (biomesoplenty)",
                "\t\tClumps 19.0.0.1 (clumps)",
                "\t\tGlitchCore 2.1.0.2 (glitchcore)",
                "\t\tSerene Seasons 10.1.0.9 (sereneseasons)",
                "\t\tTerraBlender 4.1.0.8 (terrablender)",
        };
        for (String row : rows) {
            assertEquals(row, r(row));
        }
    }

    @Test
    void addressNextToAModIdInParenthesesIsStillRedacted() {
        assertEquals("[IP_REDACTED] (clumps)", r("203.0.113.9 (clumps)"));
        assertEquals("connect to [IP_REDACTED] (timeout)", r("connect to 203.0.113.9 (timeout)"));
    }

    @Test
    void addressInATableColumnIsStillRedacted() {
        assertEquals("|player |[IP_REDACTED] |online", r("|player |192.168.0.16 |online"));
        assertEquals("|Steve |[IP_REDACTED] |x", r("|Steve |203.0.113.9 |x"));
    }

    @Test
    void realAddressesAreStillRedacted() {
        assertEquals("Client connected from [IP_REDACTED]", r("Client connected from 192.168.0.16"));
        assertEquals("player[/[IP_REDACTED]:5555] logged in", r("player[/10.0.0.7:5555] logged in"));
        assertEquals("Java Version: 21.0.13.1 via [IP_REDACTED]", r("Java Version: 21.0.13.1 via 203.0.113.9"));
        assertEquals("bind [IP_REDACTED]", r("bind 0.0.0.0"));
    }

    /** Opus review 28 Nov: a tab row shaped like the mods list, or a bare "VM"/"java" word, must not keep an address. */
    @Test
    void tabRowsAndBareWordsDoNotKeepAnAddress() {
        assertEquals("steve\t[IP_REDACTED]\tonline", r("steve\t203.0.113.9\tonline"));
        assertEquals("steve\t[IP_REDACTED]\t", r("steve\t203.0.113.9\t"));
        assertEquals("steve\t[IP_REDACTED]\tonline\tadmin", r("steve\t203.0.113.9\tonline\tadmin"));
        assertEquals("VM [IP_REDACTED]", r("VM 10.0.0.5"));
        assertEquals("java [IP_REDACTED]", r("java 10.0.0.5"));
    }
}
