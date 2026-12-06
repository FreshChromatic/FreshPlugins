package github.freshchromatic.chunkrevive.feature.marking;

import github.freshchromatic.chunkrevive.infrastructure.persistence.PersistenceRepository;
import github.freshchromatic.freshlib.database.SqliteDatabase;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkIndexTest {

    private static final UUID ACTOR = UUID.randomUUID();

    private SqliteDatabase       database;
    private PersistenceRepository repository;
    private MarkIndex            index;

    @BeforeEach
    void open(@TempDir Path directory) {
        database = new SqliteDatabase(directory.resolve("marks.db").toString());
        assertTrue(database.connect());
        repository = new PersistenceRepository(database);
        repository.init();
        index = new MarkIndex(repository);
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void storedMarksAreFoundWithoutLoadingEverything() {
        repository.markBatch(List.of(mark("world", 1, 2), mark("world", 40, -33), mark("other", 1, 2)));

        assertNotNull(index.get("world", 1, 2));
        assertNotNull(index.get("world", 40, -33));
        assertNull(index.get("world", 2, 2));
        assertEquals(List.of(mark("world", 1, 2)), index.findInArea("world", 0, 5, 0, 5));
        assertEquals(2, index.findInArea("world", -100, 100, -100, 100).size());
    }

    @Test
    void pendingAddIsVisibleBeforeAndAfterItBecomesDurable() {
        MarkedChunk chunk = mark("world", 3, 4);

        assertNull(index.putIfAbsent(chunk));

        assertTrue(index.contains("world", 3, 4));
        assertEquals(List.of(chunk), index.findInArea("world", 0, 10, 0, 10));
        assertEquals(new MarkCounts(1, 0), index.counts());

        repository.markBatch(List.of(chunk));
        index.commitAdded(List.of(chunk));

        assertTrue(index.contains("world", 3, 4));
        assertEquals(List.of(chunk), index.findInArea("world", 0, 10, 0, 10));
        assertEquals(1, index.counts().total());
    }

    @Test
    void pendingRemoveHidesTheStoredMarkUntilCommitted() {
        MarkedChunk chunk = mark("world", 3, 4);
        repository.markBatch(List.of(chunk));

        assertEquals(chunk, index.remove(chunk));

        assertFalse(index.contains("world", 3, 4));
        assertTrue(index.findInArea("world", 0, 10, 0, 10).isEmpty());
        assertEquals(0, index.counts().total());

        index.rollbackRemoved(List.of(chunk));
        assertTrue(index.contains("world", 3, 4));

        index.remove(chunk);
        repository.unmarkBatch(List.of(chunk));
        index.commitRemoved(List.of(chunk));
        assertFalse(index.contains("world", 3, 4));
    }

    @Test
    void rolledBackAddDisappears() {
        MarkedChunk chunk = mark("world", 3, 4);
        index.putIfAbsent(chunk);

        index.rollbackAdded(List.of(chunk));

        assertFalse(index.contains("world", 3, 4));
    }

    @Test
    void cachedRegionStaysCoherentWhenMarksChange() {
        MarkedChunk first = mark("world", 3, 4);
        repository.markBatch(List.of(first));
        assertNotNull(index.get("world", 3, 4));

        MarkedChunk second = mark("world", 5, 6);
        index.putIfAbsent(second);
        repository.markBatch(List.of(second));
        index.commitAdded(List.of(second));
        index.remove(first);
        repository.unmarkBatch(List.of(first));
        index.commitRemoved(List.of(first));

        assertFalse(index.contains("world", 3, 4));
        assertTrue(index.contains("world", 5, 6));
    }

    @Test
    void structureGroupQueryMergesStoredAndPendingMarks() {
        UUID group = UUID.randomUUID();
        MarkedChunk stored = new MarkedChunk("world", 1, 1, ACTOR, 1, group);
        MarkedChunk pending = new MarkedChunk("world", 2, 1, ACTOR, 1, group);
        repository.markBatch(List.of(stored, mark("world", 9, 9)));
        index.putIfAbsent(pending);

        assertEquals(2, index.findByStructureGroup(group).size());
        assertEquals(new MarkCounts(3, 2), index.counts());
    }

    @Test
    void streamPagesThroughEveryMarkOnce() {
        List<MarkedChunk> all = new ArrayList<>();
        for (int x = 0; x < 5_200; x++) {
            all.add(mark("world", x, x % 7));
        }
        repository.markBatch(all);
        MarkedChunk removed = all.get(10);
        index.remove(removed);
        MarkedChunk added = mark("world", 9_000, 0);
        index.putIfAbsent(added);

        List<MarkedChunk> streamed = index.stream().toList();

        assertEquals(5_200, streamed.size());
        assertFalse(streamed.contains(removed));
        assertTrue(streamed.contains(added));
        assertEquals(streamed.size(), streamed.stream().collect(Collectors.toSet()).size());
    }

    @Test
    void worldResetForgetsPendingAndCachedMarks() {
        repository.markBatch(List.of(mark("world", 1, 1), mark("other", 1, 1)));
        assertNotNull(index.get("world", 1, 1));
        index.putIfAbsent(mark("world", 2, 2));

        assertEquals(2, index.countForWorld("world"));
        repository.deleteAllForWorld("world");
        index.clearWorld("world");

        assertFalse(index.contains("world", 1, 1));
        assertFalse(index.contains("world", 2, 2));
        assertTrue(index.contains("other", 1, 1));
    }

    @Test
    void largeAreasBypassTheRegionCache() {
        repository.markBatch(List.of(mark("world", -500, -500), mark("world", 500, 500)));

        List<MarkedChunk> found = index.findInArea("world", -600, 600, -600, 600);

        assertEquals(List.of(-500, 500), found.stream().map(MarkedChunk::cx).sorted(Comparator.naturalOrder()).toList());
    }


    private static MarkedChunk mark(String world, int cx, int cz) {
        return new MarkedChunk(world, cx, cz, ACTOR, 1);
    }
}
