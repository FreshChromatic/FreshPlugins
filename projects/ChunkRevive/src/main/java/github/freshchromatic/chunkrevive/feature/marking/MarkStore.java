package github.freshchromatic.chunkrevive.feature.marking;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Persistence port for marked chunks. */
public interface MarkStore {

    boolean mark(MarkedChunk chunk);

    void markBatch(Collection<MarkedChunk> chunks);

    boolean unmark(String world, int cx, int cz);

    void unmarkBatch(Collection<MarkedChunk> chunks);

    List<MarkedChunk> findInArea(String world, int minCx, int maxCx, int minCz, int maxCz);

    List<MarkedChunk> findByStructureGroup(UUID groupId);

    /** Returns up to {@code limit} marks ordered by (world, cx, cz), strictly after {@code after} when given. */
    List<MarkedChunk> page(@Nullable MarkedChunk after, int limit);

    MarkCounts counts();

    /** Counts every stored mark per anvil region; the structure group of the results is always null. */
    List<MarkRegionCount> regionCounts();

    /** Counts only the stored marks that belong to a structure group, per anvil region and group. */
    List<MarkRegionCount> structureRegionCounts();

    long countForWorld(String world);

    void deleteAllForWorld(String world);
}
