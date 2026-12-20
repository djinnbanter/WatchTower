package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A watchtower.conf that mutes an old id keeps muting the renamed check. */
class IssueSuppressionStoreAliasTest {

    @Test
    void confCsvNamingOldIdMutesNewId() {
        IssueSuppressionStore plain = IssueSuppressionStore.load(null, "old.id", "");
        assertFalse(plain.isSuppressed("new.id"));
        IssueSuppressionStore aliased = plain.withAliases(Map.of("new.id", "old.id"));
        assertTrue(aliased.isSuppressed("new.id"));
        assertTrue(aliased.isSuppressed("old.id"));
        assertFalse(aliased.isSuppressed("other.id"));
    }

    @Test
    void confRegexMatchingOldIdMutesNewId() {
        IssueSuppressionStore plain = IssueSuppressionStore.load(null, "", "^OLD\\.");
        assertFalse(plain.isSuppressed("new.id"));
        assertTrue(plain.withAliases(Map.of("new.id", "old.id")).isSuppressed("new.id"));
    }

    @Test
    void aliasDoesNotMuteWhenConfIsSilent() {
        IssueSuppressionStore plain = IssueSuppressionStore.load(null, "something.else", "");
        assertFalse(plain.withAliases(Map.of("new.id", "old.id")).isSuppressed("new.id"));
    }
}
