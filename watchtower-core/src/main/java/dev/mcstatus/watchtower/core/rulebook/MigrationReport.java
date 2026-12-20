package dev.mcstatus.watchtower.core.rulebook;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What one {@link RuleIdMigration#apply} changed. All counts are 0 when nothing moved.
 *
 * @param crashReviews              crash reviews whose {@code rule_id} was renamed
 * @param crashGroups               reviewed crash groups whose key was renamed
 * @param issueAcks                 issue acknowledgements that moved to the new id
 * @param stateSuppressions         mutes saved in the state file that moved to the new id
 * @param issuesLive                issue history rows that moved to the new id
 * @param confEntriesNamingOldIds   old ids that watchtower.conf still mutes (the file is never rewritten)
 * @param pairsApplied              the {@code old->new} pairs that rewrote something in this call
 * @param failed                    true when the call stopped on an error; the counts are then 0 and the
 *                                  history is unchanged or only partly moved (the next call finishes it)
 */
public record MigrationReport(int crashReviews, int crashGroups, int issueAcks, int stateSuppressions,
                              int issuesLive, List<String> confEntriesNamingOldIds, Set<String> pairsApplied,
                              boolean failed) {

    public MigrationReport(int crashReviews, int crashGroups, int issueAcks, int stateSuppressions,
                           int issuesLive, List<String> confEntriesNamingOldIds, Set<String> pairsApplied) {
        this(crashReviews, crashGroups, issueAcks, stateSuppressions, issuesLive, confEntriesNamingOldIds,
                pairsApplied, false);
    }

    public MigrationReport {
        confEntriesNamingOldIds = confEntriesNamingOldIds == null ? List.of() : List.copyOf(confEntriesNamingOldIds);
        pairsApplied = pairsApplied == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(pairsApplied));
    }
}
