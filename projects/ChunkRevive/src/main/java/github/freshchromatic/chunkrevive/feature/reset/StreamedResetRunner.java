package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.feature.marking.MarkedChunk;
import github.freshchromatic.freshlib.util.Logging;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Walks a pre-computed list of Anvil regions, loading each region's marks from the database only when the deletion
 * queue has room. This keeps memory and queue size proportional to one batch instead of to every mark in the world.
 */
final class StreamedResetRunner implements Runnable {

    private static final long CAPACITY_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(500L);
    private static final long REGEN_BUSY_POLL_NANOS = TimeUnit.SECONDS.toNanos(2L);

    private final List<ResetStrategyPlanner.RegionTarget>                       regions;
    private final DeletionService                                               deletions;
    private final Function<ResetStrategyPlanner.RegionTarget, List<MarkedChunk>> loader;
    private final Function<List<MarkedChunk>, ResetStrategyPlanner.Plan>        planner;
    private final Function<ResetStrategyPlanner.Plan, ResetService.QueueStatus> executor;
    private final IntSupplier                                                   regionsPerBatch;
    private final IntSupplier                                                   lowWaterJobs;

    StreamedResetRunner(List<ResetStrategyPlanner.RegionTarget> regions, DeletionService deletions,
        Function<ResetStrategyPlanner.RegionTarget, List<MarkedChunk>> loader,
        Function<List<MarkedChunk>, ResetStrategyPlanner.Plan> planner,
        Function<ResetStrategyPlanner.Plan, ResetService.QueueStatus> executor, IntSupplier regionsPerBatch,
        IntSupplier lowWaterJobs) {
        this.regions = List.copyOf(regions);
        this.deletions = deletions;
        this.loader = loader;
        this.planner = planner;
        this.executor = executor;
        this.regionsPerBatch = regionsPerBatch;
        this.lowWaterJobs = lowWaterJobs;
    }

    @Override
    public void run() {
        try (var feed = deletions.openFeed()) {
            int next = 0;
            while (next < regions.size() && !feed.cancelled()) {
                if (deletions.pendingJobCount() >= Math.max(1, lowWaterJobs.getAsInt())) {
                    LockSupport.parkNanos(CAPACITY_POLL_NANOS);
                    continue;
                }
                int end = Math.min(regions.size(), next + Math.max(1, regionsPerBatch.getAsInt()));
                List<MarkedChunk> chunks = new ArrayList<>();
                for (var region : regions.subList(next, end)) {
                    chunks.addAll(loader.apply(region));
                }
                var plan = planner.apply(chunks);
                if (!plan.isEmpty() && !submit(plan, feed)) {
                    return;
                }
                next = end;
            }
        } catch (RuntimeException failure) {
            Logging.logger().severe("Streamed reset stopped after an unexpected failure", failure);
        }
    }

    private boolean submit(ResetStrategyPlanner.Plan plan, DeletionService.Feed feed) {
        while (!feed.cancelled()) {
            if (executor.apply(plan) != ResetService.QueueStatus.REGEN_BUSY) {
                return true;
            }
            LockSupport.parkNanos(REGEN_BUSY_POLL_NANOS);
        }
        return false;
    }
}
