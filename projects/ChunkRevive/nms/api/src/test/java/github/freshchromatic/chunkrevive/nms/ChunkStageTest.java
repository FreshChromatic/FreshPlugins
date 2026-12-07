package github.freshchromatic.chunkrevive.nms;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ChunkStageTest {

    @Test
    void persistedStatusesMapToTheirGenerationStage() {
        assertEquals(ChunkStage.FULL, ChunkStage.persisted("minecraft:full"));
        assertEquals(ChunkStage.STRUCTURE_STARTS, ChunkStage.persisted("minecraft:structure_starts"));
        assertEquals(ChunkStage.EMPTY, ChunkStage.persisted("minecraft:empty"));
    }

    @Test
    void initializeLightIsAtLeastAsAdvancedAsFeatures() {
        var stage = ChunkStage.persisted("minecraft:initialize_light");

        assertEquals(ChunkStage.FEATURES, stage);
        assertFalse(stage.isBefore(ChunkStage.STRUCTURE_STARTS));
    }
}
