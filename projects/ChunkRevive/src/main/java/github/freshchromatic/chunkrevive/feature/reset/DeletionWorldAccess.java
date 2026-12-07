package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.bootstrap.ChunkRevivePlugin;
import github.freshchromatic.chunkrevive.feature.marking.MarkRegistry;
import github.freshchromatic.chunkrevive.nms.ChunkArea;
import github.freshchromatic.chunkrevive.nms.ChunkCoordinate;
import github.freshchromatic.freshlib.scheduler.Scheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.stream.Collectors;

final class DeletionWorldAccess {

    private final ChunkRevivePlugin plugin;
    private final MarkRegistry      markRegistry;
    private final Predicate<UUID>   suspended;

    DeletionWorldAccess(ChunkRevivePlugin plugin, MarkRegistry markRegistry, Predicate<UUID> suspended) {
        this.plugin = plugin;
        this.markRegistry = markRegistry;
        this.suspended = suspended;
    }

    World world(String name) {
        return callGlobal(() -> Bukkit.getWorld(name));
    }

    boolean regionHasResidence(World world, AnvilRegionPos region) {
        return callGlobal(() -> {
            if (!markRegistry.getLandProtection().isEnabled()) {
                return false;
            }
            for (int cx = region.minChunkX(); cx <= region.maxChunkX(); cx++) {
                for (int cz = region.minChunkZ(); cz <= region.maxChunkZ(); cz++) {
                    if (markRegistry.getLandProtection().hasClaim(world, cx, cz)) {
                        return true;
                    }
                }
            }
            return false;
        });
    }

    boolean hasNearbyPlayer(World world, ChunkArea area) {
        try {
            return !nearbyPlayers(world, area).isEmpty();
        } catch (PlayerSnapshotUnavailableException unavailable) {
            return true;
        }
    }

    /** Online players inside the area, excluding players that are currently suspended out of the world. */
    List<Player> nearbyPlayers(World world, ChunkArea area) {
        PlayerSnapshotRequest request = callGlobal(() -> playerRequest(world));
        return nearbyPlayers(request, area);
    }

    /** Reads the claims and the online players of a batch in one global-region hop. */
    LeasedInspection inspectBatch(World world, ChunkArea area, Collection<ChunkCoordinate> chunks) {
        var gathered = callGlobal(() -> new Gathered(playerRequest(world), claimedNow(world, chunks)));
        try {
            return new LeasedInspection(!nearbyPlayers(gathered.request(), area).isEmpty(), gathered.claimed());
        } catch (PlayerSnapshotUnavailableException unavailable) {
            return new LeasedInspection(true, gathered.claimed());
        }
    }

    private PlayerSnapshotRequest playerRequest(World world) {
        return new PlayerSnapshotRequest(world.getUID(), List.copyOf(Bukkit.getOnlinePlayers()));
    }

    private List<Player> nearbyPlayers(PlayerSnapshotRequest request, ChunkArea area) {
        List<Future<PlayerChunkSnapshot>> snapshots = new ArrayList<>();
        for (Player player : request.players()) {
            if (suspended.test(player.getUniqueId())) {
                continue;
            }
            snapshots.add(Scheduler.callSyncMethod(plugin, () -> {
                if (!player.isValid()) {
                    return null;
                }
                Location location = player.getLocation();
                return new PlayerChunkSnapshot(player, location.getWorld().getUID(), location.getBlockX() >> 4,
                    location.getBlockZ() >> 4);
            }, () -> null, player));
        }

        List<Player> nearby = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
        for (Future<PlayerChunkSnapshot> future : snapshots) {
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    throw new PlayerSnapshotUnavailableException(null);
                }
                PlayerChunkSnapshot snapshot = future.get(remaining, TimeUnit.NANOSECONDS);
                if (snapshot != null && snapshot.world().equals(request.world()) && area.contains(snapshot.chunkX(),
                    snapshot.chunkZ())) {
                    nearby.add(snapshot.player());
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new PlayerSnapshotUnavailableException(interrupted);
            } catch (CancellationException | ExecutionException | TimeoutException failure) {
                DeletionFailurePolicy.rethrowFatalFailure(failure);
                // Without a reliable player snapshot, deletion must remain paused to protect active regions.
                throw new PlayerSnapshotUnavailableException(failure);
            }
        }
        return nearby;
    }

    private Set<ChunkCoordinate> claimedNow(World world, Collection<ChunkCoordinate> chunks) {
        var landProtection = markRegistry.getLandProtection();
        return chunks.stream()
            .filter(chunk -> landProtection.hasClaim(world, chunk.x(), chunk.z()))
            .collect(Collectors.toUnmodifiableSet());
    }

    boolean hasClaim(World world, int chunkX, int chunkZ) {
        return callGlobal(() -> markRegistry.getLandProtection().hasClaim(world, chunkX, chunkZ));
    }

    private <T> T callGlobal(Callable<T> action) {
        if (Scheduler.isGlobalTickThread()) {
            try {
                return action.call();
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Exception failure) {
                throw new IllegalStateException("Global region task failed", failure);
            }
        }

        var result = new CompletableFuture<T>();
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            try {
                result.complete(action.call());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a global region task", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            DeletionFailurePolicy.rethrowFatalFailure(failure);
            throw new IllegalStateException("Global region task did not complete", failure);
        }
    }

    private record PlayerSnapshotRequest(UUID world, List<Player> players) {}

    private record Gathered(PlayerSnapshotRequest request, Set<ChunkCoordinate> claimed) {}

    record LeasedInspection(boolean nearbyPlayer, Set<ChunkCoordinate> claimed) {}

    private record PlayerChunkSnapshot(Player player, UUID world, int chunkX, int chunkZ) {}

    static final class PlayerSnapshotUnavailableException extends RuntimeException {

        PlayerSnapshotUnavailableException(Throwable cause) {
            super("Player positions could not be read", cause);
        }
    }
}
