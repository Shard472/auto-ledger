package com.dsh.autoledger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 账单导入配对（纯 Java，可单测）。
 *
 * 规则（按优先级）：
 * 1. 稳定交易号相同 → 同一笔，补全已有记录（已被占用的 ID 不再参与后续配对）。
 * 2. 同秒 + 同额 + 同方向 + 商户不冲突 → 已存在，占用 ID 并安全补全。
 * 3. 本次文件里前面已经出现过完全相同的一行 → 跳过。
 * 4. ±3 分钟内同额同向、来源是自动/手动/截图（不是另一份文件导入），且商户不冲突 → 补全。
 * 5. 都不满足 → 新增。
 *
 * 文件导入记录（source=2 且 raw 以 csv: 开头）绝不互相按时间窗配对；
 * 这是为了修掉「A 导入后，B 被误判成 A 的补全」吞掉一笔的问题。
 */
public final class ImportPlanner {

    public static final long NEARBY_MS = 180000L;

    public static final int ADD = 0;
    public static final int SKIP = 1;
    public static final int ENRICH = 2;

    public static final class Op {
        public final int action;
        public final Txn row;
        public final long targetId;
        /** 原文件第几行（1 起），用于失败定位。 */
        public final int rowNo;

        Op(int action, Txn row, long targetId, int rowNo) {
            this.action = action;
            this.row = row;
            this.targetId = targetId;
            this.rowNo = rowNo;
        }
    }

    public static final class Plan {
        public boolean forceAll;
        public final List<Op> ops = new ArrayList<Op>();
        public int added;
        public int duplicates;
        public int enriched;

        public boolean hasDuplicates() {
            return duplicates > 0;
        }
    }

    private ImportPlanner() {
    }

    public static Plan plan(List<Txn> rows, List<Txn> existing, boolean forceAll) {
        Plan plan = new Plan();
        plan.forceAll = forceAll;
        if (rows == null || rows.isEmpty()) return plan;

        List<Txn> pool = existing == null ? new ArrayList<Txn>() : existing;
        Set<Long> used = new HashSet<Long>();
        Set<String> seenInFile = new HashSet<String>();

        int rowNo = 0;
        for (Txn row : rows) {
            rowNo++;
            if (row == null) continue;
            if (forceAll) {
                plan.ops.add(new Op(ADD, row, 0, rowNo));
                plan.added++;
                continue;
            }

            String key = rowKey(row);
            if (key != null && seenInFile.contains(key)) {
                // 同一份文件里前面已经处理过完全相同的行，不再重复入账。
                plan.ops.add(new Op(SKIP, row, 0, rowNo));
                plan.duplicates++;
                continue;
            }

            // 1) 稳定交易号优先。
            Txn byTradeNo = findTradeMatch(row, pool, used);
            if (byTradeNo != null) {
                used.add(byTradeNo.id);
                plan.ops.add(new Op(ENRICH, row, byTradeNo.id, rowNo));
                plan.duplicates++;
                plan.enriched++;
                if (key != null) seenInFile.add(key);
                continue;
            }

            // 2) 同秒 + 同额 + 同方向（商户不冲突）→ 已存在，精确命中也要占用 ID。
            //    仍然补全空商户/分类/备注，但绝不覆盖已有的不同商户。
            Txn exact = findExact(row, pool, used);
            if (exact != null) {
                used.add(exact.id);
                plan.ops.add(new Op(ENRICH, row, exact.id, rowNo));
                plan.duplicates++;
                plan.enriched++;
                if (key != null) seenInFile.add(key);
                continue;
            }

            // 3) 只与自动 / 手动 / 截图来源做 ±3 分钟配对；文件记录不参与。
            Txn near = findNearby(row, pool, used);
            if (near != null) {
                used.add(near.id);
                plan.ops.add(new Op(ENRICH, row, near.id, rowNo));
                plan.enriched++;
                if (key != null) seenInFile.add(key);
                continue;
            }

            // 4) 新增。
            plan.ops.add(new Op(ADD, row, 0, rowNo));
            plan.added++;
            if (key != null) seenInFile.add(key);
        }
        return plan;
    }

    private static Txn findTradeMatch(Txn row, List<Txn> pool, Set<Long> used) {
        String no = trim(row.tradeNo);
        if (no.isEmpty()) return null;
        for (Txn e : pool) {
            if (e == null || used.contains(e.id)) continue;
            if (no.equals(trim(e.tradeNo))) return e;
        }
        return null;
    }

    private static Txn findExact(Txn row, List<Txn> pool, Set<Long> used) {
        for (Txn e : pool) {
            if (e == null || used.contains(e.id)) continue;
            if (e.ts != row.ts || e.cents != row.cents || e.kind != row.kind) continue;
            if (tradeConflict(row, e)) continue;
            if (!merchantCompatible(row.merchant, e.merchant)) continue;
            return e;
        }
        return null;
    }

    private static Txn findNearby(Txn row, List<Txn> pool, Set<Long> used) {
        Txn best = null;
        long bestDist = Long.MAX_VALUE;
        int bestHasMerchant = -1;
        for (Txn e : pool) {
            if (e == null || used.contains(e.id)) continue;
            long dist = Math.abs(e.ts - row.ts);
            if (dist > NEARBY_MS) continue;
            if (e.cents != row.cents || e.kind != row.kind) continue;
            if (tradeConflict(row, e)) continue;
            if (!canMergeSource(e)) continue;
            if (!merchantCompatible(row.merchant, e.merchant)) continue;
            int hasMerchant = trim(e.merchant).isEmpty() ? 0 : 1;
            if (best == null || hasMerchant > bestHasMerchant
                    || (hasMerchant == bestHasMerchant && dist < bestDist)) {
                best = e;
                bestDist = dist;
                bestHasMerchant = hasMerchant;
            }
        }
        return best;
    }

    /** 文件导入记录不参与时间窗配对；截图来源必须能被明确识别，来源不明的记录也不参与。 */
    private static boolean canMergeSource(Txn e) {
        if (e.source == 0 || e.source == 1) return true;
        if (e.source != 2) return false;
        String raw = e.raw == null ? "" : e.raw;
        if (raw.startsWith("ocr:")) return true;
        return e.note != null && e.note.indexOf("截图识别") >= 0;
    }

    private static boolean tradeConflict(Txn a, Txn b) {
        String x = trim(a.tradeNo);
        String y = trim(b.tradeNo);
        return !x.isEmpty() && !y.isEmpty() && !x.equals(y);
    }

    private static boolean merchantCompatible(String a, String b) {
        String x = trim(a);
        String y = trim(b);
        return x.isEmpty() || y.isEmpty() || x.equalsIgnoreCase(y);
    }

    private static String rowKey(Txn row) {
        String no = trim(row.tradeNo);
        if (!no.isEmpty()) return "no:" + no;
        return "exact:" + row.ts + "|" + row.cents + "|" + row.kind + "|" + trim(row.merchant);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
