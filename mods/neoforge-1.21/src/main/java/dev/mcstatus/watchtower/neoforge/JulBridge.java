package dev.mcstatus.watchtower.neoforge;

import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Sends java.util.logging records from WatchTower code into the mod's own logger, so a library or a job that logs
 * through JUL shows up in the server log with the rest of WatchTower (R49 T5).
 */
final class JulBridge {

    /** Where a bridged record ends up. */
    interface Sink {
        void log(Level level, String message, Throwable thrown);
    }

    static final String LOGGER_NAME = "dev.mcstatus.watchtower";

    /** LogManager holds a logger only weakly; this field keeps the one we put the handler on alive. */
    private static final Logger LOGGER = Logger.getLogger(LOGGER_NAME);

    /** The WatchTower JUL logger the bridge is installed on. */
    static Logger logger() {
        return LOGGER;
    }

    /** What each logger's parent-handler switch was before we turned it off, so uninstall can put it back. */
    private static final java.util.Map<Logger, Boolean> SAVED_PARENT_HANDLERS = new java.util.WeakHashMap<>();

    private JulBridge() {
    }

    /** Installs the bridge on {@code jul}, replacing a bridge from an earlier start. Returns the handler. */
    static Handler install(Logger jul, Sink sink) {
        uninstall(jul);
        synchronized (SAVED_PARENT_HANDLERS) {
            SAVED_PARENT_HANDLERS.put(jul, jul.getUseParentHandlers());
        }
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record == null) {
                    return;
                }
                String message = record.getMessage();
                if (message == null) {
                    message = "";
                }
                if (record.getParameters() != null && record.getParameters() != null && record.getParameters().length > 0) {
                    try {
                        message = java.text.MessageFormat.format(message, record.getParameters());
                    } catch (IllegalArgumentException ignored) {
                        // keep the raw text
                    }
                }
                sink.log(record.getLevel(), (message.isEmpty() ? "[" + record.getLoggerName() + "]" : "[" + record.getLoggerName() + "] " + message), record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        jul.addHandler(handler);
        // The mod logger prints it; the parent handlers would print it a second time.
        jul.setUseParentHandlers(false);
        return handler;
    }

    static void uninstall(Logger jul) {
        boolean removed = false;
        for (Handler h : jul.getHandlers()) {
            if (h.getClass().getEnclosingClass() == JulBridge.class) {
                jul.removeHandler(h);
                removed = true;
            }
        }
        if (removed) {
            Boolean saved;
            synchronized (SAVED_PARENT_HANDLERS) {
                saved = SAVED_PARENT_HANDLERS.remove(jul);
            }
            if (saved != null) {
                jul.setUseParentHandlers(saved);
            }
        }
    }

    /** The mod logger as a sink: SEVERE to error, WARNING to warn, INFO to info, the rest to debug. */
    static Sink toModLogger() {
        return (level, message, thrown) -> {
            int v = level.intValue();
            if (v >= Level.SEVERE.intValue()) {
                WatchtowerMod.LOGGER.error(message, thrown);
            } else if (v >= Level.WARNING.intValue()) {
                WatchtowerMod.LOGGER.warn(message, thrown);
            } else if (v >= Level.INFO.intValue()) {
                WatchtowerMod.LOGGER.info(message, thrown);
            } else {
                WatchtowerMod.LOGGER.debug(message, thrown);
            }
        };
    }
}
