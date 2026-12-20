package dev.mcstatus.watchtower.core.net;

import java.io.IOException;

/** A call {@link Outbound} would not send. The message is plain English and names the call or the host. */
public final class OutboundRefused extends IOException {

    /** The exact words a switched-off call shows. The Desk and routes quote this, not their own copy. */
    public static final String OFF_COPY = "Turned off in Internet use";

    public enum Reason { UNKNOWN_CALL, OFF, SCHEME, HOST, REDIRECT }

    private final String call;
    private final Reason reason;
    private final String host;

    public OutboundRefused(String call, Reason reason, String host, String message) {
        super(message);
        this.call = call;
        this.reason = reason;
        this.host = host;
    }

    public String call() {
        return call;
    }

    public Reason reason() {
        return reason;
    }

    /** The host that was refused, or null when the refusal is not about a host. */
    public String host() {
        return host;
    }
}
