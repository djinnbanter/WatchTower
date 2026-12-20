package dev.mcstatus.watchtower.core;

import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The five record holders warn when a JSON adapter was handed out for a path that SQLite binds later. */
class RecordStoreHoldersTest {

    @TempDir
    static Path temp;

    /** One holder: its warning article and word, its logger, how to ask it for a store, how to bind and unbind. */
    record Holder(String article, String word, Class<?> type, Consumer<Path> at, Consumer<Path> bind, Consumer<Path> unbind) {
        @Override
        public String toString() {
            return word;
        }
    }

    static Stream<Arguments> holders() {
        return Stream.of(
                new Holder("A", "state", StateStores.class, StateStores::at,
                        p -> StateStores.bind(p, new InMemoryStateStore()), StateStores::unbind),
                new Holder("An", "audit", AuditStores.class, AuditStores::at,
                        p -> AuditStores.bind(p, new InMemoryAuditStore()), AuditStores::unbind),
                new Holder("An", "incident", IncidentStores.class, IncidentStores::at,
                        p -> IncidentStores.bind(p, new InMemoryIncidentStore()), IncidentStores::unbind),
                new Holder("A", "report", ReportStores.class, ReportStores::at,
                        p -> ReportStores.bind(p, new InMemoryReportStore()), ReportStores::unbind),
                new Holder("A", "snapshot", SnapshotStores.class, SnapshotStores::at,
                        p -> SnapshotStores.bind(p, new InMemorySnapshotStore()), SnapshotStores::unbind)
        ).map(Arguments::of);
    }

    final List<String> warnings = new ArrayList<>();
    final List<Runnable> cleanup = new ArrayList<>();

    private Path capture(Holder h, String name) {
        Logger logger = Logger.getLogger(h.type().getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.WARNING) {
                    String msg = r.getMessage();
                    Object[] params = r.getParameters();
                    if (params != null) {
                        for (int i = 0; i < params.length; i++) {
                            msg = msg.replace("{" + i + "}", String.valueOf(params[i]));
                        }
                    }
                    warnings.add(msg);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        Path path = temp.resolve(h.word() + "-" + name);
        cleanup.add(() -> {
            logger.removeHandler(handler);
            h.unbind().accept(path);
        });
        return path;
    }

    @AfterEach
    void tearDown() {
        cleanup.forEach(Runnable::run);
    }

    @ParameterizedTest
    @MethodSource("holders")
    void bindWarnsWhenAJsonStoreWasHandedOutEarlier(Holder h) {
        Path path = capture(h, "warns");
        h.at().accept(path);

        h.bind().accept(path);

        assertEquals(1, warnings.size(), warnings.toString());
        assertEquals(h.article() + " " + h.word() + " store was handed out for "
                + path.toAbsolutePath().normalize() + " before SQLite was bound.", warnings.get(0));
    }

    @ParameterizedTest
    @MethodSource("holders")
    void bindWarnsOnlyOnceForOneHandOut(Holder h) {
        Path path = capture(h, "once");
        h.at().accept(path);

        h.bind().accept(path);
        h.bind().accept(path);

        assertEquals(1, warnings.size(), warnings.toString());
    }

    @ParameterizedTest
    @MethodSource("holders")
    void bindWithoutEarlierUseDoesNotWarn(Holder h) {
        Path path = capture(h, "quiet");

        h.bind().accept(path);

        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @ParameterizedTest
    @MethodSource("holders")
    void askingAfterTheBindDoesNotWarn(Holder h) {
        Path path = capture(h, "after");
        h.bind().accept(path);
        h.at().accept(path);

        h.bind().accept(path);

        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @ParameterizedTest
    @MethodSource("holders")
    void unbindForgetsAnEarlierHandOut(Holder h) {
        Path path = capture(h, "forget");
        h.at().accept(path);
        h.unbind().accept(path);

        h.bind().accept(path);

        assertTrue(warnings.isEmpty(), warnings.toString());
    }
}
