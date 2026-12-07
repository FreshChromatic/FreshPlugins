package github.freshchromatic.chunkrevive.feature.marking;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Marked chunks backed by the {@link MarkStore}. Memory holds only writes that are not yet durable ({@code pending})
 * and a bounded cache of recently read regions, so the footprint does not grow with the number of marks.
 *
 * <p>Readers copy the pending entries before querying the store. A write becomes durable before it leaves
 * {@code pending}, so a reader that raced with it sees the change in at least one of the two sources.
 */
final class MarkIndex {

    private static final int REGION_SHIFT         = 5;
    private static final int MAX_CACHED_REGIONS   = 512;
    private static final int LOCK_STRIPES         = 64;
    private static final int PAGE_SIZE            = 5_000;
    private static final int MAX_CACHED_AREA_SIDE = 4;
    private static final UUID PROBE_UUID          = new UUID(0L, 0L);

    private record RegionKey(String world, int rx, int rz) {}

    private record Pending(MarkedChunk chunk, boolean added) {}

    private record RegionGroup(String world, int rx, int rz, UUID groupId) {}

    private final MarkStore                            store;
    private final Map<MarkedChunk, Pending>            pending = new ConcurrentHashMap<>();
    private final Map<RegionKey, Map<MarkedChunk, MarkedChunk>> regions = new ConcurrentHashMap<>();
    private final Object[]                             stripes = new Object[LOCK_STRIPES];

    MarkIndex(MarkStore store) {
        this.store = store;
        for (int index = 0; index < LOCK_STRIPES; index++) {
            stripes[index] = new Object();
        }
    }

    MarkedChunk get(MarkedChunk position) {
        Pending change = pending.get(position);
        if (change != null) {
            return change.added() ? change.chunk() : null;
        }
        return region(regionOf(position)).get(position);
    }

    MarkedChunk get(String world, int cx, int cz) {
        return get(new MarkedChunk(world, cx, cz, PROBE_UUID, 0));
    }

    boolean contains(String world, int cx, int cz) {
        return get(world, cx, cz) != null;
    }

    /** Returns the existing mark, or null when {@code chunk} was added. */
    MarkedChunk putIfAbsent(MarkedChunk chunk) {
        MarkedChunk existing = get(chunk);
        if (existing != null) {
            return existing;
        }
        pending.put(chunk, new Pending(chunk, true));
        return null;
    }

    /** Returns the removed mark, or null when it was not marked. */
    MarkedChunk remove(MarkedChunk position) {
        MarkedChunk existing = get(position);
        if (existing == null) {
            return null;
        }
        pending.put(existing, new Pending(existing, false));
        return existing;
    }

    void prefetch(Collection<MarkedChunk> chunks) {
        chunks.stream().map(MarkIndex::regionOf).distinct().forEach(this::region);
    }

    void commitAdded(Collection<MarkedChunk> chunks) {
        for (MarkedChunk chunk : chunks) {
            RegionKey key = regionOf(chunk);
            synchronized (stripe(key)) {
                Map<MarkedChunk, MarkedChunk> loaded = regions.get(key);
                if (loaded != null) {
                    loaded.put(chunk, chunk);
                }
                pending.computeIfPresent(chunk, (position, change) -> change.added() ? null : change);
            }
        }
    }

    void commitRemoved(Collection<MarkedChunk> chunks) {
        for (MarkedChunk chunk : chunks) {
            RegionKey key = regionOf(chunk);
            synchronized (stripe(key)) {
                Map<MarkedChunk, MarkedChunk> loaded = regions.get(key);
                if (loaded != null) {
                    loaded.remove(chunk);
                }
                pending.computeIfPresent(chunk, (position, change) -> change.added() ? change : null);
            }
        }
    }

    void rollbackAdded(Collection<MarkedChunk> chunks) {
        chunks.forEach(chunk -> pending.computeIfPresent(chunk, (position, change) -> change.added() ? null : change));
    }

    void rollbackRemoved(Collection<MarkedChunk> chunks) {
        chunks.forEach(chunk -> pending.computeIfPresent(chunk, (position, change) -> change.added() ? change : null));
    }

    /** Forgets everything about a world after its marks were deleted from the store. */
    void clearWorld(String world) {
        pending.keySet().removeIf(chunk -> chunk.world().equals(world));
        regions.keySet().removeIf(key -> key.world().equals(world));
    }

    List<MarkedChunk> findInArea(String world, int minCx, int maxCx, int minCz, int maxCz) {
        if (minCx > maxCx || minCz > maxCz) {
            return List.of();
        }
        Predicate<MarkedChunk> inScope = chunk -> chunk.world().equals(world) && chunk.cx() >= minCx
            && chunk.cx() <= maxCx && chunk.cz() >= minCz && chunk.cz() <= maxCz;
        Map<MarkedChunk, Pending> changes = snapshot(inScope);
        List<MarkedChunk> stored = usesRegionCache(minCx, maxCx, minCz, maxCz)
            ? storedFromRegions(world, minCx, maxCx, minCz, maxCz)
            : store.findInArea(world, minCx, maxCx, minCz, maxCz);
        return merge(stored, changes);
    }

    List<MarkedChunk> findByStructureGroup(UUID groupId) {
        Map<MarkedChunk, Pending> changes = snapshot(chunk -> groupId.equals(chunk.structureGroupId()));
        return merge(store.findByStructureGroup(groupId), changes);
    }

    MarkCounts counts() {
        Map<MarkedChunk, Pending> changes = Map.copyOf(pending);
        MarkCounts counts = store.counts();
        for (Pending change : changes.values()) {
            counts = counts.plus(change.chunk(), change.added() ? 1 : -1);
        }
        return counts;
    }

    /**
     * Counts marks per region. Without {@code splitStructures} every mark is reported with a null structure group,
     * which avoids reading the structure column of every row.
     */
    List<MarkRegionCount> regionCounts(boolean splitStructures) {
        Map<MarkedChunk, Pending> changes = Map.copyOf(pending);
        Map<RegionGroup, Long> totals = new HashMap<>();
        for (MarkRegionCount count : store.regionCounts()) {
            totals.merge(new RegionGroup(count.world(), count.regionX(), count.regionZ(), null), count.chunks(),
                Long::sum);
        }
        for (Pending change : changes.values()) {
            MarkedChunk chunk = change.chunk();
            totals.merge(new RegionGroup(chunk.world(), chunk.cx() >> REGION_SHIFT, chunk.cz() >> REGION_SHIFT, null),
                change.added() ? 1L : -1L, Long::sum);
        }
        if (splitStructures) {
            for (MarkRegionCount count : store.structureRegionCounts()) {
                moveToStructure(totals, count.world(), count.regionX(), count.regionZ(), count.structureGroupId(),
                    count.chunks());
            }
            for (Pending change : changes.values()) {
                MarkedChunk chunk = change.chunk();
                if (chunk.structureGroupId() != null) {
                    moveToStructure(totals, chunk.world(), chunk.cx() >> REGION_SHIFT, chunk.cz() >> REGION_SHIFT,
                        chunk.structureGroupId(), change.added() ? 1L : -1L);
                }
            }
        }
        return totals.entrySet()
            .stream()
            .filter(entry -> entry.getValue() > 0)
            .map(entry -> new MarkRegionCount(entry.getKey().world(), entry.getKey().rx(), entry.getKey().rz(),
                entry.getKey().groupId(), entry.getValue()))
            .toList();
    }

    private static void moveToStructure(Map<RegionGroup, Long> totals, String world, int rx, int rz, UUID groupId,
        long chunks) {
        totals.merge(new RegionGroup(world, rx, rz, groupId), chunks, Long::sum);
        totals.merge(new RegionGroup(world, rx, rz, null), -chunks, Long::sum);
    }

    long countForWorld(String world) {
        Map<MarkedChunk, Pending> changes = snapshot(chunk -> chunk.world().equals(world));
        long count = store.countForWorld(world);
        for (Pending change : changes.values()) {
            count += change.added() ? 1 : -1;
        }
        return count;
    }

    /** Lazily pages through the store; the stream holds no database resources between pages. */
    Stream<MarkedChunk> stream() {
        Map<MarkedChunk, Pending> changes = Map.copyOf(pending);
        Iterator<MarkedChunk> stored = new PagedIterator(changes);
        Iterator<MarkedChunk> added = changes.values()
            .stream()
            .filter(Pending::added)
            .map(Pending::chunk)
            .iterator();
        Iterator<MarkedChunk> all = new Iterator<>() {

            @Override
            public boolean hasNext() {
                return stored.hasNext() || added.hasNext();
            }

            @Override
            public MarkedChunk next() {
                return stored.hasNext() ? stored.next() : added.next();
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(all, Spliterator.DISTINCT
            | Spliterator.NONNULL), false);
    }

    private final class PagedIterator implements Iterator<MarkedChunk> {

        private final Map<MarkedChunk, Pending> changes;
        private Iterator<MarkedChunk>           page = List.<MarkedChunk>of().iterator();
        private MarkedChunk                     last;
        private boolean                         exhausted;
        private MarkedChunk                     next;

        private PagedIterator(Map<MarkedChunk, Pending> changes) {
            this.changes = changes;
        }

        @Override
        public boolean hasNext() {
            while (next == null) {
                if (!page.hasNext() && !loadPage()) {
                    return false;
                }
                MarkedChunk candidate = page.next();
                Pending change = changes.get(candidate);
                if (change == null || change.added()) {
                    next = candidate;
                }
            }
            return true;
        }

        @Override
        public MarkedChunk next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            MarkedChunk result = next;
            next = null;
            return result;
        }

        private boolean loadPage() {
            if (exhausted) {
                return false;
            }
            List<MarkedChunk> loaded = store.page(last, PAGE_SIZE);
            if (loaded.size() < PAGE_SIZE) {
                exhausted = true;
            }
            if (loaded.isEmpty()) {
                return false;
            }
            last = loaded.get(loaded.size() - 1);
            page = loaded.iterator();
            return true;
        }
    }

    private static boolean usesRegionCache(int minCx, int maxCx, int minCz, int maxCz) {
        int regionsX = (maxCx >> REGION_SHIFT) - (minCx >> REGION_SHIFT) + 1;
        int regionsZ = (maxCz >> REGION_SHIFT) - (minCz >> REGION_SHIFT) + 1;
        return regionsX <= MAX_CACHED_AREA_SIDE && regionsZ <= MAX_CACHED_AREA_SIDE;
    }

    private List<MarkedChunk> storedFromRegions(String world, int minCx, int maxCx, int minCz, int maxCz) {
        List<MarkedChunk> stored = new ArrayList<>();
        for (int rx = minCx >> REGION_SHIFT; rx <= maxCx >> REGION_SHIFT; rx++) {
            for (int rz = minCz >> REGION_SHIFT; rz <= maxCz >> REGION_SHIFT; rz++) {
                for (MarkedChunk chunk : region(new RegionKey(world, rx, rz)).values()) {
                    if (chunk.cx() >= minCx && chunk.cx() <= maxCx && chunk.cz() >= minCz && chunk.cz() <= maxCz) {
                        stored.add(chunk);
                    }
                }
            }
        }
        return stored;
    }

    private Map<MarkedChunk, Pending> snapshot(Predicate<MarkedChunk> inScope) {
        Map<MarkedChunk, Pending> changes = new HashMap<>();
        for (Pending change : pending.values()) {
            if (inScope.test(change.chunk())) {
                changes.put(change.chunk(), change);
            }
        }
        return changes;
    }

    private static List<MarkedChunk> merge(List<MarkedChunk> stored, Map<MarkedChunk, Pending> changes) {
        Map<MarkedChunk, MarkedChunk> result = new HashMap<>();
        for (MarkedChunk chunk : stored) {
            Pending change = changes.get(chunk);
            if (change == null || change.added()) {
                result.put(chunk, chunk);
            }
        }
        for (Pending change : changes.values()) {
            if (change.added()) {
                result.put(change.chunk(), change.chunk());
            }
        }
        return List.copyOf(result.values());
    }

    private Map<MarkedChunk, MarkedChunk> region(RegionKey key) {
        Map<MarkedChunk, MarkedChunk> cached = regions.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (stripe(key)) {
            cached = regions.get(key);
            if (cached != null) {
                return cached;
            }
            int minCx = key.rx() << REGION_SHIFT;
            int minCz = key.rz() << REGION_SHIFT;
            int span = (1 << REGION_SHIFT) - 1;
            Map<MarkedChunk, MarkedChunk> loaded = new ConcurrentHashMap<>();
            for (MarkedChunk chunk : store.findInArea(key.world(), minCx, minCx + span, minCz, minCz + span)) {
                loaded.put(chunk, chunk);
            }
            if (regions.size() >= MAX_CACHED_REGIONS) {
                evict();
            }
            regions.put(key, loaded);
            return loaded;
        }
    }

    private void evict() {
        Iterator<RegionKey> keys = regions.keySet().iterator();
        for (int removed = 0; removed < MAX_CACHED_REGIONS / 4 && keys.hasNext(); removed++) {
            keys.next();
            keys.remove();
        }
    }

    private Object stripe(RegionKey key) {
        return stripes[Math.floorMod(key.hashCode(), LOCK_STRIPES)];
    }

    private static RegionKey regionOf(MarkedChunk chunk) {
        return new RegionKey(chunk.world(), chunk.cx() >> REGION_SHIFT, chunk.cz() >> REGION_SHIFT);
    }
}
