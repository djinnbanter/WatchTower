package dev.mcstatus.watchtower.core.storage;

/** One live chart point read from the database or waiting in the writer buffer. */
public record StoredPoint(int series, long epochSec, double value) {
}
