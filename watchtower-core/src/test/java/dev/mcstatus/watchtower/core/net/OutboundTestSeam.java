package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Test-only door to {@link Outbound}'s package-private constructor, so a caller's test can send its declared
 * call to a loopback server. It lives in the test tree: production code cannot reach it.
 */
public final class OutboundTestSeam {

    private OutboundTestSeam() {}

    /** The declared call, moved to the loopback host. Same name, switch, gate and size cap. */
    public static OutboundCall onLoopback(OutboundCall base, Duration timeout) {
        return new OutboundCall(base.name(), Set.of("127.0.0.1", "localhost"), List.of(), base.sends(),
                base.defaultOn(), base.confKey(), base.gate(), timeout, base.maxBytes());
    }

    /** An Outbound that allows plain http, with the given calls (use {@link #onLoopback}) declared. */
    public static Outbound plainHttp(Supplier<WatchtowerConf> conf, OutboundCall... calls) {
        return new Outbound(conf, Clock.systemUTC(), List.of(calls), true);
    }

    /** True once the shared client was built. A call that is off never builds it. */
    public static boolean clientBuilt(Outbound o) {
        return o.clientBuilt();
    }
}
