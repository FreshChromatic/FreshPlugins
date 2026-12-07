package github.freshchromatic.chunkrevive.nms.v1_21_11.suspension;

import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerLevel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Folia ticks a player's connection through a per-region list that Paper does not have. The Paper API this
 * module compiles against does not expose it, so it is reached reflectively and is a no-op on Paper.
 */
final class RegionConnections {

    private static final Method WORLD_DATA = findWorldDataMethod();

    private static volatile Field connectionsField;

    private RegionConnections() {}

    static void add(ServerLevel level, Connection connection) {
        change(level, connection, "add");
    }

    static void remove(ServerLevel level, Connection connection) {
        change(level, connection, "remove");
    }

    private static void change(ServerLevel level, Connection connection, String operation) {
        if (WORLD_DATA == null) {
            return;
        }
        try {
            Object worldData = WORLD_DATA.invoke(level);
            Object connections = connectionsField(worldData.getClass()).get(worldData);
            connections.getClass().getMethod(operation, Object.class).invoke(connections, connection);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not update the region connection list", failure);
        }
    }

    private static Field connectionsField(Class<?> worldDataType) throws NoSuchFieldException {
        Field cached = connectionsField;
        if (cached != null) {
            return cached;
        }
        for (Class<?> type = worldDataType; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getName().equals("connections")) {
                    field.setAccessible(true);
                    connectionsField = field;
                    return field;
                }
            }
        }
        throw new NoSuchFieldException("connections");
    }

    private static Method findWorldDataMethod() {
        try {
            return ServerLevel.class.getMethod("getCurrentWorldData");
        } catch (NoSuchMethodException paper) {
            return null;
        }
    }
}
