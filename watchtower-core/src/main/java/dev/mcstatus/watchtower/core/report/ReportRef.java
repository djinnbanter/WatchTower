package dev.mcstatus.watchtower.core.report;

/** One on-disk or in-memory facts/brief pair. */
public record ReportRef(String id, String factsName, String briefName, long modifiedAtMs) {}
