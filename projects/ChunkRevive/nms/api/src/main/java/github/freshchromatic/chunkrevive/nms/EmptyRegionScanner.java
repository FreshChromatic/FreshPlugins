package github.freshchromatic.chunkrevive.nms;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds Anvil region files whose location table is completely empty. Every file costs a stat and a 4 KiB read, so the
 * work is spread over several threads: the scan is bound by storage latency, not by the CPU.
 */
public final class EmptyRegionScanner {

    private static final long    EMPTY_REGION_BYTES = 8192L;
    private static final int     LOCATION_TABLE     = 4096;
    private static final Pattern REGION_FILE_NAME   = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final int     MAX_THREADS        = 32;

    private EmptyRegionScanner() {
    }

    public static List<EmptyRegionInfo> scan(Path worldFolder) throws IOException {
        Map<Long, MutableEmptyRegion> regions = new ConcurrentHashMap<>();
        var pool = new ForkJoinPool(Math.clamp(Runtime.getRuntime().availableProcessors() * 4L, 4, MAX_THREADS));
        try {
            for (String directory : List.of("region", "poi", "entities")) {
                scanDirectory(worldFolder.resolve(directory), regions, pool);
            }
        } finally {
            pool.shutdown();
        }
        return new TreeMap<>(regions).values()
            .stream()
            .map(region -> new EmptyRegionInfo(region.x, region.z, region.bytes.get()))
            .toList();
    }

    private static void scanDirectory(Path directory, Map<Long, MutableEmptyRegion> regions, ForkJoinPool pool)
        throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (var stream = Files.newDirectoryStream(directory, "*.mca")) {
            stream.forEach(files::add);
        }
        try {
            pool.submit(() -> files.parallelStream().forEach(file -> scanFile(file, regions))).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while scanning " + directory, interrupted);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof UncheckedIOException io) {
                throw io.getCause();
            }
            throw new IOException("Could not scan " + directory, failure.getCause());
        }
    }

    private static void scanFile(Path file, Map<Long, MutableEmptyRegion> regions) {
        Matcher matcher = REGION_FILE_NAME.matcher(file.getFileName().toString());
        if (!matcher.matches()) {
            return;
        }
        try {
            long size = Files.size(file);
            if (size <= EMPTY_REGION_BYTES || !hasEmptyLocationTable(file)) {
                return;
            }
            int regionX = Integer.parseInt(matcher.group(1));
            int regionZ = Integer.parseInt(matcher.group(2));
            long key = ((long) regionX << 32) ^ (regionZ & 0xffffffffL);
            regions.computeIfAbsent(key, ignored -> new MutableEmptyRegion(regionX, regionZ))
                .bytes
                .addAndGet(size - EMPTY_REGION_BYTES);
        } catch (NoSuchFileException | NumberFormatException ignored) {
            // A concurrently removed file, or coordinates outside Minecraft's integer range, needs no pruning.
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static boolean hasEmptyLocationTable(Path file) throws IOException {
        ByteBuffer locations = ByteBuffer.allocate(LOCATION_TABLE);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            while (locations.hasRemaining()) {
                if (channel.read(locations) < 0) {
                    return false;
                }
            }
        }
        for (byte value : locations.array()) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    private static final class MutableEmptyRegion {

        private final int        x;
        private final int        z;
        private final AtomicLong bytes = new AtomicLong();

        private MutableEmptyRegion(int x, int z) {
            this.x = x;
            this.z = z;
        }
    }
}
