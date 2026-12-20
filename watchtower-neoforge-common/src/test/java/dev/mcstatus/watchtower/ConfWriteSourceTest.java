package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** No main class may build a conf line by concatenation next to a conf write; only the writer does that. */
class ConfWriteSourceTest {

    private static final Pattern CONCAT_EQ = Pattern.compile("\\+\\s*\"=\"\\s*\\+");
    private static final Pattern WRITE =
            Pattern.compile("Files\\.write|Files\\.writeString|writeAtomic|newBufferedWriter");

    @Test
    void noConfLineBuiltOutsideWriter() throws IOException {
        List<String> bad = new ArrayList<>();
        int scanned = 0;
        for (Path root : List.of(Path.of("src/main/java"), Path.of("../mods/neoforge-1.21/src/main/java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(p -> p.toString().endsWith(".java")).toList();
            }
            for (Path file : files) {
                if (file.getFileName().toString().equals("WatchtowerConfWriter.java")) {
                    continue;
                }
                scanned++;
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (!CONCAT_EQ.matcher(lines.get(i)).find()) {
                        continue;
                    }
                    for (int j = Math.max(0, i - 3); j <= Math.min(lines.size() - 1, i + 3); j++) {
                        String near = lines.get(j);
                        if (WRITE.matcher(near).find() && near.toLowerCase().contains("conf")) {
                            bad.add(file + ":" + (i + 1));
                            break;
                        }
                    }
                }
            }
        }
        assertTrue(scanned > 50, "source scan found too few files: " + scanned);
        assertTrue(bad.isEmpty(), "conf line built outside WatchtowerConfWriter: " + bad);
    }

    private static final Pattern STORE_ONLY_CALL = Pattern.compile("\\bWatchtowerConfWriter\\s*\\.\\s*(writeAtomic|upsertKey)\\s*\\(");
    private static final Pattern FILE_WRITE_OF_CONF = Pattern.compile(
            "Files\\.(write|writeString|newBufferedWriter)\\([^;]*\\b(conf|confFile|confPath)\\b");

    /** Rule 2 of R41: only the store (and the writer it uses) writes watchtower.conf. */
    @Test
    void onlyTheStoreWritesTheConf() throws IOException {
        List<String> bad = new ArrayList<>();
        int scanned = 0;
        for (Path root : List.of(Path.of("../watchtower-core/src/main/java"), Path.of("src/main/java"),
                Path.of("../watchtower-cli/src/main/java"), Path.of("../mods/neoforge-1.21/src/main/java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(p -> p.toString().endsWith(".java")).toList();
            }
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.equals("WatchtowerConfStore.java") || name.equals("WatchtowerConfWriter.java")) {
                    continue;
                }
                scanned++;
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    String t = line.stripLeading();
                    if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) {
                        continue;
                    }
                    if (STORE_ONLY_CALL.matcher(line).find() || FILE_WRITE_OF_CONF.matcher(line).find()) {
                        bad.add(name + ":" + (i + 1));
                    }
                }
            }
        }
        assertTrue(scanned > 100, "source scan found too few files: " + scanned);
        assertTrue(bad.isEmpty(), "conf written outside WatchtowerConfStore (" + bad.size() + "): " + bad);
    }

    @Test
    void everyDashboardRouteThatSavesAConfValueAnswersTheLineBreakSentence() throws IOException {
        List<Path> files = new ArrayList<>();
        files.add(sourceFile("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java"));
        Path routes = sourceFile("src/main/java/dev/mcstatus/watchtower/http/routes");
        try (var stream = Files.list(routes)) {
            stream.filter(path -> path.getFileName().toString().endsWith(".java")).forEach(files::add);
        }
        List<String> bad = new ArrayList<>();
        int methods = 0;
        for (Path file : files) {
            String src = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            Matcher m = Pattern.compile("\n    (?:private|public|protected|static)[^\n;=]*\\(").matcher(src);
            List<Integer> starts = new ArrayList<>();
            while (m.find()) {
                starts.add(m.start());
            }
            starts.add(src.length());
            methods += Math.max(0, starts.size() - 1);
            for (int i = 0; i + 1 < starts.size(); i++) {
                String body = src.substring(starts.get(i), starts.get(i + 1));
                boolean saves = savesConf(body, storeNames(src));
                boolean ownsResponse = body.contains("HttpExchange") || body.contains("sendJson(");
                if (saves && ownsResponse && !body.contains("LINE_BREAK_REFUSAL")) {
                    bad.add(file.getFileName() + " " + body.strip().lines().findFirst().orElse("?"));
                }
            }
        }
        assertTrue(methods > 100, "method scan found too few methods: " + methods);
        assertTrue(bad.isEmpty(), "route saves a conf value without the 400 sentence: " + bad);
        Path settingsFile = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        if (!Files.isRegularFile(settingsFile)) {
            settingsFile = Path.of("watchtower-neoforge-common").resolve(settingsFile);
        }
        String settingsSrc = Files.readString(settingsFile, StandardCharsets.UTF_8).replace("\r\n", "\n");
        int settings = settingsSrc.indexOf("void handleSettings(");
        assertTrue(settings >= 0, "handleSettings not found");
        int end = settingsSrc.indexOf("\n    }\n", settings);
        assertTrue(settingsSrc.substring(settings, end).contains("LINE_BREAK_REFUSAL"),
                "handleSettings must answer the line break refusal; it calls applySettingsToConf");
    }

    private static final Pattern STORE_DECLARATION = Pattern.compile("\\bWatchtowerConfStore\\s+(\\w+)\\s*[=;,)]");

    /** Names of locals, parameters and fields declared as WatchtowerConfStore in this source. */
    static java.util.Set<String> storeNames(String src) {
        java.util.Set<String> names = new java.util.HashSet<>();
        Matcher m = STORE_DECLARATION.matcher(src);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /** True when a method body saves a conf value, through the writer, the external-config apply or any conf store variable. */
    static boolean savesConf(String body, java.util.Set<String> storeNames) {
        if (body.contains("WatchtowerConfWriter.upsertKey(")
                || body.contains("WatchtowerConfWriter.upsertLine(")
                || body.contains("BackupExternalConfigService.apply(")
                || body.contains("WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).write(")
                || body.contains("WatchtowerConfStore.forConfFile(conf).update(")) {
            return true;
        }
        for (String name : storeNames) {
            if (body.contains(name + ".write(") || body.contains(name + ".update(")) {
                return true;
            }
        }
        return false;
    }

    /** Red on paper: a conf store under any name is flagged; a wizard store is not. */
    @Test
    void scannerFlagsAConfStoreWhateverItIsCalled() {
        String flagged = "    private void handleX(HttpExchange ex) {\n"
                + "        WatchtowerConfStore confStore = WatchtowerConfStore.forServerDir(dir);\n"
                + "        confStore.write(values);\n    }\n";
        assertTrue(savesConf(flagged, storeNames(flagged)), "confStore.write must be flagged");
        String param = "    private void handleY(HttpExchange ex, WatchtowerConfStore cfg) {\n"
                + "        cfg.update(v);\n    }\n";
        assertTrue(savesConf(param, storeNames(param)), "a conf store parameter must be flagged");
        String wizard = "    private void handleZ(HttpExchange ex) {\n"
                + "        SetupWizardStore wizardStore = null;\n"
                + "        wizardStore.write(x);\n    }\n";
        assertTrue(!savesConf(wizard, storeNames(wizard)), "a wizard store must not be flagged");
    }

    private static Path sourceFile(String relative) {
        Path path = Path.of(relative);
        if (Files.exists(path)) {
            return path;
        }
        return Path.of("watchtower-neoforge-common").resolve(relative);
    }
}
