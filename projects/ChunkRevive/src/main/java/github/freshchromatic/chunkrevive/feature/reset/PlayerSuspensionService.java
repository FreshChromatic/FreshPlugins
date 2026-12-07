package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.bootstrap.ChunkRevivePlugin;
import github.freshchromatic.chunkrevive.config.Messages;
import github.freshchromatic.chunkrevive.nms.PlayerSuspensionGateway;
import github.freshchromatic.chunkrevive.nms.SuspendedPlayer;
import github.freshchromatic.freshlib.scheduler.Scheduler;
import github.freshchromatic.freshlib.util.Components;
import github.freshchromatic.freshlib.util.Logging;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Detaches players from their world on their own threads and reattaches them on the thread that owns their
 * chunk, so a deletion can unload the chunks those players were keeping loaded.
 */
final class PlayerSuspensionService {

    private static final long SCHEDULER_TIMEOUT_SECONDS = 5L;

    static final class SuspensionFailedException extends RuntimeException {

        SuspensionFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final ChunkRevivePlugin       plugin;
    private final PlayerSuspensionGateway gateway;
    private final Supplier<Messages>      messages;
    private final Set<UUID>               suspended = ConcurrentHashMap.newKeySet();

    PlayerSuspensionService(ChunkRevivePlugin plugin, PlayerSuspensionGateway gateway, Supplier<Messages> messages) {
        this.plugin = plugin;
        this.gateway = gateway;
        this.messages = messages;
    }

    boolean isSuspended(UUID player) {
        return suspended.contains(player);
    }

    SuspensionSession suspend(String world, List<Player> players) {
        List<Future<SuspendedPlayer>> pending = new ArrayList<>();
        for (Player player : players) {
            pending.add(Scheduler.callSyncMethod(plugin, () -> {
                var suspension = gateway.suspend(player);
                suspended.add(suspension.id());
                return suspension;
            }, () -> null, player));
        }

        List<SuspendedPlayer> done = new ArrayList<>();
        RuntimeException failure = null;
        for (Future<SuspendedPlayer> future : pending) {
            try {
                SuspendedPlayer suspension = future.get(SCHEDULER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (suspension != null) {
                    done.add(suspension);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                failure = new SuspensionFailedException("Interrupted while suspending players", interrupted);
            } catch (ExecutionException | TimeoutException problem) {
                DeletionFailurePolicy.rethrowFatalFailure(problem);
                failure = new SuspensionFailedException(rootMessage(problem), problem);
            }
        }
        var session = new SuspensionSession(this, world, done);
        if (failure != null) {
            session.close();
            throw failure;
        }
        return session;
    }

    void restore(String world, List<SuspendedPlayer> players, Duration away) {
        var bukkitWorld = Bukkit.getWorld(world);
        List<Future<Void>> pending = new ArrayList<>();
        for (SuspendedPlayer player : players) {
            pending.add(Scheduler.callSyncMethod(plugin, () -> {
                gateway.restore(player);
                return null;
            }, bukkitWorld, player.chunk().x(), player.chunk().z()));
        }
        for (int index = 0; index < players.size(); index++) {
            SuspendedPlayer player = players.get(index);
            try {
                pending.get(index).get(SCHEDULER_TIMEOUT_SECONDS * 2, TimeUnit.SECONDS);
                notifyRestored(player.id(), away);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                reportStranded(player, interrupted);
            } catch (ExecutionException | TimeoutException failure) {
                DeletionFailurePolicy.rethrowFatalFailure(failure);
                reportStranded(player, failure);
            } finally {
                suspended.remove(player.id());
            }
        }
    }

    private void notifyRestored(UUID id, Duration away) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            return;
        }
        Component message = messages.get().deletion.playersSuspended.withPlaceholders(Components.placeholder("seconds",
            String.valueOf(away.toSeconds())));
        Scheduler.runTask(plugin, () -> player.sendMessage(message), () -> {
        }, player);
    }

    private void reportStranded(SuspendedPlayer player, Throwable failure) {
        Logging.logger().severe("Could not restore suspended player " + player.id() + "; disconnecting them", failure);
        Player online = Bukkit.getPlayer(player.id());
        if (online != null) {
            Scheduler.runTask(plugin, () -> online.kick(Component.text("Could not restore you to the world")), () -> {
            }, online);
        }
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
