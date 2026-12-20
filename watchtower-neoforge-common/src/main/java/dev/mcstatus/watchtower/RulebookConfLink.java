package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;

/**
 * Keeps the rulebook service in step with watchtower.conf. One call at boot hands over the current conf
 * and registers one listener on the conf store, so a settings save and a hand edit both reach the service.
 * The listener only reads the conf it is given; it never writes conf and never calls the store.
 */
final class RulebookConfLink {

    private static volatile WatchtowerConfStore.Registration registration;

    private RulebookConfLink() {
    }

    /** Hands the service the conf now, and again on every change. A second call replaces the first link. */
    static void wire(RulebookService service, WatchtowerConfStore store, Logger log) {
        WatchtowerConfStore.Registration old = registration;
        if (old != null) {
            old.close();
        }
        Set<String> logged = new LinkedHashSet<>();
        // Register first, then read: an edit noticed between the two reaches the service either way.
        RulebookRuntime.onResolverChange(service, r -> report(r.crossedBands(), logged, log));
        registration = store.onChange(service::useConf);
        WatchtowerConf now;
        try {
            now = store.currentFresh();
        } catch (RuntimeException e) {
            now = WatchtowerConf.empty();
        }
        service.useConf(now);
    }

    private static void report(java.util.List<String> crossed, Set<String> logged, Logger log) {
        Set<String> now = new LinkedHashSet<>(crossed);
        synchronized (logged) {
            for (String s : now) {
                if (!logged.contains(s)) {
                    log.warn(s);
                }
            }
            logged.clear();
            logged.addAll(now);
        }
    }
}
