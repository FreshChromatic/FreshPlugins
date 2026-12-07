package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.nms.PlayerSuspensionGateway;
import github.freshchromatic.chunkrevive.nms.SuspendedPlayer;
import org.bukkit.entity.Player;

/** Used where no server adapter is available; suspension must stay disabled there. */
final class UnsupportedPlayerSuspension implements PlayerSuspensionGateway {

    static final UnsupportedPlayerSuspension INSTANCE = new UnsupportedPlayerSuspension();

    private UnsupportedPlayerSuspension() {
    }

    @Override
    public SuspendedPlayer suspend(Player player) {
        throw new UnsupportedOperationException("Player suspension is not available");
    }

    @Override
    public void restore(SuspendedPlayer suspended) {
        throw new UnsupportedOperationException("Player suspension is not available");
    }
}
