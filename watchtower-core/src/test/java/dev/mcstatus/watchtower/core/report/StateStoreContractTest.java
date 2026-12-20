package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.TestFolderFault;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules every {@link StateStore} adapter must keep. Each test runs once per adapter. */
class StateStoreContractTest {

    record Adapter(String name, StateStore store, Path statePath, java.util.concurrent.Callable<StateStore> reopen) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    private static final List<SqliteStoreFixture> FIXTURES = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() throws Exception {
        synchronized (FIXTURES) {
            for (SqliteStoreFixture fixture : FIXTURES) {
                fixture.close();
            }
            FIXTURES.clear();
        }
        synchronized (TEMP_DIRS) {
            for (Path dir : TEMP_DIRS) {
                if (!Files.exists(dir)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best effort on Windows.
                        }
                    });
                } catch (IOException ignored) {
                    // Best effort.
                }
            }
            TEMP_DIRS.clear();
        }
    }

    /** Each call builds both adapters on fresh state, so no test shares anything with another. */
    static Stream<Adapter> adapters() throws Exception {
        Path dir = Files.createTempDirectory("state-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Path statePath = dir.resolve(WatchtowerFiles.STATE_FILENAME);
        Adapter json = new Adapter("json", new JsonStateStore(statePath), statePath, () -> new JsonStateStore(statePath));
        StateStore memoryStore = new InMemoryStateStore();
        Adapter memory = new Adapter("in-memory", memoryStore, statePath, () -> memoryStore);
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        synchronized (FIXTURES) {
            FIXTURES.add(fixture);
        }
        Adapter sqlite = new Adapter("sqlite", SqliteStateStore.open(fixture.writer()), statePath,
                () -> SqliteStateStore.open(fixture.writer()));
        return Stream.of(json, memory, sqlite);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void rulebookSwitchSurvivesReopen(Adapter a) throws IOException {
        String id = "crash.create.contraption-null-axis";
        JsonObject doc = new JsonObject();
        doc.add("rulebook_switches", new Switches(java.util.Map.of(id, false)).toJson());
        a.store().write(doc);
        a.store().flush();
        // json and sqlite open a fresh store over the same file or database; memory has nothing to reopen
        StateStore reopened;
        try {
            reopened = a.reopen().call();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
        Switches back = Switches.fromJson(reopened.read().getAsJsonObject("rulebook_switches"));
        assertTrue(back.isOff(id));
        assertFalse(back.isOff("crash.other.rule"));
    }

    private static List<String> keys(JsonObject o) {
        return new ArrayList<>(o.keySet());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void missingStoreReadsEmpty(Adapter a) throws IOException {
        assertEquals(new JsonObject(), a.store().read());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void keyOrderAndANumberRoundTrip(Adapter a) throws IOException {
        JsonObject written = new JsonObject();
        written.addProperty("ops_cache_seq", 4);
        written.add("acknowledged_crashes", new JsonObject());
        a.store().write(written);
        JsonObject read = a.store().read();
        assertEquals(List.of("ops_cache_seq", "acknowledged_crashes"), keys(read));
        assertEquals(4, read.get("ops_cache_seq").getAsInt());
        assertTrue(read.get("acknowledged_crashes").isJsonObject());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void nullMemberMatchesStateFile(Adapter a) throws IOException {
        JsonObject written = new JsonObject();
        written.add("nullable", JsonNull.INSTANCE);
        written.addProperty("keep", 1);
        a.store().write(written);
        JsonObject read = a.store().read();

        Path refPath = a.statePath().resolveSibling("state-file-null-ref.json");
        StateFile.write(refPath, written);
        JsonObject viaFile = StateFile.load(refPath);

        assertEquals(viaFile.has("nullable"), read.has("nullable"));
        assertEquals(viaFile, read);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void failedWriteLeavesThePreviousDocument(Adapter a) throws IOException {
        JsonObject first = new JsonObject();
        first.addProperty("ops_cache_seq", 1);
        a.store().write(first);

        if ("json".equals(a.name())) {
            byte[] before = Files.readAllBytes(a.statePath());
            JsonObject second = new JsonObject();
            second.addProperty("ops_cache_seq", 99);
            try (TestFolderFault fault = TestFolderFault.denyNewFiles(a.statePath().getParent())) {
                assertThrows(IOException.class, () -> a.store().write(second));
            }
            assertEquals(new String(before, StandardCharsets.UTF_8),
                    Files.readString(a.statePath(), StandardCharsets.UTF_8));
        } else {
            JsonObject second = new JsonObject();
            second.addProperty("ops_cache_seq", 99);
            a.store().write(second);
            assertEquals(99, a.store().read().get("ops_cache_seq").getAsInt());
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void writeWhileCallerHoldsThePathLock(Adapter a) throws IOException {
        Assumptions.assumeTrue("json".equals(a.name()));

        JsonObject state = new JsonObject();
        state.addProperty("label", "watch");
        state.addProperty("n", 3);
        JsonObject nested = new JsonObject();
        nested.addProperty("k", "v");
        state.add("nested", nested);

        synchronized (WatchtowerPathLocks.lockFor(a.statePath())) {
            a.store().write(state);
            String expected = state.toString() + System.lineSeparator();
            assertEquals(expected, Files.readString(a.statePath(), StandardCharsets.UTF_8));
        }
    }
}
