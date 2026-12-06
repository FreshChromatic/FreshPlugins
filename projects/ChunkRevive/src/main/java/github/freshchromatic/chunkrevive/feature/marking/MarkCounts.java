package github.freshchromatic.chunkrevive.feature.marking;

public record MarkCounts(long total, long structure) {

    public long independent() {
        return total - structure;
    }

    public MarkCounts plus(MarkedChunk chunk, int delta) {
        return new MarkCounts(total + delta, structure + (chunk.structureGroupId() != null ? delta : 0));
    }
}
