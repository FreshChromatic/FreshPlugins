package github.freshchromatic.chunkrevive.feature.reset;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeletionFenceTest {

    @Test
    void playerAreaUsesSafetyPaddingWhileHolderAreaStaysNearGeneration() {
        var fence = DeletionFence.around(-90, -90, -720, -720, 8, 12);

        assertEquals(-110, fence.players().minX());
        assertEquals(-70, fence.players().maxX());
        assertEquals(-100, fence.holders().minX());
        assertEquals(-80, fence.holders().maxX());
    }

    @Test
    void holderOutsideGenerationReachIsNotBlocking() {
        var fence = DeletionFence.around(-90, -90, -720, -720, 8, 12);

        assertFalse(fence.holders().contains(-113, -699));
        assertTrue(fence.holders().contains(-98, -712));
    }

    @Test
    void negativeSafetyPaddingIsIgnored() {
        var fence = DeletionFence.around(0, 0, 0, 0, 8, -5);

        assertEquals(-8, fence.players().minX());
    }
}
