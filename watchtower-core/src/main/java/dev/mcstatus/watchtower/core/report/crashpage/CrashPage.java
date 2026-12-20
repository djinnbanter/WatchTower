package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonObject;

import java.time.Instant;

/**
 * Everything the crash page needs: the crash row (the words), the crash text, the stamp of the {@code .txt} it
 * was built from and who wrote it. {@code cliExtras} is null except for the recovery CLI, where it holds
 * {@code brief_headline}, {@code mod_diff} and {@code correlation_lines}.
 */
public record CrashPage(
        JsonObject row,
        String crashText,
        long txtMtimeEpoch,
        long txtSize,
        Source source,
        Instant writtenAt,
        JsonObject cliExtras) {

    /** Who wrote the page. */
    public enum Source {
        BOOT("boot"),
        DYING("dying"),
        CLI("cli");

        private final String id;

        Source(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        static Source fromId(String id) {
            for (Source s : values()) {
                if (s.id.equals(id)) {
                    return s;
                }
            }
            return null;
        }
    }
}
