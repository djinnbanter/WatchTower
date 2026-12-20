package dev.mcstatus.watchtower.core.update;

import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The real {@link RulebookBodySource}: an HTTPS GET sent as the "rulebook" call of {@link Outbound}, with a 2 MB
 * cap and a fixed User-Agent. Outbound refuses the call when Rulebook updates are off and follows a redirect only
 * to the same host. This is the only place in the rulebook update that touches the network. It never touches files.
 */
public final class RulebookBodies {

    private RulebookBodies() {}

    /** The production source. {@code userAgent} is {@code WatchTower/} plus the jar version. */
    public static RulebookBodySource https(String userAgent) {
        return new Source(userAgent, Internet.outbound(), true);
    }

    /** The production source, made when the first read happens. */
    public static RulebookBodySource lazy(String userAgent) {
        return lazy(() -> https(userAgent));
    }

    /** As above with the maker handed in, so a test can count how often it runs. */
    static RulebookBodySource lazy(Supplier<RulebookBodySource> maker) {
        return new Lazy(maker);
    }

    private static final class Lazy implements RulebookBodySource {

        private final Supplier<RulebookBodySource> maker;
        private volatile RulebookBodySource made;

        Lazy(Supplier<RulebookBodySource> maker) {
            this.maker = maker;
        }

        @Override
        public byte[] read(String url) throws IOException {
            RulebookBodySource source = made;
            if (source == null) {
                synchronized (this) {
                    source = made;
                    if (source == null) {
                        source = maker.get();
                        made = source;
                    }
                }
            }
            return source.read(url);
        }
    }

    /** Tests only: same reads through a hand-made {@code outbound}, so plain http can reach a local server. */
    static RulebookBodySource forTest(String userAgent, Outbound outbound) {
        return new Source(userAgent, outbound, false);
    }

    private record Source(String userAgent, Outbound outbound, boolean requireHttps) implements RulebookBodySource {

        @Override
        public byte[] read(String url) throws IOException {
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException e) {
                throw new Failure(Failure.Kind.SCHEME, RulebookUpdate.schemeReason());
            }
            if (uri.getHost() == null) {
                throw new Failure(Failure.Kind.SCHEME, RulebookUpdate.schemeReason());
            }
            if (requireHttps && !"https".equals(uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new Failure(Failure.Kind.SCHEME, RulebookUpdate.schemeReason());
            }
            HttpResponse<byte[]> response;
            try {
                response = outbound.get(OutboundCalls.RULEBOOK.name(), uri, Map.of("User-Agent", userAgent));
            } catch (OutboundRefused e) {
                switch (e.reason()) {
                    case REDIRECT:
                        throw new Failure(Failure.Kind.REDIRECT, RulebookText.say("text.outbound.rulebook_other_host", RulebookText.values()));
                    case SCHEME:
                        throw new Failure(Failure.Kind.SCHEME, RulebookUpdate.schemeReason());
                    default:
                        throw new Failure(Failure.Kind.IO, Internet.plainReason(e));
                }
            } catch (HttpTimeoutException e) {
                throw new IOException(RulebookText.say("text.outbound.rulebook_timed_out", RulebookText.values()), e);
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().contains("is larger than")) {
                    throw new Failure(Failure.Kind.TOO_LARGE, RulebookText.say("text.outbound.rulebook_too_large", RulebookText.values()));
                }
                throw e;
            }
            int code = response.statusCode();
            if (code >= 300 && code < 400) {
                throw new Failure(Failure.Kind.REDIRECT, RulebookText.say("text.outbound.rulebook_redirected", RulebookText.values("code", String.valueOf(code))));
            }
            if (code < 200 || code >= 300) {
                throw new Failure(Failure.Kind.STATUS, RulebookText.say("text.outbound.rulebook_status", RulebookText.values("code", String.valueOf(code))));
            }
            return response.body();
        }
    }
}
