package dev.mcstatus.watchtower.core.update;

import java.io.IOException;

/**
 * Where {@link RulebookUpdate} gets the bytes of a rulebook file. The real one speaks HTTPS
 * ({@code RulebookBodies}); tests hand in a fake. Keeping it behind this seam keeps network code out of the
 * update step.
 */
public interface RulebookBodySource {

    /**
     * Reads one file. Throws {@link Failure} for the cases the update step explains in plain words, and any
     * other {@link IOException} for everything else (timeout, refused connection).
     */
    byte[] read(String url) throws IOException;

    /** A read that failed in a way the update step has a plain-English reason for. */
    final class Failure extends IOException {

        private static final long serialVersionUID = 1L;

        public enum Kind { REDIRECT, TOO_LARGE, STATUS, SCHEME, IO }

        private final Kind kind;

        public Failure(Kind kind, String message) {
            super(message);
            this.kind = kind == null ? Kind.IO : kind;
        }

        public Kind kind() {
            return kind;
        }
    }
}
