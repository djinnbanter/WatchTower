package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R47 T4b: wizard progress is one file under watchtower/, the same in every storage mode. */
class SetupWizardStoreTest {

    @TempDir
    Path dir;

    private static JsonObject state(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void readsNothingBeforeFirstSave() {
        assertNull(new SetupWizardStore(dir).read());
        assertFalse(Files.exists(dir.resolve("setup-wizard.json")));
    }

    @Test
    void savedStateReadsBackAfterReopen() throws Exception {
        new SetupWizardStore(dir).write(state("{\"completed\":false,\"stepId\":\"options\",\"baselineDays\":14}"));
        JsonObject back = new SetupWizardStore(dir).read();
        assertEquals("options", back.get("stepId").getAsString());
        assertEquals(14, back.get("baselineDays").getAsInt());
        assertTrue(Files.isRegularFile(dir.resolve("setup-wizard.json")));
    }

    @Test
    void unknownStepIdKept() throws Exception {
        SetupWizardStore store = new SetupWizardStore(dir);
        store.write(state("{\"stepId\":\"step-from-a-later-version\",\"extra\":{\"a\":1}}"));
        JsonObject back = store.read();
        assertEquals("step-from-a-later-version", back.get("stepId").getAsString());
        assertEquals(1, back.getAsJsonObject("extra").get("a").getAsInt());
    }

    @Test
    void tooBigRefusedAndOldFileKept() throws Exception {
        SetupWizardStore store = new SetupWizardStore(dir);
        store.write(state("{\"stepId\":\"server\"}"));
        JsonObject big = new JsonObject();
        big.addProperty("note", "x".repeat(SetupWizardStore.MAX_BYTES));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> store.write(big));
        assertTrue(e.getMessage().contains("setup"), e.getMessage());
        assertEquals("server", store.read().get("stepId").getAsString());
    }

    @Test
    void damagedFileIsReportedAndLeftAlone() throws Exception {
        Path file = dir.resolve("setup-wizard.json");
        Files.writeString(file, "{not json");
        SetupWizardStore store = new SetupWizardStore(dir);
        assertNull(store.read());
        assertTrue(store.damaged());
        assertEquals("{not json", Files.readString(file));
        Files.writeString(file, "[1,2]");
        assertTrue(new SetupWizardStore(dir).damaged());
        assertEquals("[1,2]", Files.readString(file));
    }

    @Test
    void missingOrGoodFileIsNotDamaged() throws Exception {
        SetupWizardStore store = new SetupWizardStore(dir);
        assertFalse(store.damaged());
        store.write(state("{\"stepId\":\"server\"}"));
        assertFalse(store.damaged());
    }

    @Test
    void writeKeepsDamagedFileFirst() throws Exception {
        Path file = dir.resolve("setup-wizard.json");
        Files.writeString(file, "{not json");
        SetupWizardStore store = new SetupWizardStore(dir);
        store.write(state("{\"stepId\":\"backups\"}"));
        assertEquals("backups", store.read().get("stepId").getAsString());
        assertFalse(store.damaged());
        try (var kept = Files.list(dir)) {
            var copies = kept.filter(p -> p.getFileName().toString().startsWith("setup-wizard.json.damaged-")).toList();
            assertEquals(1, copies.size());
            assertEquals("{not json", Files.readString(copies.get(0)));
            assertTrue(copies.get(0).getFileName().toString().matches("setup-wizard\\.json\\.damaged-\\d{8}T\\d{6}Z"),
                    copies.get(0).getFileName().toString());
        }
    }

    @Test
    void secondDamagedCopyInSameSecondDoesNotOverwriteFirst() throws Exception {
        Path file = dir.resolve("setup-wizard.json");
        SetupWizardStore store = new SetupWizardStore(dir);
        Files.writeString(file, "first-damage");
        store.write(state("{\"stepId\":\"a\"}"));
        Files.writeString(file, "second-damage");
        store.write(state("{\"stepId\":\"b\"}"));
        try (var kept = Files.list(dir)) {
            var texts = kept.filter(p -> p.getFileName().toString().contains(".damaged-"))
                    .map(p -> {
                        try {
                            return Files.readString(p);
                        } catch (java.io.IOException e) {
                            throw new RuntimeException(e);
                        }
                    }).sorted().toList();
            assertEquals(java.util.List.of("first-damage", "second-damage"), texts);
        }
    }

    @Test
    void clearKeepsDamagedFileToo() throws Exception {
        Files.writeString(dir.resolve("setup-wizard.json"), "oops");
        new SetupWizardStore(dir).clear();
        assertFalse(Files.exists(dir.resolve("setup-wizard.json")));
        try (var kept = Files.list(dir)) {
            assertEquals(1, kept.filter(p -> p.getFileName().toString().contains(".damaged-")).count());
        }
    }

    @Test
    void clearRemovesFile() throws Exception {
        SetupWizardStore store = new SetupWizardStore(dir);
        store.write(state("{\"completed\":true}"));
        store.clear();
        assertNull(store.read());
        store.clear();
    }
}
