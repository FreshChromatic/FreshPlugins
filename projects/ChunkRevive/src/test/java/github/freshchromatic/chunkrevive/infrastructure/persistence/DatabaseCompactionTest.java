package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.freshlib.database.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseCompactionTest {

    @Test
    void compactionShrinksFileAfterBulkDelete(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("compact.db");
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
            }

            var result = repository.compact();

            assertTrue(result.before().freeBytes() > 0);
            assertTrue(result.bytesReclaimed() > 0);
            assertTrue(result.bytesAfter() < result.before().fileBytes());
            assertTrue(Files.size(file) <= result.before().fileBytes());
            assertTrue(result.before().objects().stream().anyMatch(object -> object.name().equals("marked_chunks")));
        } finally {
            database.close();
        }
    }
}
