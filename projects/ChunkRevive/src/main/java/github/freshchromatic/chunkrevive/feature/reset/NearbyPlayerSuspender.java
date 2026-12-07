package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.config.Messages;
import github.freshchromatic.chunkrevive.config.PluginConfig;
import github.freshchromatic.chunkrevive.nms.ChunkStorageGateway;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Applies {@link NearbyPlayerMode#SUSPEND}: detaches the players whose chunk loading keeps a deletion target
 * loaded and waits for those chunks to unload.
 */
final class NearbyPlayerSuspender {

    private static final long POLL_MILLIS          = 250L;
    private static final int  VIEW_DISTANCE_MARGIN = 2;

    /** The result of an attempt: either blocked with a reason, or free to proceed with players possibly suspended. */
    static final class Outcome implements AutoCloseable {

        static final Outcome NOT_SUSPENDED = new Outcome(null, null);

        private final SuspensionSession session;
        private final String            blockedReason;

        private Outcome(SuspensionSession session, String blockedReason) {
            this.session = session;
            this.blockedReason = blockedReason;
        }

        static Outcome blocked(String reason) {
            return new Outcome(null, reason);
        }

        static Outcome suspended(SuspensionSession session) {
            return new Outcome(session, null);
        }

        boolean blocked() {
            return blockedReason != null;
        }

        String blockedReason() {
            return blockedReason;
        }

        boolean suspended() {
            return session != null;
        }

        @Override
        public void close() {
            if (session != null) {
                session.close();
            }
        }
    }

    private final DeletionWorldAccess     worldAccess;
    private final PlayerSuspensionService suspension;
    private final ChunkStorageGateway     chunkStorage;
    private final Supplier<PluginConfig>  config;
    private final Supplier<Messages>      messages;
    private final BooleanSupplier         stopping;

    private final Map<String, Long> retryNotBefore = new ConcurrentHashMap<>();

    NearbyPlayerSuspender(DeletionWorldAccess worldAccess, PlayerSuspensionService suspension,
                          ChunkStorageGateway chunkStorage, Supplier<PluginConfig> config,
                          Supplier<Messages> messages, BooleanSupplier stopping) {
        this.worldAccess = worldAccess;
        this.suspension = suspension;
        this.chunkStorage = chunkStorage;
        this.config = config;
        this.messages = messages;
        this.stopping = stopping;
    }

    boolean enabled() {
        return config.get().deletion.nearbyPlayerModeEnum() == NearbyPlayerMode.SUSPEND;
    }

    Outcome acquire(World world, String targetKey, DeletionFence fence) {
        if (!enabled()) {
            return Outcome.NOT_SUSPENDED;
        }
        String key = world.getName() + ":" + targetKey;
        Long notBefore = retryNotBefore.get(key);
        if (notBefore != null) {
            if (System.nanoTime() - notBefore < 0L) {
                return Outcome.blocked(messages.get().text("deletion-suspend-backoff"));
            }
            retryNotBefore.remove(key);
        }

        List<Player> players;
        try {
            players = worldAccess.nearbyPlayers(world,
                fence.holders().expand(world.getViewDistance() + VIEW_DISTANCE_MARGIN));
        } catch (DeletionWorldAccess.PlayerSnapshotUnavailableException unavailable) {
            return Outcome.blocked(messages.get().text("deletion-nearby-player"));
        }
        if (players.isEmpty()) {
            return Outcome.NOT_SUSPENDED;
        }

        SuspensionSession session;
        try {
            session = suspension.suspend(world.getName(), players);
        } catch (PlayerSuspensionService.SuspensionFailedException failure) {
            backOff(key);
            return Outcome.blocked(messages.get().text("deletion-suspend-failed", failure.getMessage()));
        }

        if (!awaitUnloaded(world, fence)) {
            session.close();
            backOff(key);
            return Outcome.blocked(messages.get().text("deletion-suspend-timeout"));
        }
        return Outcome.suspended(session);
    }

    private boolean awaitUnloaded(World world, DeletionFence fence) {
        Duration limit = config.get().deletion.suspendMaxDuration();
        long deadline = System.nanoTime() + limit.toNanos();
        while (chunkStorage.firstHolder(world, fence.holders()).isPresent()) {
            if (stopping.getAsBoolean() || System.nanoTime() - deadline >= 0L) {
                return false;
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private void backOff(String key) {
        retryNotBefore.put(key, System.nanoTime() + config.get().deletion.suspendRetryDuration().toNanos());
    }
}
