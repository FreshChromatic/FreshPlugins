package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.nms.ChunkArea;

import github.freshchromatic.chunkrevive.config.PluginConfig;
import github.freshchromatic.chunkrevive.feature.marking.MarkRegionCount;
import github.freshchromatic.chunkrevive.feature.marking.MarkRegistry;
import github.freshchromatic.chunkrevive.feature.marking.MarkedChunk;
import github.freshchromatic.chunkrevive.feature.structure.StructureGroup;
import github.freshchromatic.chunkrevive.feature.structure.StructureRegistry;
import github.freshchromatic.chunkrevive.config.WorldAccessPolicy;
import github.freshchromatic.freshlib.util.Logging;
import net.kyori.adventure.audience.Audience;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Reusable regeneration, deletion-target selection and reset-strategy workflows. */
public final class ResetService {

    public enum QueueStatus {
        QUEUED, EMPTY, REGEN_BUSY, WORLD_NOT_ALLOWED, WORLD_NOT_FOUND, CLAIM_BLOCKED
    }

    public enum RegenScope {
        CHUNKS, STRUCTURES, ALL
    }

    public enum StructureTargetStatus {
        READY, NOT_FOUND, EMPTY, CLAIM_BLOCKED
    }

    public enum StreamedMode {
        DELETE_MARKED, RESET_STRATEGY
    }

    public record BulkResetResult(QueueStatus status, ResetStrategyPlanner.Plan plan) {}

    /** The regions of a world-wide operation, resolved up front so marks can be loaded batch by batch. */
    public record StreamedSelection(StreamedMode mode, RegenScope scope, String world,
        List<ResetStrategyPlanner.RegionTarget> regions, long chunkCount) {

        public StreamedSelection {
            regions = List.copyOf(regions);
        }

        public boolean isEmpty() {
            return regions.isEmpty();
        }
    }

    public record StructureDeletionTarget(StructureTargetStatus status, StructureGroup group,
        List<MarkedChunk> chunks) {}

    private static final ResetStrategyPlanner.Plan EMPTY_PLAN = new ResetStrategyPlanner.Plan(List.of(), List.of(),
        List.of());

    private final MarkRegistry           markRegistry;
    private final StructureRegistry      structureRegistry;
    private final WorldAccessPolicy      worldAccessPolicy;
    private final DeletionService        deletionService;
    private final Supplier<PluginConfig> config;
    private final Executor               stateExecutor;

    private final AtomicBoolean streamedRunning = new AtomicBoolean();

    public ResetService(MarkRegistry markRegistry, StructureRegistry structureRegistry,
        WorldAccessPolicy worldAccessPolicy, DeletionService deletionService, Supplier<PluginConfig> config,
        Executor stateExecutor) {
        this.markRegistry = markRegistry;
        this.structureRegistry = structureRegistry;
        this.worldAccessPolicy = worldAccessPolicy;
        this.deletionService = deletionService;
        this.config = config;
        this.stateExecutor = stateExecutor;
    }

    public boolean isWorldAllowed(String world) {
        return worldAccessPolicy.isAllowed(world, WorldAccessPolicy.Scope.REGEN);
    }

    public int confirmationTimeoutSeconds() {
        return config.get().safety.confirmTimeoutSeconds;
    }

    public boolean regenerationQueueRunning() {
        return markRegistry.getRegenerationQueue().isRunning();
    }

    public boolean bulkResetRequiresConfirmation(ResetStrategyPlanner.Plan plan, int targetCount) {
        return plan.requiresConfirmation(targetCount, config.get().safety.bulkRegenConfirmThresholdChunks);
    }

    public boolean bulkRegenerationRequiresConfirmation(int targetCount) {
        return targetCount > config.get().safety.bulkRegenConfirmThresholdChunks;
    }

    public Optional<UUID> structureGroupAt(String world, int cx, int cz) {
        return markRegistry.find(world, cx, cz).map(MarkedChunk::structureGroupId);
    }

    public Optional<StructureGroup> structureGroup(UUID groupId) {
        return structureRegistry == null ? Optional.empty() : structureRegistry.getGroup(groupId);
    }

    public List<MarkedChunk> markedChunksInStructure(UUID groupId) {
        return markRegistry.findByStructureGroup(groupId);
    }

    private ChunkArea structureContextBounds(String world, int cx, int cz) {
        if (structureRegistry == null) {
            return null;
        }
        return structureGroupAt(world, cx, cz)
            .flatMap(structureRegistry::getGroup)
            .map(group -> new ChunkArea(
            group.minChunkX(), group.maxChunkX(), group.minChunkZ(), group.maxChunkZ()))
            .orElse(null);
    }

    public boolean exceedsInMemoryLimit() {
        return markRegistry.counts().total() > config.get().safety.maxInMemoryTargets;
    }

    public int inMemoryLimit() {
        return config.get().safety.maxInMemoryTargets;
    }

    public boolean streamedRunning() {
        return streamedRunning.get();
    }

    /** Aggregates marks per region in the database, so the full mark list is neither read nor held in memory. */
    public StreamedSelection scanStreamed(StreamedMode mode, RegenScope scope, String world) {
        Set<ResetStrategyPlanner.RegionTarget> regions = new LinkedHashSet<>();
        long chunks = 0;
        boolean splitStructures = mode == StreamedMode.RESET_STRATEGY && (scope != RegenScope.ALL
            || hasBlockedStructure());
        for (MarkRegionCount count : markRegistry.regionCounts(splitStructures)) {
            if (!streamedCountMatches(mode, scope, world, count)) {
                continue;
            }
            chunks += count.chunks();
            regions.add(new ResetStrategyPlanner.RegionTarget(count.world(), new AnvilRegionPos(count.regionX(),
                count.regionZ())));
        }
        return new StreamedSelection(mode, scope, world, List.copyOf(regions), chunks);
    }

    private boolean hasBlockedStructure() {
        return structureRegistry != null && structureRegistry.getAllGroups().stream().anyMatch(StructureGroup::blocked);
    }

    private boolean streamedCountMatches(StreamedMode mode, RegenScope scope, String world, MarkRegionCount count) {
        if (!isWorldAllowed(count.world())) {
            return false;
        }
        if (mode == StreamedMode.DELETE_MARKED) {
            return world == null || count.world().equals(world);
        }
        return matchesScope(count.structureGroupId(), scope) && isStructureAvailable(count.structureGroupId());
    }

    public boolean streamedResetRequiresConfirmation(StreamedSelection selection) {
        var strategy = config.get().resetStrategy;
        boolean mayDelete = Stream.of(strategy.defaultMethodEnum(), strategy.eligibleRegionMethodEnum(),
            strategy.incompleteRegionMethodEnum())
            .anyMatch(method -> method == ResetMethod.DELETE_CHUNK || method == ResetMethod.DELETE_REGION);
        return mayDelete || selection.chunkCount() > config.get().safety.bulkRegenConfirmThresholdChunks;
    }

    /** Returns false when another streamed operation is still feeding the deletion queue. */
    public boolean startStreamed(Audience sender, StreamedSelection selection) {
        if (!streamedRunning.compareAndSet(false, true)) {
            return false;
        }
        var filter = streamedFilter(selection.mode(), selection.scope(), selection.world());
        var runner = new StreamedResetRunner(selection.regions(), deletionService,
            target -> markRegistry.findInArea(target.world(), target.region().minChunkX(),
                target.region().maxChunkX(), target.region().minChunkZ(), target.region().maxChunkZ())
                .stream()
                .filter(filter)
                .toList(),
            chunks -> streamedPlan(selection.mode(), chunks), plan -> executeStreamedPlan(sender, plan),
            () -> config.get().deletion.feedRegionsPerBatch, () -> config.get().deletion.feedLowWaterJobs);
        Thread.ofVirtual().name("cr-streamed-reset").start(() -> {
            try {
                runner.run();
            } finally {
                streamedRunning.set(false);
            }
        });
        return true;
    }

    private Predicate<MarkedChunk> streamedFilter(StreamedMode mode, RegenScope scope, String world) {
        if (mode == StreamedMode.DELETE_MARKED) {
            return chunk -> isWorldAllowed(chunk.world()) && (world == null || chunk.world().equals(world));
        }
        return chunk -> matchesScope(chunk.structureGroupId(), scope) && isStructureAvailable(chunk.structureGroupId())
            && isWorldAllowed(chunk.world());
    }

    private ResetStrategyPlanner.Plan streamedPlan(StreamedMode mode, List<MarkedChunk> chunks) {
        if (mode == StreamedMode.DELETE_MARKED) {
            return new ResetStrategyPlanner.Plan(List.of(), chunks, List.of());
        }
        return previewResetBulk(chunks);
    }

    private QueueStatus executeStreamedPlan(Audience sender, ResetStrategyPlanner.Plan plan) {
        Audience audience = plan.regenerateChunks().isEmpty() ? Audience.empty() : sender;
        return CompletableFuture.supplyAsync(() -> executePlan(audience, plan).status(), stateExecutor).join();
    }

    public StructureDeletionTarget structureDeletionTarget(World world, int cx, int cz) {
        UUID groupId = structureGroupAt(world.getName(), cx, cz).orElse(null);
        StructureGroup group = groupId == null || structureRegistry == null ? null
            : structureRegistry.getGroup(groupId).orElse(null);
        if (group == null) {
            return new StructureDeletionTarget(StructureTargetStatus.NOT_FOUND, null, List.of());
        }
        List<MarkedChunk> chunks = markedChunksInStructure(groupId);
        if (chunks.isEmpty()) {
            return new StructureDeletionTarget(StructureTargetStatus.EMPTY, group, chunks);
        }
        if (chunks.stream().anyMatch(chunk -> markRegistry.getLandProtection().hasClaim(world, chunk.cx(),
            chunk.cz()))) {
            return new StructureDeletionTarget(StructureTargetStatus.CLAIM_BLOCKED, group, chunks);
        }
        return new StructureDeletionTarget(StructureTargetStatus.READY, group, chunks);
    }

    public QueueStatus queueChunkDelete(Audience sender, World world, int cx, int cz) {
        if (!isWorldAllowed(world.getName())) {
            return QueueStatus.WORLD_NOT_ALLOWED;
        }
        if (markRegistry.getLandProtection().hasClaim(world, cx, cz)) {
            return QueueStatus.CLAIM_BLOCKED;
        }
        deletionService.queueChunk(sender, world.getName(), cx, cz);
        return QueueStatus.QUEUED;
    }

    public QueueStatus resetSingle(Audience sender, MarkedChunk chunk) {
        ResetMethod method = resetMethodFor(chunk);
        if (method == ResetMethod.DELETE_REGION) {
            AnvilRegionPos region = AnvilRegionPos.fromChunk(chunk.cx(), chunk.cz());
            deletionService.queueRegion(sender, chunk.world(), region.x(), region.z());
            return QueueStatus.QUEUED;
        }
        if (method == ResetMethod.DELETE_CHUNK) {
            World world = Bukkit.getWorld(chunk.world());
            return world == null ? QueueStatus.WORLD_NOT_FOUND
                : queueChunkDelete(sender, world, chunk.cx(), chunk.cz());
        }
        return regenerateSingle(sender, chunk);
    }

    /** Resolves the configured reset strategy without starting any work. */
    public ResetMethod resetMethodFor(MarkedChunk chunk) {
        var strategy = config.get().resetStrategy;
        AnvilRegionPos region = AnvilRegionPos.fromChunk(chunk.cx(), chunk.cz());
        var regionTarget = new ResetStrategyPlanner.RegionTarget(chunk.world(), region);
        boolean completeAndSafe = hasCompleteMarkedRegion(regionTarget) && isSafeCompleteRegion(regionTarget);
        return ResetStrategyPlanner.resolve(completeAndSafe ? strategy.eligibleRegionMethodEnum()
            : strategy.incompleteRegionMethodEnum(), strategy.defaultMethodEnum(), completeAndSafe);
    }

    /** Regenerates one chunk regardless of reset-strategy configuration. */
    public QueueStatus regenerateSingle(Audience sender, MarkedChunk chunk) {
        ChunkArea structureBounds = structureContextBounds(chunk.world(), chunk.cx(), chunk.cz());
        markRegistry.getRegenerationService()
            .regenChunk(sender, chunk, structureBounds)
            .whenComplete((ignored,
            failure) -> {
                if (failure == null) {
                    markRegistry.onChunkRegenComplete(chunk.world(), chunk.cx(), chunk.cz(), stateExecutor).exceptionally(
                        persistenceFailure -> {
                            Logging.logger().severe("Failed to persist mark removal after regeneration", persistenceFailure);
                            return null;
                        });
                }
            });
        return QueueStatus.QUEUED;
    }

    public ResetStrategyPlanner.Plan previewResetBulk(Collection<MarkedChunk> targets) {
        var strategy = config.get().resetStrategy;
        return ResetStrategyPlanner.plan(targets, strategy.defaultMethodEnum(), strategy.eligibleRegionMethodEnum(),
            strategy.incompleteRegionMethodEnum(), this::isSafeCompleteRegion);
    }

    public BulkResetResult resetBulk(Audience sender, Collection<MarkedChunk> targets) {
        var plan = previewResetBulk(targets);
        return executePlan(sender, plan);
    }

    public BulkResetResult resetBulk(Audience sender, ResetStrategyPlanner.Plan plan) {
        return executePlan(sender, plan);
    }

    /** Regenerates every target regardless of reset-strategy configuration. */
    public BulkResetResult regenerateBulk(Audience sender, Collection<MarkedChunk> targets) {
        List<MarkedChunk> chunks = List.copyOf(targets);
        var plan = new ResetStrategyPlanner.Plan(List.of(), List.of(), chunks);
        return executePlan(sender, plan);
    }

    private BulkResetResult executePlan(Audience sender, ResetStrategyPlanner.Plan plan) {
        if (plan.isEmpty()) {
            return new BulkResetResult(QueueStatus.EMPTY, plan);
        }
        Runnable queueDeletions = () -> queueDeletions(sender, plan);
        if (plan.regenerateChunks().isEmpty()) {
            queueDeletions.run();
            return new BulkResetResult(QueueStatus.QUEUED, plan);
        }
        boolean started = markRegistry.getRegenerationQueue().start(plan.regenerateChunks(), sender,
            completed -> markRegistry.onChunksRegenComplete(completed, stateExecutor).whenComplete((ignored,
                failure) -> {
                    if (failure != null) {
                        Logging.logger().severe("Failed to persist mark removals after regeneration", failure);
                    }
                }), queueDeletions);
        if (!started) {
            return new BulkResetResult(QueueStatus.REGEN_BUSY, plan);
        }
        return new BulkResetResult(QueueStatus.QUEUED, plan);
    }

    private void queueDeletions(Audience sender, ResetStrategyPlanner.Plan plan) {
        if (!plan.deleteRegions().isEmpty()) {
            Map<String, List<AnvilRegionPos>> byWorld = new LinkedHashMap<>();
            for (var region : plan.deleteRegions()) {
                byWorld.computeIfAbsent(region.world(), ignored -> new ArrayList<>()).add(region.region());
            }
            deletionService.queueRegions(sender, byWorld);
        }
        if (!plan.deleteChunks().isEmpty()) {
            deletionService.queueChunks(sender, plan.deleteChunks());
        }
    }

    public Map<String, Set<AnvilRegionPos>> completeMarkedRegions() {
        Map<String, Map<AnvilRegionPos, Long>> counts = markRegistry.streamMarked()
            .filter(chunk -> isWorldAllowed(chunk.world()))
            .collect(Collectors.groupingBy(MarkedChunk::world,
                Collectors.groupingBy(chunk -> AnvilRegionPos.fromChunk(chunk.cx(), chunk.cz()), Collectors.counting())));
        Map<String, Set<AnvilRegionPos>> regions = new HashMap<>();
        counts.forEach((world, regionCounts) -> {
            Set<AnvilRegionPos> complete = regionCounts.entrySet()
                .stream()
                .filter(entry -> entry.getValue() == (long) AnvilRegionPos.WIDTH * AnvilRegionPos.WIDTH)
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
            if (!complete.isEmpty()) {
                regions.put(world, complete);
            }
        });
        return regions;
    }

    public List<MarkedChunk> regenerationTargets(RegenScope scope) {
        return markRegistry.streamMarked()
            .filter(streamedFilter(StreamedMode.RESET_STRATEGY, scope, null))
            .toList();
    }

    private boolean matchesScope(UUID structureGroupId, RegenScope scope) {
        return switch (scope) {
            case CHUNKS -> structureGroupId == null;
            case STRUCTURES -> structureGroupId != null;
            case ALL -> true;
        };
    }

    private boolean isStructureAvailable(UUID structureGroupId) {
        if (structureGroupId == null || structureRegistry == null) {
            return true;
        }
        return structureRegistry.getGroup(structureGroupId).map(group -> !group.blocked()).orElse(true);
    }

    private boolean hasCompleteMarkedRegion(ResetStrategyPlanner.RegionTarget target) {
        AnvilRegionPos region = target.region();
        long count = markRegistry.findInArea(target.world(), region.minChunkX(), region.maxChunkX(),
            region.minChunkZ(), region.maxChunkZ()).size();
        return count == (long) AnvilRegionPos.WIDTH * AnvilRegionPos.WIDTH;
    }

    private boolean isSafeCompleteRegion(ResetStrategyPlanner.RegionTarget target) {
        if (!isWorldAllowed(target.world())) {
            return false;
        }
        World world = Bukkit.getWorld(target.world());
        if (world == null || deletionService.regionHasResidence(world, target.region())) {
            return false;
        }
        if (structureRegistry == null) {
            return true;
        }
        AnvilRegionPos region = target.region();
        return structureRegistry.getAllGroups()
            .stream()
            .noneMatch(group -> group.blocked() && group.world().equals(target.world()) && group.maxChunkX() >= region.minChunkX() && group.minChunkX() <= region.maxChunkX()
            && group.maxChunkZ() >= region.minChunkZ() && group.minChunkZ() <= region.maxChunkZ());
    }
}
