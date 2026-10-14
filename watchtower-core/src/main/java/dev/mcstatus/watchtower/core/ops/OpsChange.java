package dev.mcstatus.watchtower.core.ops;

import java.io.IOException;

/** The body of one {@link OpsStore#save(OpsChange)}. */
@FunctionalInterface
public interface OpsChange {

    void apply(OpsSave save) throws IOException;
}
