package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Set;

/**
 * The facts document while it is being assembled, and read-only once frozen. {@link #json()} always returns a copy,
 * so a reader cannot change the document. Writes go through a {@link Writer} that belongs to one contributor.
 */
public final class FactsDocument {

    private final JsonObject root;
    private boolean frozen;

    FactsDocument(JsonObject root) {
        this.root = root;
    }

    /** A copy of the document. Changing it does not change the document. */
    public JsonObject json() {
        return root.deepCopy();
    }

    public boolean isFrozen() {
        return frozen;
    }

    void freeze() {
        frozen = true;
    }

    Writer writerFor(String contributor, Set<String> owned) {
        return new Writer(contributor, owned);
    }

    /** Write access for one contributor, limited to the paths it owns and closed at the freeze. */
    public final class Writer {
        private final String contributor;
        private final Set<String> owned;

        private Writer(String contributor, Set<String> owned) {
            this.contributor = contributor;
            this.owned = owned;
        }

        /** A copy of the document as it stands now. */
        public JsonObject read() {
            return root.deepCopy();
        }

        /**
         * Adds one message to {@code meta.collection_warnings}. The builder owns that list; a contributor can only
         * append to it, so there is still one writer of the list itself.
         */
        public void addCollectionWarning(String message) {
            if (frozen) {
                throw new IllegalStateException(
                        contributor + " added a collection warning after the facts document was frozen");
            }
            JsonElement meta = root.get("meta");
            if (meta == null || !meta.isJsonObject()) {
                meta = new JsonObject();
                root.add("meta", meta);
            }
            dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings.add(meta.getAsJsonObject(), message);
        }

        /** Sets the value at a dotted path, creating the objects on the way. */
        public void set(String dottedPath, JsonElement value) {
            if (frozen) {
                throw new IllegalStateException(
                        contributor + " wrote " + dottedPath + " after the facts document was frozen");
            }
            if (!owned.contains(dottedPath)) {
                throw new IllegalArgumentException(
                        contributor + " does not own " + dottedPath + "; it owns " + owned);
            }
            String[] parts = dottedPath.split("\\.");
            JsonObject at = root;
            for (int i = 0; i < parts.length - 1; i++) {
                JsonElement next = at.get(parts[i]);
                if (next == null || !next.isJsonObject()) {
                    next = new JsonObject();
                    at.add(parts[i], next);
                }
                at = next.getAsJsonObject();
            }
            at.add(parts[parts.length - 1], value.deepCopy());
        }
    }
}
