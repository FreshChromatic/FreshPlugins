package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.chunkrevive.feature.marking.MarkRegionCount;
import github.freshchromatic.chunkrevive.feature.marking.MarkedChunk;
import github.freshchromatic.freshlib.database.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkRegionCountTest {

    @Test
    void groupsMarksByFlooredRegionAndStructureGroup(@TempDir Path directory) {
        var database = new SqliteDatabase(directory.resolve("regions.db").toString());
        assertTrue(database.connect());
        try {
            var repository = new PersistenceRepository(database);
            repository.init();
            var group = UUID.randomUUID();
            var actor = UUID.randomUUID();
            repository.markBatch(List.of(
                new MarkedChunk("world", 0, 0, actor, 1),
                new MarkedChunk("world", 31, 31, actor, 1),
                new MarkedChunk("world", -1, -1, actor, 1),
                new MarkedChunk("world", -32, -33, actor, 1),
                new MarkedChunk("world", 32, 0, actor, 1, group, false),
                new MarkedChunk("nether", 0, 0, actor, 1)));

            var counts = repository.regionCounts();

            assertEquals(5, counts.size());
            assertTrue(counts.contains(new MarkRegionCount("world", 0, 0, null, 2)));
            assertTrue(counts.contains(new MarkRegionCount("world", -1, -1, null, 1)));
            assertTrue(counts.contains(new MarkRegionCount("world", -1, -2, null, 1)));
            assertTrue(counts.contains(new MarkRegionCount("world", 1, 0, null, 1)));
            assertTrue(counts.contains(new MarkRegionCount("nether", 0, 0, null, 1)));
            assertEquals(List.of(new MarkRegionCount("world", 1, 0, group, 1)), repository.structureRegionCounts());
        } finally {
            database.close();
        }
    }
}
