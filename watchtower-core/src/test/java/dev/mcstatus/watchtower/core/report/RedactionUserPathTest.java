package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedactionUserPathTest {

    private static String r(String s) {
        return RedactionRules.standard().redactLine(s, null, RedactionReport.Counter.NONE);
    }

    @Test void windowsBackslash()      { assertEquals("C:\\Users\\[USER]\\server\\x", r("C:\\Users\\alex\\server\\x")); }
    @Test void windowsDoubleBackslash(){ assertEquals("C:\\\\Users\\\\[USER]\\\\x", r("C:\\\\Users\\\\alex\\\\x")); }
    @Test void windowsForwardSlash()   { assertEquals("D:/Users/[USER]/x", r("D:/Users/alex/x")); }
    @Test void linuxHome()             { assertEquals("/home/[USER]/server", r("/home/alex/server")); }
    @Test void macUsers()              { assertEquals("/Users/[USER]/x", r("/Users/alex/x")); }
    @Test void usernameVar()           { assertEquals("USERNAME=[USER]", r("USERNAME=alex")); }
    @Test void userNameProperty()      { assertEquals("user.name=[USER]", r("user.name=alex")); }
    @Test void accessTokenFlag()       { assertEquals("--accessToken [REDACTED] --version x", r("--accessToken abc.def --version x")); }
    @Test void accessTokenEquals()     { assertEquals("java --accessToken=[REDACTED] --version x", r("java --accessToken=abc.def --version x")); }
    @Test void accessTokenQuoted() {
        assertEquals("--accessToken \"[REDACTED]\" -x", r("--accessToken \"abc.def\" -x"));
        assertEquals("[--accessToken, [REDACTED], --version]", r("[--accessToken, abc.def, --version]"));
    }
    @Test void accessTokenFlagWithNoValue() { assertEquals("--accessToken --version 1", r("--accessToken --version 1")); }

    @Test void publicAndBareHomeUntouched() {
        assertEquals("C:\\Users\\Public\\x", r("C:\\Users\\Public\\x"));
        assertEquals("C:\\Users\\Default\\x", r("C:\\Users\\Default\\x"));
        assertEquals("cd /home/", r("cd /home/"));
        assertEquals("C:\\Users\\All Users\\x", r("C:\\Users\\All Users\\x"));
        assertEquals("C:\\Users\\Default User\\x", r("C:\\Users\\Default User\\x"));
        assertEquals("C:\\Users\\defaultuser0\\x", r("C:\\Users\\defaultuser0\\x"));
        assertEquals("/Users/Shared/x", r("/Users/Shared/x"));
    }
    @Test void alreadyRedactedUntouched() {
        assertEquals("/home/[USER]/x", r("/home/[USER]/x"));
        assertEquals("C:\\Users\\[USER]\\x", r("C:\\Users\\[USER]\\x"));
        assertEquals("C:\\Users\\[USER]\\x", r(r("C:\\Users\\alex\\x")));
    }
    @Test void pathWithNoUserPartUntouched() {
        assertEquals("D:\\mc\\server\\logs\\latest.log", r("D:\\mc\\server\\logs\\latest.log"));
        assertEquals("/srv/minecraft/home/world", r("/srv/minecraft/home/world"));
        assertEquals("C:\\Users", r("C:\\Users"));
        assertEquals("/opt/users/alex", r("/opt/users/alex"));
    }
    @Test void caseInsensitiveWindows() {
        assertEquals("c:\\users\\[USER]\\x", r("c:\\users\\alex\\x"));
        assertEquals("C:\\USERS\\[USER]\\x", r("C:\\USERS\\alex\\x"));
        assertEquals("C:\\Users\\public\\x", r("C:\\Users\\public\\x"));
    }
    @Test void nameWithDotsSpacesAndAccents() {
        assertEquals("C:\\Users\\[USER]\\AppData", r("C:\\Users\\john.smith\\AppData"));
        assertEquals("C:\\Users\\[USER]\\AppData", r("C:\\Users\\John Smith\\AppData"));
        assertEquals("/home/[USER]/x", r("/home/jos\u00e9/x"));
    }
    @Test void nameAtEndOfLineOrBeforeText() {
        assertEquals("C:\\Users\\[USER]", r("C:\\Users\\alex"));
        assertEquals("dir=C:\\Users\\[USER] -Xmx4G", r("dir=C:\\Users\\alex -Xmx4G"));
        assertEquals("cd /home/[USER] && ls /tmp/x", r("cd /home/alex && ls /tmp/x"));
    }
    @Test void fileUrl() {
        assertEquals("file:///C:/Users/[USER]/x.jar", r("file:///C:/Users/alex/x.jar"));
        assertEquals("file:/home/[USER]/x.jar", r("file:/home/alex/x.jar"));
    }
    @Test void jvmArgLine() {
        assertEquals("-Djava.io.tmpdir=C:\\Users\\[USER]\\AppData\\Local\\Temp -Dx=/home/[USER]/y",
                r("-Djava.io.tmpdir=C:\\Users\\alex\\AppData\\Local\\Temp -Dx=/home/alex/y"));
    }
    @Test void uncAndWsl() {
        assertEquals("\\\\pc\\c$\\Users\\[USER]\\x", r("\\\\pc\\c$\\Users\\alex\\x"));
        assertEquals("/mnt/c/Users/[USER]/x", r("/mnt/c/Users/alex/x"));
    }
    @Test void twoPathsOnOneLine() {
        assertEquals("C:\\Users\\[USER]\\a -> /home/[USER]/b", r("C:\\Users\\alex\\a -> /home/bo/b"));
    }
    @Test void tickingPlayerNameHiddenInPack() {
        JsonObject dir = JsonParser.parseString("{\"players\":[{\"name\":\"Hana_Sky\"}]}").getAsJsonObject();
        PlayerTokens hide = PlayerTokens.fromDirectory(dir, List.of(), true);
        String out = RedactionRules.standard().redactLine(
                "The server crashed while it was updating the player Hana_Sky.", hide, RedactionReport.Counter.NONE);
        assertFalse(out.contains("Hana_Sky"));
    }
    @Test void userNameThatIsAlsoAPlayerStillGivesUserPath() {
        JsonObject dir = JsonParser.parseString("{\"players\":[{\"name\":\"Hana_Sky\"}]}").getAsJsonObject();
        PlayerTokens hide = PlayerTokens.fromDirectory(dir, List.of(), true);
        String out = RedactionRules.standard().redactLine("/home/Hana_Sky/x Hana_Sky joined", hide, RedactionReport.Counter.NONE);
        assertFalse(out.contains("Hana_Sky"));
        assertTrue(out.startsWith("/home/[USER]/x "));
    }
    @Test void countsUserPath() {
        Map<String, Integer> hits = new HashMap<>();
        RedactionRules.standard().redactLine("/home/alex/a C:\\Users\\bo\\b", null, (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals(2, hits.get(RedactionReport.RULE_USER_PATH));
    }
    @Test void countsAccessTokenAsSecretOnce() {
        Map<String, Integer> hits = new HashMap<>();
        RedactionRules.standard().redactLine("--accessToken abc", null, (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals(1, hits.get(RedactionReport.RULE_SECRET));
        hits.clear();
        RedactionRules.standard().redactLine("java --accessToken=abc", null, (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals(1, hits.get(RedactionReport.RULE_SECRET));
    }
    @Test void untouchedLineCountsNothing() {
        Map<String, Integer> hits = new HashMap<>();
        RedactionRules.standard().redactLine("C:\\Users\\Public\\x /home/", null, (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals(Map.of(), hits);
    }
    @Test void longInputStaysFast() {
        String s = "C:\\Users\\" + "a ".repeat(40000) + "/home/" + "b".repeat(100000);
        long t = System.nanoTime();
        r(s);
        assertTrue((System.nanoTime() - t) < 2_000_000_000L);
    }
    @Test void dUserNameJvmForm() {
        assertEquals("-Duser.name=[USER]", r("-Duser.name=alex"));
        assertEquals("java -Xmx4G -Duser.name=[USER] -Dfile.encoding=UTF-8 -jar x.jar",
                r("java -Xmx4G -Duser.name=alex -Dfile.encoding=UTF-8 -jar x.jar"));
        assertEquals("-Duser.home=C:\\Users\\[USER] -Duser.name=[USER]",
                r("-Duser.home=C:\\Users\\alex -Duser.name=alex"));
    }
    @Test void multiWordNamesInVariables() {
        assertEquals("user.name=[USER]", r("user.name=John Smith"));
        assertEquals("USERNAME=[USER], next", r("USERNAME=John Smith, next"));
        assertEquals("-Duser.name=[USER] -Xmx4G", r("-Duser.name=John Smith -Xmx4G"));
        assertEquals("USERNAME=\"[USER]\";x", r("USERNAME=\"John Smith\";x"));
    }
    @Test void jsonStringPaths() {
        assertEquals("{\"p\":\"C:\\\\Users\\\\[USER]\\\\x\"}", RedactionRules.standard().redactJsonText(
                "{\"p\":\"C:\\\\Users\\\\alex\\\\x\"}", null, RedactionReport.Counter.NONE));
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("p", "C:\\Users\\alex\\x");
        o.addProperty("q", "/home/alex/y");
        com.google.gson.JsonObject out = RedactionRules.standard()
                .redactJson(o, null, RedactionReport.Counter.NONE).getAsJsonObject();
        assertEquals("C:\\Users\\[USER]\\x", out.get("p").getAsString());
        assertEquals("/home/[USER]/y", out.get("q").getAsString());
        assertEquals("{\"p\":\"C:\\\\Users\\\\[USER]\\\\x\",\"q\":\"/home/[USER]/y\"}", out.toString());
    }
    @Test void serviceFoldersStay() {
        for (String n : new String[] {"container", "minecraft", "mc", "steam", "ubuntu", "ec2-user", "opc", "pi", "Container", "MC"}) {
            assertEquals("/home/" + n + "/x", r("/home/" + n + "/x"));
        }
        assertEquals("C:\\Users\\minecraft\\x", r("C:\\Users\\minecraft\\x"));
        assertEquals("/home/[USER]/x", r("/home/hana/x"));
    }
}
