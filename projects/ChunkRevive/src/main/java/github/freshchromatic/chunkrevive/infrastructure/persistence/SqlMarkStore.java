package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.chunkrevive.feature.marking.MarkCounts;
import github.freshchromatic.chunkrevive.feature.marking.MarkRegionCount;
import github.freshchromatic.chunkrevive.feature.marking.MarkedChunk;
import github.freshchromatic.freshlib.database.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** SQL persistence dedicated to marked chunks. */
final class SqlMarkStore {

    private static final String INSERT = """
        INSERT OR IGNORE INTO marked_chunks
            (world, chunk_x, chunk_z, marked_by, marked_at, structure_group_id, biome_regen)
        VALUES (?,?,?,?,?,?,?)
        """;

    private static final String SELECT     = "SELECT world, chunk_x, chunk_z, marked_by, marked_at, structure_group_id,"
        + " biome_regen FROM marked_chunks";
    private static final String PAGE_ORDER = " ORDER BY world, chunk_x, chunk_z LIMIT ?";

    // Right shift on negative chunk coordinates floors in SQLite, whereas MySQL shifts as unsigned and needs FLOOR.
    private static final String STRUCTURE_REGION_COUNTS = """
        SELECT world, {x} AS region_x, {z} AS region_z, structure_group_id, COUNT(*)
        FROM marked_chunks
        WHERE structure_group_id IS NOT NULL
        GROUP BY world, region_x, region_z, structure_group_id
        """;

    // Selecting only indexed columns keeps this on the unique index. Aggregating one region column at a time keeps the
    // grouping state tiny, where one world-wide GROUP BY would have to sort every mark.
    private static final String REGION_COLUMN_COUNTS = """
        SELECT {z} AS region_z, COUNT(*)
        FROM marked_chunks
        WHERE world = ? AND chunk_x BETWEEN ? AND ?
        GROUP BY region_z
        """;

    // The unique index is (world, chunk_x, chunk_z). A BETWEEN on chunk_x makes the database walk every row of every
    // column in the range and filter chunk_z row by row; IN lets it seek straight to the chunk_z range of each column.
    private static final int MAX_INDEXED_COLUMNS = 64;

    private final Database                  database;
    private final PersistenceConnectionLock connectionLock;
    private final String                    insertSql;
    private final String                    structureRegionCountsSql;
    private final String                    regionColumnCountsSql;

    SqlMarkStore(Database database, PersistenceConnectionLock connectionLock, boolean mysql) {
        this.database = database;
        this.connectionLock = connectionLock;
        String regionX = mysql ? "FLOOR(chunk_x / 32)" : "(chunk_x >> 5)";
        String regionZ = mysql ? "FLOOR(chunk_z / 32)" : "(chunk_z >> 5)";
        this.structureRegionCountsSql = STRUCTURE_REGION_COUNTS.replace("{x}", regionX).replace("{z}", regionZ);
        this.regionColumnCountsSql = REGION_COLUMN_COUNTS.replace("{z}", regionZ);
        this.insertSql = mysql ? INSERT.replace("INSERT OR IGNORE", "INSERT") + " ON DUPLICATE KEY UPDATE id=id"
            : INSERT;
    }

    boolean mark(MarkedChunk chunk) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(insertSql)) {
                bind(statement, chunk);
                return statement.executeUpdate() > 0;
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to mark chunk", failure);
            }
        }
    }

    void markBatch(Collection<MarkedChunk> chunks) {
        if (chunks.isEmpty()) {
            return;
        }
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try {
                var connection = database.getConnection();
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try (PreparedStatement statement = connection.prepareStatement(insertSql)) {
                    for (MarkedChunk chunk : chunks) {
                        bind(statement, chunk);
                        statement.addBatch();
                    }
                    statement.executeBatch();
                    connection.commit();
                } catch (SQLException failure) {
                    connection.rollback();
                    throw failure;
                } finally {
                    connection.setAutoCommit(autoCommit);
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to mark chunk batch", failure);
            }
        }
    }

    boolean unmark(String world, int chunkX, int chunkZ) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(
                "DELETE FROM marked_chunks WHERE world=? AND chunk_x=? AND chunk_z=?")) {
                statement.setString(1, world);
                statement.setInt(2, chunkX);
                statement.setInt(3, chunkZ);
                return statement.executeUpdate() > 0;
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to unmark chunk", failure);
            }
        }
    }

    void unmarkBatch(Collection<MarkedChunk> chunks) {
        if (chunks.isEmpty()) {
            return;
        }
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try {
                var connection = database.getConnection();
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM marked_chunks WHERE world=? AND chunk_x=? AND chunk_z=?")) {
                    for (MarkedChunk chunk : chunks) {
                        statement.setString(1, chunk.world());
                        statement.setInt(2, chunk.cx());
                        statement.setInt(3, chunk.cz());
                        statement.addBatch();
                    }
                    int[] deleted = statement.executeBatch();
                    for (int count : deleted) {
                        if (count == 0) {
                            throw new SQLException("Marked chunk record not found");
                        }
                    }
                    connection.commit();
                } catch (SQLException failure) {
                    connection.rollback();
                    throw failure;
                } finally {
                    connection.setAutoCommit(autoCommit);
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to unmark chunk batch", failure);
            }
        }
    }

    List<MarkedChunk> findInArea(String world, int minCx, int maxCx, int minCz, int maxCz) {
        long columns = (long) maxCx - minCx + 1;
        if (columns > MAX_INDEXED_COLUMNS) {
            return query("Failed to query marked chunk area", SELECT + " WHERE world=? AND chunk_x BETWEEN ? AND ?"
                + " AND chunk_z BETWEEN ? AND ?", statement -> {
                    statement.setString(1, world);
                    statement.setInt(2, minCx);
                    statement.setInt(3, maxCx);
                    statement.setInt(4, minCz);
                    statement.setInt(5, maxCz);
                });
        }
        String placeholders = String.join(",", Collections.nCopies((int) columns, "?"));
        return query("Failed to query marked chunk area", SELECT + " WHERE world=? AND chunk_x IN (" + placeholders
            + ") AND chunk_z BETWEEN ? AND ?", statement -> {
                statement.setString(1, world);
                for (int column = 0; column < columns; column++) {
                    statement.setInt(2 + column, minCx + column);
                }
                statement.setInt(2 + (int) columns, minCz);
                statement.setInt(3 + (int) columns, maxCz);
            });
    }

    List<MarkedChunk> findByStructureGroup(UUID groupId) {
        return query("Failed to query structure marks", SELECT + " WHERE structure_group_id=?",
            statement -> statement.setString(1, groupId.toString()));
    }

    List<MarkedChunk> page(MarkedChunk after, int limit) {
        if (after == null) {
            return query("Failed to page marked chunks", SELECT + PAGE_ORDER, statement -> statement.setInt(1, limit));
        }
        return query("Failed to page marked chunks", SELECT
            + " WHERE (world, chunk_x, chunk_z) > (?, ?, ?)" + PAGE_ORDER, statement -> {
                statement.setString(1, after.world());
                statement.setInt(2, after.cx());
                statement.setInt(3, after.cz());
                statement.setInt(4, limit);
            });
    }

    MarkCounts counts() {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(
                "SELECT COUNT(*), COUNT(structure_group_id) FROM marked_chunks"); ResultSet rows = statement
                    .executeQuery()) {
                rows.next();
                return new MarkCounts(rows.getLong(1), rows.getLong(2));
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to count marked chunks", failure);
            }
        }
    }

    /** Counts every mark per region; the connection lock is released between region columns. */
    List<MarkRegionCount> regionCounts() {
        List<MarkRegionCount> result = new ArrayList<>();
        for (String world : worlds()) {
            int[] chunkXBounds = chunkXBounds(world);
            for (int regionX = chunkXBounds[0] >> 5; regionX <= chunkXBounds[1] >> 5; regionX++) {
                result.addAll(regionColumn(world, regionX));
            }
        }
        return result;
    }

    /** Counts the marks that belong to structure groups per region and group. */
    List<MarkRegionCount> structureRegionCounts() {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(structureRegionCountsSql);
                ResultSet rows = statement.executeQuery()) {
                List<MarkRegionCount> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(new MarkRegionCount(rows.getString(1), rows.getInt(2), rows.getInt(3), UUID.fromString(
                        rows.getString(4)), rows.getLong(5)));
                }
                return result;
            } catch (SQLException | IllegalArgumentException failure) {
                throw new IllegalStateException("Failed to count structure marks per region", failure);
            }
        }
    }

    private List<String> worlds() {
        List<String> worlds = new ArrayList<>();
        String last = "";
        while (true) {
            synchronized (connectionLock) {
                connectionLock.ensureOpen();
                try (PreparedStatement statement = database.getConnection().prepareStatement(
                    "SELECT MIN(world) FROM marked_chunks WHERE world > ?")) {
                    statement.setString(1, last);
                    try (ResultSet rows = statement.executeQuery()) {
                        rows.next();
                        last = rows.getString(1);
                    }
                } catch (SQLException failure) {
                    throw new IllegalStateException("Failed to list marked worlds", failure);
                }
            }
            if (last == null) {
                return worlds;
            }
            worlds.add(last);
        }
    }

    private int[] chunkXBounds(String world) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(
                "SELECT MIN(chunk_x), MAX(chunk_x) FROM marked_chunks WHERE world = ?")) {
                statement.setString(1, world);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return new int[] {rows.getInt(1), rows.getInt(2)};
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to read marked chunk bounds for world " + world, failure);
            }
        }
    }

    private List<MarkRegionCount> regionColumn(String world, int regionX) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(regionColumnCountsSql)) {
                statement.setString(1, world);
                statement.setInt(2, regionX << 5);
                statement.setInt(3, (regionX << 5) + 31);
                try (ResultSet rows = statement.executeQuery()) {
                    List<MarkRegionCount> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new MarkRegionCount(world, regionX, rows.getInt(1), null, rows.getLong(2)));
                    }
                    return result;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to count marked chunks per region", failure);
            }
        }
    }

    long countForWorld(String world) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(
                "SELECT COUNT(*) FROM marked_chunks WHERE world=?")) {
                statement.setString(1, world);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to count marked chunks for world", failure);
            }
        }
    }

    private List<MarkedChunk> query(String failureMessage, String sql, StatementBinder binder) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(sql)) {
                binder.bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    List<MarkedChunk> result = new ArrayList<>();
                    while (rows.next()) {
                        String groupId = rows.getString("structure_group_id");
                        result.add(new MarkedChunk(rows.getString("world"), rows.getInt("chunk_x"), rows.getInt(
                            "chunk_z"), UUID.fromString(rows.getString("marked_by")), rows.getLong("marked_at"),
                            groupId != null ? UUID.fromString(groupId) : null, rows.getInt("biome_regen") != 0));
                    }
                    return result;
                }
            } catch (SQLException | IllegalArgumentException failure) {
                throw new IllegalStateException(failureMessage, failure);
            }
        }
    }

    @FunctionalInterface
    private interface StatementBinder {

        void bind(PreparedStatement statement) throws SQLException;
    }

    private static void bind(PreparedStatement statement, MarkedChunk chunk) throws SQLException {
        statement.setString(1, chunk.world());
        statement.setInt(2, chunk.cx());
        statement.setInt(3, chunk.cz());
        statement.setString(4, chunk.markedBy().toString());
        statement.setLong(5, chunk.markedAt());
        statement.setString(6, chunk.structureGroupId() == null ? null : chunk.structureGroupId().toString());
        statement.setInt(7, chunk.biomeRegen() ? 1 : 0);
    }
}
