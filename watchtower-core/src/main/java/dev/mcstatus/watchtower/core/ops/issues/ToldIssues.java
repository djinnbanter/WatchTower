package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ToldErrors;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.util.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An error the server caught gives an issue. When a crash tells the same error, its saved row goes and its issue is resolved in
 * the same save, so no reader of any store sees both. It is proven, so it waits for no hold-down.
 */
public final class ToldIssues {

    private ToldIssues() {
    }

    /** Takes out the saved rows a crash row of the document tells, and resolves their issues. */
    public static void apply(JsonObject doc, Instant now) {
        JsonObject block = object(doc, OpsCacheSchema.SILENT_FAILS);
        JsonObject crashes = object(doc, OpsCacheSchema.CRASHES);
        if (block == null || crashes == null || !block.has(OpsCacheSchema.SILENT_FAILS_ENTRIES)
                || !block.get(OpsCacheSchema.SILENT_FAILS_ENTRIES).isJsonArray()) {
            return;
        }
        JsonArray kept = new JsonArray();
        List<JsonObject> told = new ArrayList<>();
        for (JsonElement e : block.getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            if (e.isJsonObject() && ToldErrors.toldBy(e.getAsJsonObject(), crashes)) {
                told.add(e.getAsJsonObject());
            } else {
                kept.add(e);
            }
        }
        if (told.isEmpty()) {
            return;
        }
        block.add(OpsCacheSchema.SILENT_FAILS_ENTRIES, kept);
        told.forEach(row -> resolve(doc, row, now));
    }

    /** Takes out the rows of a merge a crash row of the document tells, and resolves their issues. */
    public static void dropTold(JsonObject doc, Map<String, JsonObject> rows, Instant now) {
        JsonObject crashes = object(doc, OpsCacheSchema.CRASHES);
        rows.values().removeIf(row -> {
            boolean told = ToldErrors.toldBy(row, crashes);
            if (told) {
                resolve(doc, row, now);
            }
            return told;
        });
    }

    /** Resolves the issue of a saved row that a crash tells. */
    public static void resolve(JsonObject doc, JsonObject row, Instant now) {
        String kind = Json.str(row, "kind", "");
        String mod = Json.str(row, "mod_id", "");
        String ruleId = "issue." + kind + (mod.isEmpty() ? "-unnamed" : "");
        Rule rule = RulebookHolder.current().current().rules().stream().filter(x -> ruleId.equals(x.id())).findFirst().orElse(null);
        if (rule == null) {
            return;
        }
        // The key the rule gives its row, from its own key_suffix.
        Map<String, Object> facts = mod.isEmpty() ? Map.of("silent_fail.kind", kind)
                : Map.of("silent_fail.kind", kind, "silent_fail.mod", mod);
        String id = RuleFindingsSink.issueKey(ruleId, rule.resultSpec().get("key_suffix"), f -> Optional.ofNullable(facts.get(f)));
        List<IssuesLiveRecord> all = IssuesLiveStore.readAll(doc);
        boolean changed = false;
        for (int i = 0; i < all.size(); i++) {
            IssuesLiveRecord r = all.get(i);
            if (r.normalizedKey().equalsIgnoreCase(id) && IssueLifecycle.isActive(r)) {
                all.set(i, r.toBuilder().status(IssuesLiveSchema.STATUS_RESOLVED).resolvedAt(now.toString()).lastSeen(now.toString())
                        .resolvedReason(IssueLifecycle.REASON_SUPERSEDED).clearPasses(0).clearSince(null).build());
                changed = true;
            }
        }
        if (changed) {
            IssuesLiveStore.writeAll(doc, all, null);
        }
    }

    private static JsonObject object(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
    }
}
