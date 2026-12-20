package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The failure paths that put the engine key back in watchtower.conf must write it the way every other conf save
 * does: atomically, through {@link WatchtowerConfStore}. A plain write can leave a half-written conf.
 */
class WatchtowerStorageSourceTest {

    private static String source(String file) throws IOException {
        return Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/" + file), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    /** The text of the method whose signature contains {@code signature}, braces matched. */
    private static String body(String src, String signature) {
        int at = src.indexOf(signature);
        assertTrue(at >= 0, "method not found: " + signature);
        int open = src.indexOf('{', src.indexOf(')', at));
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return src.substring(at, i + 1);
            }
        }
        throw new AssertionError("unbalanced braces after " + signature);
    }

    /** The code without {@code //} and block comments, so a name in a comment does not count. */
    static String stripComments(String code) {
        return code.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    private static final String[] BANNED = {"Files.write(", "Files.writeString(", "Files.newBufferedWriter(",
        "Files.newOutputStream(", "FileWriter", "FileOutputStream"};

    private static void assertAtomicConfWrite(String name, String body) {
        String code = stripComments(body);
        for (String banned : BANNED) {
            assertFalse(code.contains(banned), name + " writes the conf with " + banned);
        }
        assertTrue(code.contains("WatchtowerConfStore") && code.contains(".write("),
                name + " must write the conf through WatchtowerConfStore.write");
    }

    @Test
    void commentsDoNotCountAsTheAtomicWrite() {
        String sneaky = "void f() { // WatchtowerConfWriter.writeAtomic(x)\n Files.newBufferedWriter(p); /* writeAtomic */ }";
        assertFalse(stripComments(sneaky).contains(".write("));
        assertTrue(stripComments(sneaky).contains("Files.newBufferedWriter("));
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> assertAtomicConfWrite("sneaky", sneaky));
    }

    @Test
    void failPathsUseAtomicConfWrite() throws IOException {
        String storage = source("WatchtowerStorage.java");
        assertAtomicConfWrite("failExport", body(storage, "static void failExport("));
        assertAtomicConfWrite("failImport", body(storage, "static void failImport("));
        // StorageRecovery's JSON action has the same engine-key write (ledger ruling)
        assertAtomicConfWrite("StorageRecovery.apply", body(source("StorageRecovery.java"), "static Outcome apply("));
    }
}
