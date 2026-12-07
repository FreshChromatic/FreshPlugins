package github.freshchromatic.chunkrevive.feature.reset;

import java.util.ArrayList;
import java.util.List;

final class DeletionProgress {

    record Amount(long count, long bytes) {}

    record Update(List<Amount> reports, Amount total) {}

    private int     pendingCount;
    private long    pendingBytes;
    private long    totalCount;
    private long    totalBytes;
    private boolean reported;
    private long    lastReportMillis = Long.MIN_VALUE;

    List<Amount> record(int completed, long releasedBytes, int interval) {
        return record(completed, releasedBytes, interval, 0L, 0L);
    }

    List<Amount> record(int completed, long releasedBytes, int interval, long minGapMillis, long nowMillis) {
        pendingCount += completed;
        pendingBytes += releasedBytes;
        totalCount += completed;
        totalBytes += releasedBytes;
        int reportEvery = Math.max(1, interval);
        if (pendingCount < reportEvery || withinGap(minGapMillis, nowMillis)) {
            return List.of();
        }
        List<Amount> reports = new ArrayList<>();
        while (pendingCount >= reportEvery) {
            long reportBytes = pendingBytes <= 0L || reportEvery >= pendingCount ? pendingBytes
                : Math.round((double) pendingBytes * reportEvery / pendingCount);
            reports.add(new Amount(reportEvery, reportBytes));
            reported = true;
            pendingCount -= reportEvery;
            pendingBytes -= reportBytes;
        }
        lastReportMillis = nowMillis;
        return List.copyOf(reports);
    }

    Update finish() {
        List<Amount> reports = reported && pendingCount > 0 ? List.of(new Amount(pendingCount, pendingBytes))
            : List.of();
        Amount total = new Amount(totalCount, totalBytes);
        reset();
        return new Update(reports, total);
    }

    void reset() {
        pendingCount = 0;
        pendingBytes = 0L;
        totalCount = 0L;
        totalBytes = 0L;
        reported = false;
        lastReportMillis = Long.MIN_VALUE;
    }

    private boolean withinGap(long minGapMillis, long nowMillis) {
        return minGapMillis > 0L && lastReportMillis != Long.MIN_VALUE && nowMillis - lastReportMillis < minGapMillis;
    }
}
