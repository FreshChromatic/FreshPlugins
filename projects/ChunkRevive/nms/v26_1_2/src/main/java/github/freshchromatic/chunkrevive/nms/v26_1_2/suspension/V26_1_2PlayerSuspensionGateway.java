package github.freshchromatic.chunkrevive.nms.v26_1_2.suspension;

import github.freshchromatic.chunkrevive.nms.ChunkCoordinate;
import github.freshchromatic.chunkrevive.nms.PlayerSuspensionGateway;
import github.freshchromatic.chunkrevive.nms.SuspendedPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.UUID;

public final class V26_1_2PlayerSuspensionGateway implements PlayerSuspensionGateway {

    @Override
    public SuspendedPlayer suspend(Player player) {
        ServerPlayer handle = ((CraftPlayer) player).getHandle();
        ServerLevel level = handle.level();
        var chunk = new ChunkCoordinate(handle.chunkPosition().x(), handle.chunkPosition().z());
        handle.unRide();
        RegionConnections.remove(level, handle.connection.connection);
        handle.setRemoved(Entity.RemovalReason.CHANGED_DIMENSION, null);
        if (!handle.isRemoved()) {
            RegionConnections.add(level, handle.connection.connection);
            throw new IllegalStateException("Player removal was blocked by a pending section update");
        }
        return new Suspension(handle, level, level.getWorld().getName(), chunk);
    }

    @Override
    public void restore(SuspendedPlayer suspended) {
        var suspension = (Suspension) suspended;
        ServerPlayer handle = suspension.handle();
        handle.unsetRemoved();
        suspension.level().addDuringTeleport(handle);
        RegionConnections.add(suspension.level(), handle.connection.connection);
        handle.connection.internalTeleport(PositionMoveRotation.of(handle), Collections.emptySet());
        handle.connection.resetPosition();
    }

    private record Suspension(ServerPlayer handle, ServerLevel level, String world, ChunkCoordinate chunk)
        implements SuspendedPlayer {

        @Override
        public UUID id() {
            return handle.getUUID();
        }
    }
}
