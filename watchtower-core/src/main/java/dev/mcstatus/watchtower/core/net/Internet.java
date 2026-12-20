package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.time.Clock;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The one shared {@link Outbound} of a running server. Core callers that have no conf of their own (the update
 * check, the rulebook download, a pasted Spark link) take it from here. The server binds the live conf once at
 * start with {@link #useConf}. Until then, after {@link #reset}, and in tests that did not bind one, every call is
 * refused as off: an unbound door fails closed and never falls back to a call's default.
 */
public final class Internet {

    private static volatile Supplier<WatchtowerConf> conf = Internet::closedConf;
    private static final Outbound SHARED = new Outbound(() -> conf.get(), Clock.systemUTC());

    private Internet() {}

    public static Outbound outbound() {
        return SHARED;
    }

    /** Points the shared door at the live conf. Read on every request, so a Settings change applies at once. */
    public static void useConf(Supplier<WatchtowerConf> live) {
        conf = Objects.requireNonNull(live, "live");
    }

    /** Back to the closed state (server stopped, or a test): every call is refused as off. */
    public static void reset() {
        conf = Internet::closedConf;
    }

    /**
     * A conf that switches every declared call off: false for each on/off key, "off" for the rulebook word,
     * blank for the pack address. Used while no server conf is bound.
     */
    public static WatchtowerConf closedConf() {
        StringBuilder text = new StringBuilder();
        for (OutboundCall c : OutboundCalls.ALL) {
            switch (c.gate()) {
                case BOOL -> text.append(c.confKey().name()).append("=false\n");
                case ON_WORD -> text.append(c.confKey().name()).append("=off\n");
                default -> text.append(c.confKey().name()).append("=\n");
            }
        }
        return WatchtowerConf.parse(text.toString());
    }

    /** What a caller shows when a call was refused. The off case uses the exact Internet use words. */
    public static String plainReason(OutboundRefused e) {
        return e.reason() == OutboundRefused.Reason.OFF ? OutboundRefused.OFF_COPY : e.getMessage();
    }
}
