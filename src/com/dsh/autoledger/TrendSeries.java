package com.dsh.autoledger;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Sorted expenses are folded into local calendar buckets in one pass. */
final class TrendSeries {
    final List<String> labels = new ArrayList<>();
    final List<Long> values = new ArrayList<>();
    private final List<Long> ends = new ArrayList<>();
    private final long start;
    private int bucket;
    long max;

    static long weekBoundary(long now, int offset) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_MONTH, 7 * offset - (c.get(Calendar.DAY_OF_WEEK) + 5) % 7);
        return c.getTimeInMillis();
    }

    TrendSeries(long from, int period) {
        start = from;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(from);
        int count = period == 2 ? 12 : period == 1 ? 7 : c.getActualMaximum(Calendar.DAY_OF_MONTH);
        for (int i = 1; i <= count; i++) {
            if (period == 2) labels.add(i + "月");
            else if (period == 1) labels.add("一二三四五六日".substring(i - 1, i));
            else labels.add(i == 1 || i % 5 == 0 || i == count ? Integer.toString(i) : "");
            values.add(0L);
            c.add(period == 2 ? Calendar.MONTH : Calendar.DAY_OF_MONTH, 1);
            ends.add(c.getTimeInMillis());
        }
    }

    void addSorted(long ts, long cents) {
        if (ts < start) return;
        while (bucket < ends.size() && ts >= ends.get(bucket)) bucket++;
        if (bucket >= ends.size()) return;
        long sum = values.get(bucket) + cents;
        values.set(bucket, sum);
        max = Math.max(max, sum);
    }
}
