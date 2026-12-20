package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.Set;

/**
 * Sets the scope on the facts and puts the four server facts that are known. An empty value puts nothing,
 * so a rule that reads it is skipped. Rules limit themselves with {@code applies_to}, which reads the scope.
 */
public final class ScopeFactsProducer implements FactProducer {

    @Override
    public Set<String> produces() {
        return Set.of("server.minecraft_version", "server.loader", "server.loader_version",
                "server.watchtower_version");
    }

    @Override
    public void produce(FactInputs in, Facts.Builder out) {
        ServerScope s = in.scope();
        out.scope(s);
        put(out, "server.minecraft_version", s.minecraftVersion());
        put(out, "server.loader", s.loader());
        put(out, "server.loader_version", s.loaderVersion());
        put(out, "server.watchtower_version", s.watchtowerVersion());
    }

    private static void put(Facts.Builder out, String name, String value) {
        if (!value.isBlank()) {
            out.put(name, value);
        }
    }
}
