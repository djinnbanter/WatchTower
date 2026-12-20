package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** MN1 B1 item 4: a silent-fail item may have more than one space between its fields. */
class LogDetectionListsTest {

    @Test
    void runsOfSpacesBetweenFieldsAreFine() {
        assertEquals(List.of(), LogDetectionLists.silentFailProblems(
                List.of("examplekind  warning   1  2    (?:ERROR)\\]\\s*(path)(\\d+)")));
    }

    @Test
    void singleSpacesStillFine() {
        assertEquals(List.of(), LogDetectionLists.silentFailProblems(
                List.of("examplekind warning 1 2 (?:ERROR)\\]\\s*(path)(\\d+)")));
    }

    @Test
    void spacesInsideThePatternAreKept() {
        assertEquals(List.of(), LogDetectionLists.silentFailProblems(
                List.of("examplekind  warning 0 0  a  b")));
    }
}
