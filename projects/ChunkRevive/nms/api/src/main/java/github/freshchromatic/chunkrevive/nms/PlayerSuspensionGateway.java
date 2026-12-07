package github.freshchromatic.chunkrevive.nms;

import org.bukkit.entity.Player;

/**
 * Detaches an online player from their world without disconnecting them, so that the chunks around them
 * can unload, and attaches them again afterwards.
 */
public interface PlayerSuspensionGateway {

    /**
     * Removes the player from the world's entity, tracking and chunk-loading state. Must run on the thread
     * that owns the player. The connection stays open, but the server stops processing the player until
     * {@link #restore(SuspendedPlayer)}.
     */
    SuspendedPlayer suspend(Player player);

    /**
     * Places the player back at the position they were suspended at. Must run on the thread that owns the
     * suspended player's chunk. Safe to call for a player whose connection closed meanwhile; the server then
     * disconnects them normally.
     */
    void restore(SuspendedPlayer suspended);
}
