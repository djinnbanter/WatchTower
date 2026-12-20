package dev.mcstatus.watchtower.http.routes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogsRoutesCapTest {

    @Test
    void capsAreSixteenMiBAndTwoHundredThousandLines() {
        assertEquals(16 * 1024 * 1024, LogsRoutes.maxLogBytes());
        assertEquals(200_000, LogsRoutes.tailLinesFor(10_000_000));
        assertEquals(2_000, LogsRoutes.tailLinesFor(2_000));
    }

    @Test
    void tailZeroMeansAllLinesWithinTheByteCap() {
        assertEquals(200_000, LogsRoutes.tailLinesFor(0));
        assertEquals(200_000, LogsRoutes.tailLinesFor(-5));
    }
}
