package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * One declared call WatchTower makes to the internet: where it goes, what it sends, which conf key switches it,
 * and its time and size limits.
 *
 * @param hosts       host names the call may reach (exact, lower case)
 * @param addressKeys conf keys whose value is an address; the host of each is allowed too (the intelligence pack
 *                    and rulebook addresses are set by the admin)
 * @param sends       one plain sentence on what leaves the server
 * @param defaultOn   whether the call is on when the conf does not hold the key
 * @param gate        how the conf value switches the call on
 * @param timeout     request time limit, also the limit for reading the body
 * @param maxBytes    most bytes of response body the call reads
 */
public record OutboundCall(
        String name,
        Set<String> hosts,
        List<ConfKey> addressKeys,
        String sends,
        boolean defaultOn,
        ConfKey confKey,
        Gate gate,
        Duration timeout,
        long maxBytes) {

    /** How a conf value turns a call on. */
    public enum Gate {
        /** {@code 1}, {@code true} or {@code yes}; the key's default when absent. */
        BOOL,
        /** The word {@code on} (any case). Anything else, or absent, is off. */
        ON_WORD,
        /** Any non-blank value. A blank or absent value is off. */
        NON_BLANK
    }

    public OutboundCall {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(confKey, "confKey");
        Objects.requireNonNull(gate, "gate");
        Objects.requireNonNull(timeout, "timeout");
        hosts = Set.copyOf(hosts);
        addressKeys = List.copyOf(addressKeys);
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive for " + name);
        }
    }

    /** True when the conf switches this call on. */
    public boolean isOn(WatchtowerConf conf) {
        switch (gate) {
            case BOOL:
                return conf.bool(confKey);
            case ON_WORD:
                return "on".equals(conf.string(confKey).strip().toLowerCase(Locale.ROOT));
            default:
                return !conf.string(confKey).isBlank();
        }
    }
}
