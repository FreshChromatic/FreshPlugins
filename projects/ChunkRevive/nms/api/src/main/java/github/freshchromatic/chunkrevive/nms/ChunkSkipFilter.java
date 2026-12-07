package github.freshchromatic.chunkrevive.nms;

/** Decides, before any chunk data is read from disk, that a chunk needs no scanning. */
@FunctionalInterface
public interface ChunkSkipFilter {

    ChunkSkipFilter NONE = (chunkX, chunkZ) -> false;

    boolean skips(int chunkX, int chunkZ);
}
