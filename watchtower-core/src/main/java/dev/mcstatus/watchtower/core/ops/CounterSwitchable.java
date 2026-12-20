package dev.mcstatus.watchtower.core.ops;

/**
 * An ops store that can hand out a view of itself whose saves keep no state-file counter. The store answers for
 * itself, so the registry does not check which engine class it holds (R51 D30).
 */
public interface CounterSwitchable {

    /** A view on the same data without the counter; this store itself when it keeps none. */
    OpsStore withoutCounter();
}
