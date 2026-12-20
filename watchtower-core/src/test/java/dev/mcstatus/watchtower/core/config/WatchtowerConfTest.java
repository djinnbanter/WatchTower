package dev.mcstatus.watchtower.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchtowerConfTest {

    private static final ConfKey ANY_BOOL = new ConfKey(
            "SOME_SWITCH", ConfKey.Type.BOOL, "true", null, null, false, false, "A test switch.", null);
    private static final ConfKey OFF_BOOL = new ConfKey(
            "OTHER_SWITCH", ConfKey.Type.BOOL, "false", null, null, false, false, "A test switch.", null);

    @Test
    void lastLineWins() {
        WatchtowerConf c = WatchtowerConf.parse("MARK=a\nMARK=b\n");
        assertEquals("b", c.present().get("MARK"));
    }

    @Test
    void firstWinsReaderNowLastWins() {
        // IntelligencePackUpdate.readUrl returned the first INTEL_PACK_URL line. The shared parser takes the last.
        WatchtowerConf c = WatchtowerConf.parse("INTEL_PACK_URL=http://a\nINTEL_PACK_URL=http://b\n");
        assertEquals("http://b", c.string(ConfKeys.INTEL_PACK_URL));
    }

    @Test
    void indentedKey() {
        WatchtowerConf c = WatchtowerConf.parse("   \tMARK=a\n");
        assertEquals("a", c.present().get("MARK"));
    }

    @Test
    void spacesAroundEquals() {
        WatchtowerConf c = WatchtowerConf.parse("LOOKBACK_HOURS = 12\nMARK\t=\tx\n");
        assertEquals("12", c.present().get("LOOKBACK_HOURS"));
        assertEquals("x", c.present().get("MARK"));
    }

    @Test
    void hashInsideValueKept() {
        WatchtowerConf c = WatchtowerConf.parse("MARK=a#b\n");
        assertEquals("a#b", c.present().get("MARK"));
    }

    @Test
    void commentLineSkipped() {
        WatchtowerConf c = WatchtowerConf.parse("# MARK=a\n   # MARK=b\nOTHER=1\n");
        assertFalse(c.present().containsKey("MARK"));
        assertEquals("1", c.present().get("OTHER"));
        assertTrue(c.ignoredLines().isEmpty(), "comments and blank lines are not 'ignored lines'");
    }

    @Test
    void quotesStripped() {
        WatchtowerConf c = WatchtowerConf.parse("A=\"x\"\nB='x'\nC=\"x'\nD=\"\nE=\"a b\"\n");
        assertEquals("x", c.present().get("A"));
        assertEquals("x", c.present().get("B"));
        assertEquals("\"x'", c.present().get("C"), "mismatched quotes stay");
        assertEquals("\"", c.present().get("D"), "a lone quote stays");
        assertEquals("a b", c.present().get("E"));
    }

    @Test
    void equalsInsideValue() {
        WatchtowerConf c = WatchtowerConf.parse("JAVA_PATTERN=a=b=c\n");
        assertEquals("a=b=c", c.present().get("JAVA_PATTERN"));
    }

    @Test
    void bomAndCrlf() {
        WatchtowerConf c = WatchtowerConf.parse("\uFEFFLOOKBACK_HOURS=12\r\nMARK=a\r\n\r\nLAST=z");
        assertEquals("12", c.present().get("LOOKBACK_HOURS"));
        assertEquals("a", c.present().get("MARK"));
        assertEquals("z", c.present().get("LAST"));
        assertEquals(3, c.present().size());
    }

    @Test
    void badLineInIgnored() {
        WatchtowerConf c = WatchtowerConf.parse("MARK=a\nthis is not a setting\nB=2\n");
        assertEquals(List.of("this is not a setting"), c.ignoredLines());
        assertEquals(2, c.present().size());
    }

    @Test
    void lowercaseKeyIgnored() {
        WatchtowerConf c = WatchtowerConf.parse("mark=a\nMark=b\n");
        assertTrue(c.present().isEmpty());
        assertEquals(List.of("mark=a", "Mark=b"), c.ignoredLines());
    }

    @Test
    void leadingUnderscoreKeyDropped() {
        // Old readMap accepted _FOO. The shared pattern needs a letter first.
        WatchtowerConf c = WatchtowerConf.parse("_FOO=1\nFOO_BAR=2\n");
        assertFalse(c.present().containsKey("_FOO"));
        assertEquals("2", c.present().get("FOO_BAR"));
        assertEquals(List.of("_FOO=1"), c.ignoredLines());
    }

    @Test
    void integerClampedAndBadIsDefault() {
        // LOOKBACK_HOURS is clamped 1..720 on read today.
        assertEquals(720, WatchtowerConf.parse("LOOKBACK_HOURS=5000\n").integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(1, WatchtowerConf.parse("LOOKBACK_HOURS=-4\n").integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(12, WatchtowerConf.parse("LOOKBACK_HOURS= 12 \n").integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(24, WatchtowerConf.parse("LOOKBACK_HOURS=abc\n").integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(24, WatchtowerConf.parse("LOOKBACK_HOURS=\n").integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(24, WatchtowerConf.empty().integer(ConfKeys.LOOKBACK_HOURS));
        assertEquals(24, WatchtowerConf.parse("LOOKBACK_HOURS=99999999999\n").integer(ConfKeys.LOOKBACK_HOURS),
                "an int overflow is a bad number, so the default");
    }

    @Test
    void keysClampedOnlyOnSaveReadAsWritten() {
        // OPS_POLL_SEC has a 15..3600 range on the settings save only. A hand-edited 5 reads as 5.
        assertEquals(5, WatchtowerConf.parse("OPS_POLL_SEC=5\n").integer(ConfKeys.OPS_POLL_SEC));
        assertEquals(99999, WatchtowerConf.parse("OPS_POLL_SEC=99999\n").integer(ConfKeys.OPS_POLL_SEC));
        assertEquals(0.5, WatchtowerConf.parse("TPS_WARN=0.5\n").decimal(ConfKeys.TPS_WARN));
    }

    @Test
    void decimalReadsAndFallsBack() {
        assertEquals(18.25, WatchtowerConf.parse("TPS_WARN=18.25\n").decimal(ConfKeys.TPS_WARN));
        assertEquals(18.0, WatchtowerConf.parse("TPS_WARN=fast\n").decimal(ConfKeys.TPS_WARN));
        assertEquals(18.0, WatchtowerConf.empty().decimal(ConfKeys.TPS_WARN));
    }

    @Test
    void boolWords() {
        // Deviates from spec 3.1 on purpose: an unknown word reads false, as every reader does today.
        for (String yes : new String[]{"1", "true", "TRUE", "Yes", "yes"}) {
            assertTrue(WatchtowerConf.parse("OTHER_SWITCH=" + yes + "\n").bool(OFF_BOOL), yes);
        }
        for (String no : new String[]{"0", "false", "no", "maybe", "on", "enabled", "y", "2"}) {
            assertFalse(WatchtowerConf.parse("SOME_SWITCH=" + no + "\n").bool(ANY_BOOL), no);
        }
        assertTrue(WatchtowerConf.parse("SOME_SWITCH=\n").bool(ANY_BOOL), "blank is the default");
        assertTrue(WatchtowerConf.empty().bool(ANY_BOOL), "absent is the default");
        assertFalse(WatchtowerConf.empty().bool(OFF_BOOL));
    }

    @Test
    void stringReturnsFileValueOrDefault() {
        assertEquals("watchtower/backup-heartbeat.json",
                WatchtowerConf.empty().string(ConfKeys.BACKUP_EXTERNAL_MARKER));
        assertEquals("", WatchtowerConf.parse("BACKUP_EXTERNAL_MARKER=\n").string(ConfKeys.BACKUP_EXTERNAL_MARKER),
                "present but blank stays blank");
        assertEquals("x/y.json", WatchtowerConf.parse("BACKUP_EXTERNAL_MARKER=x/y.json\n")
                .string(ConfKeys.BACKUP_EXTERNAL_MARKER));
    }

    @Test
    void rawAndSource() {
        WatchtowerConf c = WatchtowerConf.parse("MARK=a\nBLANK=\n");
        assertEquals(Optional.of("a"), c.raw("MARK"));
        assertEquals(Optional.of(""), c.raw("BLANK"));
        assertEquals(Optional.empty(), c.raw("NOPE"));
        assertEquals(ConfSource.FILE, c.source("MARK"));
        assertEquals(ConfSource.FILE, c.source("BLANK"));
        assertEquals(ConfSource.DEFAULT, c.source("NOPE"));
    }

    @Test
    void presentIsUnmodifiable() {
        WatchtowerConf c = WatchtowerConf.parse("MARK=a\n");
        assertThrows(UnsupportedOperationException.class, () -> c.present().put("X", "y"));
        assertThrows(UnsupportedOperationException.class, () -> c.ignoredLines().add("z"));
    }

    @Test
    void missingFileIsEmpty(@TempDir Path dir) throws IOException {
        WatchtowerConf c = WatchtowerConf.read(dir.resolve("nope.conf"));
        assertTrue(c.present().isEmpty());
        assertTrue(c.ignoredLines().isEmpty());
        assertTrue(WatchtowerConf.empty().present().isEmpty());
    }

    @Test
    void readsFileFromDisk(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("watchtower.conf");
        Files.writeString(f, "LOOKBACK_HOURS=36\r\n", StandardCharsets.UTF_8);
        assertEquals(36, WatchtowerConf.read(f).integer(ConfKeys.LOOKBACK_HOURS));
    }

    @Test
    void badUtf8ReadsWithReplacementAndNeverThrows(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("watchtower.conf");
        byte[] head = "GOOD=1\nBAD=".getBytes(StandardCharsets.UTF_8);
        byte[] tail = "\nAFTER=2\n".getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[head.length + 2 + tail.length];
        System.arraycopy(head, 0, all, 0, head.length);
        all[head.length] = (byte) 0xC3;
        all[head.length + 1] = (byte) 0x28;
        System.arraycopy(tail, 0, all, head.length + 2, tail.length);
        Files.write(f, all);
        WatchtowerConf c = assertDoesNotThrow(() -> WatchtowerConf.read(f));
        assertEquals("1", c.present().get("GOOD"));
        assertEquals("2", c.present().get("AFTER"));
        assertTrue(c.present().get("BAD").contains("\uFFFD"), "a broken byte becomes a replacement character");
    }

    @Test
    void listSplitsOutsideQuotes() {
        WatchtowerConf c = WatchtowerConf.parse("BACKUP_DIRS=\"D:\\backups, old\",E:\\b\n");
        assertEquals(List.of("D:\\backups, old", "E:\\b"), c.list(ConfKeys.BACKUP_DIRS));
    }

    @Test
    void listFromTodayUnchanged() {
        assertEquals(List.of("D:\\a", "E:\\b", "/mnt/c"),
                WatchtowerConf.parse("BACKUP_DIRS=D:\\a, E:\\b ,, /mnt/c ,\n").list(ConfKeys.BACKUP_DIRS));
        assertEquals(List.of(), WatchtowerConf.parse("BACKUP_DIRS=\n").list(ConfKeys.BACKUP_DIRS));
        assertEquals(List.of(), WatchtowerConf.empty().list(ConfKeys.BACKUP_DIRS));
        assertEquals(List.of("logs/stderr.log", "logs/stderr_stream.log"),
                WatchtowerConf.empty().list(ConfKeys.FORENSICS_STDERR_PATHS), "default list");
    }

    @Test
    void listOfOneQuotedItemKeepsItsComma() {
        // The whole value is wrapped in quotes, so present() strips them, but list() still sees one item.
        WatchtowerConf c = WatchtowerConf.parse("BACKUP_DIRS=\"D:\\a, b\"\n");
        assertEquals("D:\\a, b", c.present().get("BACKUP_DIRS"));
        assertEquals(List.of("D:\\a, b"), c.list(ConfKeys.BACKUP_DIRS));
    }

    @Test
    void listWriterQuotesItemsWithCommasAndRoundTrips() {
        List<String> items = List.of("D:\\a, b", "E:\\c", "/mnt/d");
        String joined = ConfList.join(items);
        assertEquals("\"D:\\a, b\",E:\\c,/mnt/d", joined);
        assertEquals(items, WatchtowerConf.parse("BACKUP_DIRS=" + joined + "\n").list(ConfKeys.BACKUP_DIRS));
        assertEquals("D:\\a", ConfList.join(List.of(" D:\\a ", "", "  ")));
        assertEquals("", ConfList.join(List.of()));
        assertEquals(List.of("\"D:\\a, b\""), List.of(ConfList.join(List.of("D:\\a, b"))));
        assertEquals(List.of("D:\\a, b"),
                WatchtowerConf.parse("BACKUP_DIRS=" + ConfList.join(List.of("D:\\a, b")) + "\n")
                        .list(ConfKeys.BACKUP_DIRS));
    }

    @Test
    void listWriterRefusesAQuoteInsideAnItem() {
        assertThrows(IllegalArgumentException.class, () -> ConfList.join(List.of("a\"b")));
    }

    @Test
    void listSplitEdgeCases() {
        assertEquals(List.of("a", "b"), ConfList.split("\"a\",\"b\""));
        assertEquals(List.of("\"abc,def"), ConfList.split("\"abc,def"), "an unclosed quote keeps the rest as one item");
        assertEquals(List.of(), ConfList.split("\"\" , ,"));
        assertEquals(List.of(), ConfList.split(null));
    }

    @Test
    void quotesInsideAValueStayAsWritten() {
        WatchtowerConf c = WatchtowerConf.parse(
                "A=\"x\" \"y\"\nB=say \"hi\"\nC='a'b'\nD=\"a'b\"\nE=x\"\nF=\"\"\n");
        assertEquals("\"x\" \"y\"", c.present().get("A"), "two quoted pieces are not one quoted value");
        assertEquals("say \"hi\"", c.present().get("B"));
        assertEquals("'a'b'", c.present().get("C"));
        assertEquals("a'b", c.present().get("D"), "the other quote kind inside is plain text");
        assertEquals("x\"", c.present().get("E"));
        assertEquals("", c.present().get("F"), "an empty quoted value is empty");
    }

    @Test
    void wrongTypeAccessorThrowsAndNamesTheKey() {
        WatchtowerConf c = WatchtowerConf.empty();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> c.integer(ConfKeys.STORAGE_ENGINE));
        assertTrue(e.getMessage().contains("STORAGE_ENGINE"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> c.integer(ConfKeys.TPS_WARN));
        assertTrue(e.getMessage().contains("TPS_WARN"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> c.decimal(ConfKeys.LOOKBACK_HOURS));
        assertTrue(e.getMessage().contains("LOOKBACK_HOURS"), e.getMessage());
    }

    @Test
    void decimalTreatsNanAndInfinityAsBad() {
        assertEquals(18.0, WatchtowerConf.parse("TPS_WARN=NaN\n").decimal(ConfKeys.TPS_WARN));
        assertEquals(18.0, WatchtowerConf.parse("TPS_WARN=Infinity\n").decimal(ConfKeys.TPS_WARN));
        assertEquals(18.0, WatchtowerConf.parse("TPS_WARN=-Infinity\n").decimal(ConfKeys.TPS_WARN));
        assertEquals(18.25, WatchtowerConf.parse("TPS_WARN=18.25\n").decimal(ConfKeys.TPS_WARN));
    }

    @Test
    void decimalClampsOnlyWhenTheKeyClampsOnRead() {
        ConfKey clamped = new ConfKey("RATIO", ConfKey.Type.DOUBLE, "2.5", 1.0, 10.0, true, false, "A test ratio.", null);
        assertEquals(10.0, WatchtowerConf.parse("RATIO=50\n").decimal(clamped));
        assertEquals(1.0, WatchtowerConf.parse("RATIO=-3.5\n").decimal(clamped));
        assertEquals(7.5, WatchtowerConf.parse("RATIO=7.5\n").decimal(clamped));
        assertEquals(2.5, WatchtowerConf.parse("RATIO=abc\n").decimal(clamped));
        assertEquals(2.5, WatchtowerConf.empty().decimal(clamped));
        assertEquals(50.0, WatchtowerConf.parse("MSPT_WARN=50\n").decimal(ConfKeys.MSPT_WARN));
        assertEquals(900.0, WatchtowerConf.parse("MSPT_WARN=900\n").decimal(ConfKeys.MSPT_WARN),
                "a save-only range is not applied on read");
    }

    @Test
    void loneCarriageReturnEndsALine() {
        WatchtowerConf c = WatchtowerConf.parse("A=1\rB=2\r# note\rC=3");
        assertEquals("1", c.present().get("A"));
        assertEquals("2", c.present().get("B"));
        assertEquals("3", c.present().get("C"));
        assertEquals(3, c.present().size());
    }

    @Test
    void listOfAllQuotedItemsReadsThroughList() {
        WatchtowerConf c = WatchtowerConf.parse("BACKUP_DIRS=\"a\",\"b\"\n");
        assertEquals(List.of("a", "b"), c.list(ConfKeys.BACKUP_DIRS));
        assertEquals("\"a\",\"b\"", c.present().get("BACKUP_DIRS"), "present() leaves the inner quotes alone");
        assertEquals(List.of("D:\\x, y", "z"),
                WatchtowerConf.parse("BACKUP_DIRS=\"D:\\x, y\",\"z\"\n").list(ConfKeys.BACKUP_DIRS));
    }
}
