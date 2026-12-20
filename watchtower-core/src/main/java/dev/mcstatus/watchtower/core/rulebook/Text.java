package dev.mcstatus.watchtower.core.rulebook;

import java.util.List;

/**
 * The words of one finding, as written in the rule. Placeholders are not filled in here; the text
 * formatter does that later.
 */
public record Text(String title, String summary, String detail, List<String> fixSteps) {

    public Text {
        title = title == null ? "" : title;
        summary = summary == null ? "" : summary;
        detail = detail == null ? "" : detail;
        fixSteps = fixSteps == null ? List.of() : List.copyOf(fixSteps);
    }
}
