package github.freshchromatic.chunkrevive.feature.marking;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** How many chunks of one structure group (or none) are marked inside one anvil region. */
public record MarkRegionCount(String world, int regionX, int regionZ, @Nullable UUID structureGroupId, long chunks) {}
