package github.freshchromatic.chunkrevive.nms;

import java.util.UUID;

/** A player temporarily detached from their world by {@link PlayerSuspensionGateway}. */
public interface SuspendedPlayer {

    UUID id();

    String world();

    ChunkCoordinate chunk();
}
