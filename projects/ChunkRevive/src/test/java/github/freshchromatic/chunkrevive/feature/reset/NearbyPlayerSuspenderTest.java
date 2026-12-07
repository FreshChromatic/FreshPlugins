package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.config.Messages;
import github.freshchromatic.chunkrevive.config.PluginConfig;
import github.freshchromatic.chunkrevive.nms.ChunkStorageGateway;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NearbyPlayerSuspenderTest {

    private final DeletionWorldAccess     worldAccess = mock(DeletionWorldAccess.class);
    private final PlayerSuspensionService suspension  = mock(PlayerSuspensionService.class);
    private final PluginConfig            config      = new PluginConfig();
    private final World                   world       = mock(World.class);
    private final DeletionFence           fence       = DeletionFence.around(0, 0, 0, 0, 8, 2);

    private final NearbyPlayerSuspender suspender = new NearbyPlayerSuspender(worldAccess, suspension,
        mock(ChunkStorageGateway.class), () -> config, Messages::new, () -> false);

    @Test
    void waitModeNeverTouchesPlayers() {
        config.deletion.nearbyPlayerMode = "WAIT";

        var outcome = suspender.acquire(world, "target", fence);

        assertSame(NearbyPlayerSuspender.Outcome.NOT_SUSPENDED, outcome);
        verify(worldAccess, never()).nearbyPlayers(any(), any());
    }

    @Test
    void suspendModeWithoutNearbyPlayersProceedsUnsuspended() {
        config.deletion.nearbyPlayerMode = "SUSPEND";
        when(world.getName()).thenReturn("world");
        when(worldAccess.nearbyPlayers(any(), any())).thenReturn(List.of());

        var outcome = suspender.acquire(world, "target", fence);

        assertFalse(outcome.blocked());
        assertFalse(outcome.suspended());
        verify(suspension, never()).suspend(any(), any());
    }

    @Test
    void unavailablePlayerSnapshotBlocksTheDeletion() {
        config.deletion.nearbyPlayerMode = "SUSPEND";
        when(world.getName()).thenReturn("world");
        when(worldAccess.nearbyPlayers(any(), any()))
            .thenThrow(new DeletionWorldAccess.PlayerSnapshotUnavailableException(null));

        assertTrue(suspender.acquire(world, "target", fence).blocked());
    }
}
