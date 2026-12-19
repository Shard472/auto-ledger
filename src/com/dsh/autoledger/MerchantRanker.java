package com.dsh.autoledger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 统计页商户支出汇总（纯 Java，可单测）。 */
public final class MerchantRanker {

    public static final class Entry {
        public final String name;
        public final int count;
        public final long cents;
        public final boolean blank;

        Entry(String name, int count, long cents, boolean blank) {
            this.name = name;
            this.count = count;
            this.cents = cents;
            this.blank = blank;
        }
    }

    public static final class Result {
        public final List<Entry> merchants = new ArrayList<Entry>();
        public Entry blank;
        public long totalExpense;
    }

    private MerchantRanker() {
    }

    /**
     * 只统计指定时间范围内的支出（kind=0），按去除首尾空白后的商户全名分组。
     * 空商户/纯空格/null 单列在 blank，不参与商户数量与名次；同额按商户名升序。
     */
    public static Result expense(List<Txn> txns, long from, long to) {
        Result out = new Result();
        if (txns == null) return out;
        Map<String, Entry> grouped = new LinkedHashMap<String, Entry>();
        int blankCount = 0;
        long blankCents = 0;
        for (Txn t : txns) {
            if (t == null || t.kind != 0) continue;
            if (t.ts < from || t.ts >= to) continue;
            long cents = Math.max(0L, t.cents);
            out.totalExpense += cents;
            String name = t.merchant == null ? "" : t.merchant.trim();
            if (name.isEmpty()) {
                blankCount++;
                blankCents += cents;
                continue;
            }
            Entry e = grouped.get(name);
            if (e == null) {
                grouped.put(name, new Entry(name, 1, cents, false));
            } else {
                grouped.put(name, new Entry(name, e.count + 1, e.cents + cents, false));
            }
        }
        out.merchants.addAll(grouped.values());
        Collections.sort(out.merchants, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                int c = Long.compare(b.cents, a.cents);
                return c != 0 ? c : a.name.compareTo(b.name);
            }
        });
        if (blankCount > 0) out.blank = new Entry("未填写商户", blankCount, blankCents, true);
        return out;
    }
}
