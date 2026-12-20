package dev.mcstatus.watchtower.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CliTableTest {
    @Test
    void padsEachColumnToWidestCellWithRule() {
        List<String> out = CliTable.render("  ", List.of("MOD", "FROM", "TO"), List.of(
                List.of("a", "1.0", "2.0"),
                List.of("longer_mod", "1.21.1-3.8.2", "1.21.1-3.9.6")));
        assertEquals(List.of(
                "  MOD         FROM          TO",
                "  ----------  ------------  ------------",
                "  a           1.0           2.0",
                "  longer_mod  1.21.1-3.8.2  1.21.1-3.9.6"), out);
    }

    @Test
    void longJarNamesStayAlignedAndBlankCellsShowDash() {
        String longJar = "x".repeat(70) + ".jar";
        List<String> out = CliTable.render("", List.of("MOD", "REMOVED", "PUT BACK"), List.of(
                List.of("m", longJar, "m-1.0.jar"),
                java.util.Arrays.asList("n", null, "n-1.0.jar")));
        int second = out.get(0).indexOf("PUT BACK");
        assertEquals(second, out.get(2).indexOf("m-1.0.jar"));
        assertEquals(second, out.get(3).indexOf("n-1.0.jar"));
        assertEquals("n    -" + " ".repeat(longJar.length() - 1) + "  n-1.0.jar", out.get(3));
    }
}
