package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

/** The boot note about conf entries that still hold old issue ids tests the regex the way the ledger does. */
class ConfMovedIdsBootLogTest {

    @TempDir
    Path server;

    private static Logger capture(List<String> infos) {
        return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] {Logger.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("info") && args != null && args.length > 0) {
                        infos.add(String.valueOf(args[0]) + (args.length > 1 ? " " + args[1] : ""));
                    }
                    return null;
                });
    }

    @Test
    void aLowercaseRegexStillNamesTheKeyBecauseTheLedgerIgnoresCase() throws Exception {
        ImportBootKit.conf(server, "ISSUE_SUPPRESSION_REGEX=^disk_high$\n");
        Path cache = WatchtowerFiles.opsCache(server);
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, "{\"issues_live\":[{\"id\":\"issue.disk.high\","
                + "\"key\":\"issue.disk.high\",\"severity\":\"warning\",\"message\":\"m\",\"legacy_key\":\"DISK_HIGH\"}]}");
        List<String> infos = new ArrayList<>();

        WatchtowerStorage.logConfMovedIds(server, capture(infos));

        assertEquals(1, infos.size(), infos.toString());
        assertTrue(infos.get(0).contains("ISSUE_SUPPRESSION_REGEX"), infos.get(0));
    }
}
