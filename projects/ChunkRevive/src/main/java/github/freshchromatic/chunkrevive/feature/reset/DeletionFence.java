package github.freshchromatic.chunkrevive.feature.reset;

import github.freshchromatic.chunkrevive.nms.ChunkArea;

record DeletionFence(ChunkArea players, ChunkArea holders, int holderPadding) {

    private static final int HOLDER_MARGIN_CHUNKS = 2;

    static DeletionFence around(int minX, int maxX, int minZ, int maxZ, int generationPadding,
                                int playerSafetyPadding) {
        int holderPadding = generationPadding + HOLDER_MARGIN_CHUNKS;
        int playerPadding = generationPadding + Math.max(0, playerSafetyPadding);
        return new DeletionFence(
            new ChunkArea(minX - playerPadding, maxX + playerPadding, minZ - playerPadding, maxZ + playerPadding),
            new ChunkArea(minX - holderPadding, maxX + holderPadding, minZ - holderPadding, maxZ + holderPadding),
            holderPadding);
    }
}
