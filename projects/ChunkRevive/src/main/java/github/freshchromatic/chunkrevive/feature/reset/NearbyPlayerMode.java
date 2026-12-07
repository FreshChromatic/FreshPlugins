package github.freshchromatic.chunkrevive.feature.reset;

import java.util.Locale;

/** What a deletion does when players are close enough to keep its target chunks loaded. */
public enum NearbyPlayerMode {

    WAIT, SUSPEND;

    public static NearbyPlayerMode parse(String raw, NearbyPlayerMode fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
