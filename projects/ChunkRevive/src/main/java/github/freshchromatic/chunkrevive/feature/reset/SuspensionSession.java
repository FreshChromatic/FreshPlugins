package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.nms.SuspendedPlayer;

import java.time.Duration;
import java.util.List;

/** Players currently suspended out of a world. Closing the session puts every one of them back. */
final class SuspensionSession implements AutoCloseable {

    private final PlayerSuspensionService service;
    private final String                  world;
    private final List<SuspendedPlayer>   players;
    private final long                    startedAt = System.nanoTime();
    private boolean                       closed;

    SuspensionSession(PlayerSuspensionService service, String world, List<SuspendedPlayer> players) {
        this.service = service;
        this.world = world;
        this.players = List.copyOf(players);
    }

    Duration elapsed() {
        return Duration.ofNanos(System.nanoTime() - startedAt);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        service.restore(world, players, elapsed());
    }
}
