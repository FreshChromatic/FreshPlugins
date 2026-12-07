package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.freshlib.database.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactionServiceTest {

    @Test
    void bulkDeletionCompactsOnlyWhenEnoughSpaceIsReclaimable(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("auto-compact.db");
        var database = new SqliteDatabase(file.toString());
        assertTrue(database.connect());
        try {
            var repository = new PersistenceRepository(database);
            repository.init();
            try (var statement = database.getConnection().createStatement()) {
                statement.execute("""
                    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 50000)
                    INSERT INTO marked_chunks (world, chunk_x, chunk_z, marked_by, marked_at)
                    SELECT 'world', i, 0, 'test', 0 FROM n""");
                statement.execute("DELETE FROM marked_chunks");
                statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            long bloated = Files.size(file);

            new CompactionService(repository, () -> 1024).compactAfterBulkDeletion();
            Thread.sleep(Duration.ofMillis(500));
            assertEquals(bloated, Files.size(file));

            new CompactionService(repository, () -> 1).compactAfterBulkDeletion();
            awaitShrink(file, bloated);
            assertTrue(Files.size(file) < bloated);
        } finally {
            database.close();
        }
    }

    private void awaitShrink(Path file, long bloated) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (Files.size(file) >= bloated && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
    }
}
