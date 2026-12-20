package dev.mcstatus.watchtower.core.findings;

/** The four kinds of rule the seam runs. {@code showsOn} is the word a rule file uses for its page. */
public enum RuleKind {
    CRASH("crashes"),
    ISSUE("issues"),
    INSIGHT("insights"),
    ADVICE("advice");

    private final String showsOn;

    RuleKind(String showsOn) {
        this.showsOn = showsOn;
    }

    public String showsOn() {
        return showsOn;
    }
}
