package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.feature.marking.MarkedChunk;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StreamedResetRunnerTest {

    private static final UUID MARKER = UUID.randomUUID();

    private static ResetStrategyPlanner.RegionTarget region(int x) {
        return new ResetStrategyPlanner.RegionTarget("world", new AnvilRegionPos(x, 0));
    }

    private static List<MarkedChunk> chunksOf(ResetStrategyPlanner.RegionTarget target) {
        return List.of(new MarkedChunk(target.world(), target.region().minChunkX(), 0, MARKER, 0));
    }

    private static ResetStrategyPlanner.Plan deleteAll(List<MarkedChunk> chunks) {
        return new ResetStrategyPlanner.Plan(List.of(), chunks, List.of());
    }

    @Test
    void loadsRegionsInBatchesAndExecutesEachPlan() {
        var deletions = mock(DeletionService.class);
        var feed = mock(DeletionService.Feed.class);
        when(deletions.openFeed()).thenReturn(feed);
        when(deletions.pendingJobCount()).thenReturn(0);
        var executed = new ArrayList<ResetStrategyPlanner.Plan>();

        new StreamedResetRunner(List.of(region(0), region(1), region(2), region(3), region(4)), deletions,
            StreamedResetRunnerTest::chunksOf, StreamedResetRunnerTest::deleteAll, plan -> {
                executed.add(plan);
                return ResetService.QueueStatus.QUEUED;
            }, () -> 2, () -> 100).run();

        assertEquals(List.of(2, 2, 1), executed.stream().map(plan -> plan.deleteChunks().size()).toList());
    }

    @Test
    void retriesABatchWhileRegenerationIsBusy() {
        var deletions = mock(DeletionService.class);
        var feed = mock(DeletionService.Feed.class);
        when(deletions.openFeed()).thenReturn(feed);
        when(deletions.pendingJobCount()).thenReturn(0);
        var attempts = new ArrayList<ResetService.QueueStatus>();

        new StreamedResetRunner(List.of(region(0)), deletions, StreamedResetRunnerTest::chunksOf,
            StreamedResetRunnerTest::deleteAll, plan -> {
                var status = attempts.isEmpty() ? ResetService.QueueStatus.REGEN_BUSY : ResetService.QueueStatus.QUEUED;
                attempts.add(status);
                return status;
            }, () -> 16, () -> 100).run();

        assertEquals(List.of(ResetService.QueueStatus.REGEN_BUSY, ResetService.QueueStatus.QUEUED), attempts);
    }

    @Test
    void stopsFeedingOnceCancelled() {
        var deletions = mock(DeletionService.class);
        var feed = mock(DeletionService.Feed.class);
        when(deletions.openFeed()).thenReturn(feed);
        when(deletions.pendingJobCount()).thenReturn(0);
        when(feed.cancelled()).thenReturn(false, false, true);
        var executed = new ArrayList<ResetStrategyPlanner.Plan>();

        new StreamedResetRunner(List.of(region(0), region(1), region(2)), deletions, StreamedResetRunnerTest::chunksOf,
            StreamedResetRunnerTest::deleteAll, plan -> {
                executed.add(plan);
                return ResetService.QueueStatus.QUEUED;
            }, () -> 1, () -> 100).run();

        assertEquals(1, executed.size());
    }
}
