package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import java.util.List;

/** The issue findings one fact bag raised, with the bag, so a row key and fingerprint read that bag's facts. */
public record BagFindings(Facts facts, List<Finding> findings) {

    public BagFindings {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }
}
