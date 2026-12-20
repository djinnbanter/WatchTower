package dev.mcstatus.watchtower.core.report;

import java.io.IOException;
import java.util.List;

/** Reads and writes Watchtower facts/brief report pairs. */
public interface ReportStore {

    /**
     * Writes the two texts as today's files.
     * factsJson and briefText are stored unchanged. A null briefText writes no brief file and deletes none.
     * id is the filename suffix. The facts file is watchtower-facts- + id + .json.
     * The brief file is watchtower-brief- + id + .txt.
     */
    void save(ReportKind kind, String id, String factsJson, String briefText) throws IOException;

    /** Exact facts text, or null when there is no such file. */
    String factsJson(String id) throws IOException;

    /** Exact brief text, or null when there is no such file. */
    String brief(String id) throws IOException;

    /** Health reports only, newest modified time first. */
    List<ReportRef> listReports() throws IOException;

    /**
     * Every facts file, including support compose.
     * Order is Files.list order, the order handleActivity uses today, not modified time.
     */
    List<ReportRef> listEveryFactsFile() throws IOException;

    /** Same deletes {@link ReportRetentionPolicy#prune} performs. Returns the number of facts files removed. */
    int prune(int retentionCount, int retentionDays) throws IOException;

    void flush() throws IOException;

    void close() throws IOException;
}
