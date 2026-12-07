package github.freshchromatic.chunkrevive.feature.scanning;

/** Persists how many chunks the latest completed scan of each world left unmarked because they were claimed. */
public interface ScanSkipStore {

    void saveClaimedSkips(String world, long chunks, long recordedAt);

    long totalClaimedSkips();
}
