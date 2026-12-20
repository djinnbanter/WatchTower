package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TechModLogClassifierTest {

    @Test
    void classifiesKubeJs() {
        TechModLogClassifier.Hit hit = TechModLogClassifier.classify(
                "[KubeJS Server] ERROR Error in 'startup_scripts/test.js'");
        assertEquals(TechModLogClassifier.TechCategory.KUBEJS_SCRIPT, hit.category());
        assertEquals("kubejs", hit.modId());
    }

    @Test
    void classifiesCreate() {
        TechModLogClassifier.Hit hit = TechModLogClassifier.classify(
                "[ERROR] com.simibubi.create ContinuousOBBCollider contraption stuck");
        assertEquals(TechModLogClassifier.TechCategory.CREATE_CONTRAPTION, hit.category());
    }

    /** LL2 #7: a Netty channel error is not an AE2 grid problem. */
    @Test
    void nettyChannelIsNotAe2() {
        TechModLogClassifier.Hit hit = TechModLogClassifier.classify("[12:00:00] [Netty Epoll Server IO #3/ERROR]: "
                + "io.netty.channel.StacklessClosedChannelException failed to write");
        assertTrue(hit == null || hit.category() != TechModLogClassifier.TechCategory.AE2_GRID);
    }

    @Test
    void appengChannelStillAe2() {
        TechModLogClassifier.Hit hit = TechModLogClassifier.classify("[12:00:00] [Server thread/ERROR] [appeng/]: "
                + "ME network channel limit reached, failed to assign");
        assertEquals(TechModLogClassifier.TechCategory.AE2_GRID, hit.category());
    }
}
