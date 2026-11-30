package com.ledgerpay.batch.domain;

import java.util.ArrayList;
import java.util.List;

/** A range of database IDs, both ends included. One partition of the statement job works on one range. */
public record IdRange(long min, long max) {

    /**
     * Cuts min..max into at most {@code parts} ranges of nearly equal size that together cover
     * every ID exactly once.
     */
    public static List<IdRange> split(long min, long max, int parts) {
        if (parts < 1) {
            throw new IllegalArgumentException("parts must be at least 1");
        }
        if (max < min) {
            return List.of(); // nothing to do
        }
        long total = max - min + 1;
        long size = (total + parts - 1) / parts; // total / parts, rounded up
        List<IdRange> ranges = new ArrayList<>();
        for (long start = min; start <= max; start += size) {
            ranges.add(new IdRange(start, Math.min(start + size - 1, max)));
        }
        return ranges;
    }
}
