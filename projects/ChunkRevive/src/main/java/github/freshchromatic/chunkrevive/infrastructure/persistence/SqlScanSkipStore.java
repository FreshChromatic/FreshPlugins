package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.freshlib.database.Database;

import java.sql.PreparedStatement;
import java.sql.SQLException;

final class SqlScanSkipStore {

    private final Database                  database;
    private final PersistenceConnectionLock connectionLock;

    SqlScanSkipStore(Database database, PersistenceConnectionLock connectionLock) {
        this.database = database;
        this.connectionLock = connectionLock;
    }

    void saveClaimedSkips(String world, long chunks, long recordedAt) {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement update = database.getConnection().prepareStatement(
                "UPDATE scan_skips SET claimed_chunks=?, updated_at=? WHERE world=?")) {
                update.setLong(1, chunks);
                update.setLong(2, recordedAt);
                update.setString(3, world);
                if (update.executeUpdate() > 0) {
                    return;
                }
                try (PreparedStatement insert = database.getConnection().prepareStatement(
                    "INSERT INTO scan_skips (world, claimed_chunks, updated_at) VALUES (?,?,?)")) {
                    insert.setString(1, world);
                    insert.setLong(2, chunks);
                    insert.setLong(3, recordedAt);
                    insert.executeUpdate();
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to save scan skip count for world " + world, failure);
            }
        }
    }

    long totalClaimedSkips() {
        synchronized (connectionLock) {
            connectionLock.ensureOpen();
            try (PreparedStatement statement = database.getConnection().prepareStatement(
                "SELECT COALESCE(SUM(claimed_chunks), 0) FROM scan_skips");
                var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            } catch (SQLException failure) {
                throw new IllegalStateException("Failed to read scan skip counts", failure);
            }
        }
    }
}
