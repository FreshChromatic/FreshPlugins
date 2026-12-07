package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.freshlib.database.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanSkipPersistenceTest {

    @Test
    void totalsLatestSkipCountPerWorldAndForgetsResetWorld(@TempDir Path directory) {
        var database = new SqliteDatabase(directory.resolve("skips.db").toString());
        assertTrue(database.connect());
        try {
            var repository = new PersistenceRepository(database);
            repository.init();
            assertEquals(0, repository.totalClaimedSkips());

            repository.saveClaimedSkips("world", 10, 1);
            repository.saveClaimedSkips("world_nether", 5, 1);
            repository.saveClaimedSkips("world", 7, 2);
            assertEquals(12, repository.totalClaimedSkips());

            repository.deleteAllForWorld("world");
            assertEquals(5, repository.totalClaimedSkips());
        } finally {
            database.close();
        }
    }
}
