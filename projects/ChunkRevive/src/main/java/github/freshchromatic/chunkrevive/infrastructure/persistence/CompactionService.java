package github.freshchromatic.chunkrevive.infrastructure.persistence;

import github.freshchromatic.chunkrevive.infrastructure.persistence.PersistenceRepository.CompactionResult;
import github.freshchromatic.freshlib.util.Logging;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;

/** Serializes database compactions so a manual command and the automatic trigger never overlap. */
public final class CompactionService {

    private static final long BYTES_PER_MEGABYTE = 1024L * 1024L;

    private final PersistenceRepository repository;
    private final IntSupplier           autoMinFreeMegabytes;
    private final AtomicBoolean         running = new AtomicBoolean();

    public CompactionService(PersistenceRepository repository, IntSupplier autoMinFreeMegabytes) {
        this.repository = repository;
        this.autoMinFreeMegabytes = autoMinFreeMegabytes;
    }

    public boolean supported() {
        return repository.supportsCompaction();
    }

    /** Empty when another compaction is already running. */
    public Optional<CompactionResult> compact() {
        if (!running.compareAndSet(false, true)) {
            return Optional.empty();
        }
        try {
            return Optional.of(repository.compact());
        } finally {
            running.set(false);
        }
    }

    /** Runs on a background thread once a bulk deletion has finished and only when enough space is reclaimable. */
    public void compactAfterBulkDeletion() {
        long thresholdBytes = autoMinFreeMegabytes.getAsInt() * BYTES_PER_MEGABYTE;
        if (thresholdBytes <= 0 || !supported()) {
            return;
        }
        Thread.ofVirtual().name("cr-auto-compact").start(() -> compactWhenWorthwhile(thresholdBytes));
    }

    private void compactWhenWorthwhile(long thresholdBytes) {
        try {
            if (repository.storageStats().freeBytes() < thresholdBytes) {
                return;
            }
            compact().ifPresent(result -> Logging.logger().info("Compacted the database after bulk deletion: %.1f MB -> %.1f MB."
                .formatted(result.before().fileBytes() / (double) BYTES_PER_MEGABYTE,
                    result.bytesAfter() / (double) BYTES_PER_MEGABYTE)));
        } catch (RuntimeException failure) {
            Logging.logger().warning("Automatic database compaction failed: " + failure.getMessage());
        }
    }
}
