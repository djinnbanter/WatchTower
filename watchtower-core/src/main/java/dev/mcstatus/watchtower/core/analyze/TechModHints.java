package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.List;

/**
 * Static hint cards for common tech mods (Create, KubeJS, AE2).
 */
public final class TechModHints {

    public record HintCard(
            String id,
            String modId,
            String title,
            String summary,
            List<String> fixSteps,
            String docUrl
    ) {
    }

    private TechModHints() {
    }

    public static HintCard kubejsScript(LimitResolver limits) {
        return new HintCard(
                "kubejs_script",
                techId(limits, "kubejs"),
                RulebookText.say("text.advice.techmod.kubejs_title", RulebookText.values()),
                RulebookText.say("text.advice.techmod.kubejs_summary", RulebookText.values()),
                List.of(
                        RulebookText.say("text.advice.techmod.kubejs_step_1", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.kubejs_step_2", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.kubejs_step_3", RulebookText.values())
                ),
                "https://kubejs.com/wiki"
        );
    }

    public static HintCard createContraption(LimitResolver limits) {
        return new HintCard(
                "create_contraption",
                techId(limits, "create"),
                RulebookText.say("text.advice.techmod.create_title", RulebookText.values()),
                RulebookText.say("text.advice.techmod.create_summary", RulebookText.values()),
                List.of(
                        RulebookText.say("text.advice.techmod.create_step_1", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.create_step_2", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.create_step_3", RulebookText.values())
                ),
                "https://github.com/Creators-of-Create/Create/wiki"
        );
    }

    public static HintCard ae2Grid(LimitResolver limits) {
        return new HintCard(
                "ae2_grid",
                techId(limits, "ae2"),
                RulebookText.say("text.advice.techmod.ae2_title", RulebookText.values()),
                RulebookText.say("text.advice.techmod.ae2_summary", RulebookText.values()),
                List.of(
                        RulebookText.say("text.advice.techmod.ae2_step_1", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.ae2_step_2", RulebookText.values()),
                        RulebookText.say("text.advice.techmod.ae2_step_3", RulebookText.values())
                ),
                "https://guide.appliedenergistics2.org/"
        );
    }

    /**
     * Mod id for a card. The id is fixed per card; {@code list.mods.tech} only says whether the mod is
     * still a tech mod. A list without the id gives an empty id, never another mod's id.
     */
    private static String techId(LimitResolver limits, String modId) {
        return limits.list("list.mods.tech").contains(modId) ? modId : "";
    }

    public static JsonObject toJson(HintCard card) {
        JsonObject out = new JsonObject();
        out.addProperty("tech_hint_id", card.id());
        out.addProperty("mod_id", card.modId());
        out.addProperty("title", card.title());
        out.addProperty("summary", card.summary());
        JsonArray steps = new JsonArray();
        card.fixSteps().forEach(steps::add);
        out.add("fix_steps", steps);
        if (card.docUrl() != null) {
            out.addProperty("doc_url", card.docUrl());
        }
        return out;
    }
}
