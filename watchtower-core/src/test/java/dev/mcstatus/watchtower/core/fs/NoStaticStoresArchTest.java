package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 (plan Task 2, ruling D1): the seven path-keyed store registries are thin delegates of
 * {@code StorageHandles}. Two checks:
 * <ol>
 *   <li>No main file outside the seven registries holds a static map from a path or string to a store. A new
 *       registry would bring back the second source of truth the handle replaces.</li>
 *   <li>Main code that still calls a registry (lookup, bind or unbind) is on an allowlist, one reason each.
 *       The list is permanent, one reason per line. A line that no longer matches
 *       anything fails, so it cannot go stale.</li>
 * </ol>
 * Only the engine and handle parts of {@code WatchtowerStorage} move (D2); its static store fields are not maps
 * and are not matched here.
 */
class NoStaticStoresArchTest {

    private static final String STORE_TYPE =
            "(?:Ops|State|Audit|Incident|Report|Snapshot|Metrics)Store|RollupSource";

    /** A static field that is a map whose value type is a store: the shape of every registry's BOUND map. */
    static final Pattern STATIC_STORE_MAP = Pattern.compile(
            "\\bstatic\\b[^;=()]*\\b\\w*Map\\s*<\\s*(?:String|Path)\\s*,\\s*(?:" + STORE_TYPE + ")\\s*>");

    /** A call into one of the seven registries. */
    static final Pattern REGISTRY_CALL = Pattern.compile(
            "\\b(?:(?:Ops|State|Audit|Incident|Report|Snapshot)Stores\\s*\\.\\s*"
                    + "(?:at|forServer|bind|bindServer|unbind|unbindServer)"
                    + "|MetricsStores\\s*\\.\\s*(?:rollupsAt|bind|unbind))\\s*\\(");

    /** The seven registries themselves, and the handle that reads and fills them. */
    private static final List<String> HOME_PREFIXES = List.of(
            "watchtower-core/dev/mcstatus/watchtower/core/ops/OpsStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/report/StateStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/audit/AuditStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/incident/IncidentStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/report/ReportStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/collect/SnapshotStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/live/MetricsStores.java",
            "watchtower-core/dev/mcstatus/watchtower/core/storage/");

    private static final Map<String, String> CALLERS = new LinkedHashMap<>();

    static {
        // Permanent: each line is a boot owner that binds through the registries, with its reason.
        allow("watchtower-neoforge-common/dev/mcstatus/watchtower/WatchtowerStorage.java");
    }

    private static void allow(String file) {
        CALLERS.put(file, "the one owner of open and bind; binds the SQLite stores into the handle through the registries");
    }

    private static boolean isHome(String rel) {
        return HOME_PREFIXES.stream().anyMatch(rel::startsWith);
    }

    @Test
    void noStaticStoreMapOutsideTheRegistries() throws IOException {
        List<String> found = new ArrayList<>();
        for (ArchSources.Source s : ArchSources.all()) {
            if (isHome(s.rel())) {
                continue;
            }
            var m = STATIC_STORE_MAP.matcher(s.code());
            while (m.find()) {
                found.add(s.rel() + " (line " + ArchSources.lineOf(s.code(), m.start()) + ")");
            }
        }
        assertTrue(found.isEmpty(), "keep stores in the StorageHandle, not in a static map:\n  "
                + String.join("\n  ", found));
    }


    /**
     * Any static field of a Map or Set type: a field, not a method that returns one. The seven registries hold no
     * such field under any name; the handle and the standalone registry in {@code StorageHandles} do.
     */
    static final Pattern STATIC_COLLECTION_FIELD = Pattern.compile(
            "\\bstatic\\b[^;(){}]*\\b\\w*(?:Map|Set)\\s*<[^;(){}]*[=;]");

    /** R65 T10 (REP-02): the seven registries keep no map or set of their own, whatever it is called. */
    @Test
    void noStoresClassKeepsItsOwnMap() throws IOException {
        List<String> found = new ArrayList<>();
        int checked = 0;
        for (ArchSources.Source s : ArchSources.all()) {
            if (HOME_PREFIXES.subList(0, 7).contains(s.rel())) {
                checked++;
                var m = STATIC_COLLECTION_FIELD.matcher(s.code());
                while (m.find()) {
                    found.add(s.rel() + " (line " + ArchSources.lineOf(s.code(), m.start()) + ")");
                }
            }
        }
        assertTrue(checked == 7, "the scan must reach all seven registries, reached " + checked);
        assertTrue(found.isEmpty(), "bind through StorageHandles, not a map of your own:\n  "
                + String.join("\n  ", found));
    }

    /** The mutation: a renamed map is caught, a static method that returns a map is not. */
    @Test
    void theCollectionFieldPatternCatchesARenamedMapAndSkipsMethods() {
        assertTrue(STATIC_COLLECTION_FIELD.matcher(
                "private static final Map<String, Object> LATE = new ConcurrentHashMap<>();").find());
        assertTrue(STATIC_COLLECTION_FIELD.matcher(
                "private static final java.util.Set<String> SEEN = ConcurrentHashMap.newKeySet();").find());
        assertTrue(STATIC_COLLECTION_FIELD.matcher("static Map<String, OpsStore> holders;").find());
        assertFalse(STATIC_COLLECTION_FIELD.matcher(
                "static Map<String, Object> copy(Map<String, Object> in) { return in; }").find());
    }

    @Test
    void registryCallersAreOnTheShrinkingList() throws IOException {
        List<String> found = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ArchSources.Source s : ArchSources.all()) {
            if (isHome(s.rel())) {
                continue;
            }
            if (REGISTRY_CALL.matcher(s.code()).find()) {
                seen.add(s.rel());
                if (CALLERS.containsKey(s.rel())) {
                    used.add(s.rel());
                } else {
                    found.add(s.rel());
                }
            }
        }
        assertTrue(found.isEmpty(), "use the StorageHandle, or add a line with its reason (T5 removes it):\n  "
                + String.join("\n  ", found));
        List<String> stale = CALLERS.keySet().stream().filter(k -> !used.contains(k)).toList();
        assertTrue(stale.isEmpty(), "list lines that match nothing now; remove them:\n  " + String.join("\n  ", stale));
    }


    /**
     * R51 T5e-3: the old static entry points. {@code WatchtowerStores.} (retired), {@code EngineProbe.}
     * (folded into core {@code EngineAvailability}, D28), {@code instanceof Sqlite}, {@code instanceof JsonStateStore}
     * and {@code instanceof JsonReportStore} (an engine-kind or behaviour check instead, D30) and the lifecycle and health statics of {@code WatchtowerStorage}. The
     * {@code WatchtowerStorage.handle(} door is the one allowed form (D27).
     */
    static final Pattern RETIRED_ENTRY = Pattern.compile(
            "\\bWatchtowerStores\\s*\\.|\\bEngineProbe\\s*\\.|\\binstanceof\\s+(?:Sqlite\\w*|JsonStateStore|JsonReportStore)"
                    + "|\\bWatchtowerStorage\\s*\\.\\s*(?!handle\\s*\\()");

    private static final Map<String, String> RETIRED_CALLERS = new LinkedHashMap<>();

    static {
        retired("watchtower-neoforge-common/dev/mcstatus/watchtower/WatchtowerStorage.java",
                "permanent: the one owner of open, close, degrade and the bound handle; every other caller reaches"
                        + " it through WatchtowerStorage.handle(dir)");
        retired("watchtower-neoforge-common/dev/mcstatus/watchtower/WatchtowerBootStorage.java",
                "permanent: the boot door, the only class that opens, closes and starts the rulebook for the mods");
        retired("watchtower-core/dev/mcstatus/watchtower/core/report/state/StateManager.java",
                "permanent: asks the raw slot object whether a state file lock is needed, and falls back to the"
                        + " object itself when no handle owns the path (a bare JsonStateStore in a unit test)");
        retired("watchtower-neoforge-common/dev/mcstatus/watchtower/ReportIndex.java",
                "permanent: with no handle owning the folder, the store itself is the only thing to ask");
    }

    private static void retired(String file, String reason) {
        RETIRED_CALLERS.put(file, reason);
    }

    @Test
    void retiredEntryPointsAreOnTheShrinkingList() throws IOException {
        List<String> found = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        for (ArchSources.Source s : ArchSources.all()) {
            if (isHome(s.rel())) {
                continue;
            }
            if (RETIRED_ENTRY.matcher(s.code()).find()) {
                if (RETIRED_CALLERS.containsKey(s.rel())) {
                    used.add(s.rel());
                } else {
                    found.add(s.rel());
                }
            }
        }
        assertTrue(found.isEmpty(), "reach storage through the handle, not these statics:\n  "
                + String.join("\n  ", found));
        List<String> stale = RETIRED_CALLERS.keySet().stream().filter(k -> !used.contains(k)).toList();
        assertTrue(stale.isEmpty(), "list lines that match nothing now; remove them:\n  " + String.join("\n  ", stale));
    }

    @Test
    void theRetiredChecksSeeTheirShapes() {
        assertTrue(RETIRED_ENTRY.matcher("WatchtowerStores.ops(dir)").find());
        assertTrue(RETIRED_ENTRY.matcher("if (!EngineProbe.isAvailable())").find());
        assertTrue(RETIRED_ENTRY.matcher("bound instanceof SqliteOpsStore s").find());
        assertTrue(RETIRED_ENTRY.matcher("WatchtowerStorage.health()").find());
        assertTrue(RETIRED_ENTRY.matcher("store instanceof JsonStateStore").find());
        assertTrue(RETIRED_ENTRY.matcher("store instanceof JsonReportStore json").find());
        assertFalse(RETIRED_ENTRY.matcher("WatchtowerStorage.handle(dir)").find());
        assertFalse(RETIRED_ENTRY.matcher("EngineAvailability.isAvailable()").find());
        assertFalse(RETIRED_ENTRY.matcher("x instanceof InMemoryOpsStore").find());
    }
    @Test
    void theChecksSeeTheirShapes() {
        String map = "private static final Map<String, OpsStore> BOUND = new ConcurrentHashMap<>();";
        assertTrue(STATIC_STORE_MAP.matcher(map).find());
        assertTrue(STATIC_STORE_MAP.matcher("static Map<Path, RollupSource> X").find());
        assertTrue(STATIC_STORE_MAP.matcher(
                "private static final ConcurrentMap<String, StateStore> BOUND = new ConcurrentHashMap<>();").find(),
                "a ConcurrentMap registry is caught");
        assertTrue(STATIC_STORE_MAP.matcher("static final ConcurrentHashMap<Path, AuditStore> X").find(),
                "so is one declared with its implementation type");
        assertFalse(STATIC_STORE_MAP.matcher("private static final Map<String, StorageHandle> OPEN").find());
        assertFalse(STATIC_STORE_MAP.matcher("private final Map<String, OpsStore> perInstance").find());
        assertTrue(REGISTRY_CALL.matcher("OpsStores.forServer(dir)").find());
        assertTrue(REGISTRY_CALL.matcher("MetricsStores . rollupsAt (p)").find());
        assertTrue(REGISTRY_CALL.matcher("StateStores.unbind(p)").find());
        assertFalse(REGISTRY_CALL.matcher("StorageHandles.of(dir).ops()").find());
    }
}
