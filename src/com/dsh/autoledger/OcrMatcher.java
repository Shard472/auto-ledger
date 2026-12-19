package com.dsh.autoledger;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 截图导入去重匹配（纯 Java，可单测）。 */
public final class OcrMatcher {

    public static final String R_IMAGE = "same-image";
    public static final String R_TRADE = "trade-no";
    public static final String R_EXACT = "exact";
    public static final String R_WEAK = "weak";

    public static final class Match {
        public final Txn existing;
        public final boolean strong;
        public final String reason;

        Match(Txn existing, boolean strong, String reason) {
            this.existing = existing;
            this.strong = strong;
            this.reason = reason;
        }
    }

    private static final Pattern IMAGE_MARKER = Pattern.compile("\\|img=([0-9a-fA-F]{8,})\\|row=(\\d+)");

    private OcrMatcher() {
    }

    /** raw 里的同图行标识（没有返回空串）。 */
    public static String imageMarker(String raw) {
        if (raw == null) return "";
        Matcher m = IMAGE_MARKER.matcher(raw);
        return m.find() ? "|img=" + m.group(1) + "|row=" + m.group(2) : "";
    }

    public static String rawFor(String kind, String digest, int row) {
        String d = digest == null ? "" : digest;
        if (d.isEmpty() || row < 0) return kind;
        return kind + "|img=" + d + "|row=" + row;
    }

    /**
     * 在尚未占用的已有记录中找这一笔的重复。
     * 强匹配：同图摘要+行号、交易号、确认时间+方向+金额+商户完全相同；
     * 弱匹配：±3 分钟内同额同向，只用于提示，由用户决定是否跳过。
     */
    public static Match find(Txn cand, List<Txn> existing, Set<Long> used) {
        if (cand == null || existing == null) return null;

        String marker = imageMarker(cand.raw);
        if (!marker.isEmpty()) {
            for (Txn e : existing) {
                if (e == null || used.contains(e.id)) continue;
                if (marker.equals(imageMarker(e.raw))) return new Match(e, true, R_IMAGE);
            }
        }

        String no = trim(cand.tradeNo);
        if (!no.isEmpty()) {
            for (Txn e : existing) {
                if (e == null || used.contains(e.id)) continue;
                if (sameImageDifferentRow(cand.raw, e.raw)) continue;
                if (no.equals(trim(e.tradeNo))) return new Match(e, true, R_TRADE);
            }
        }

        if (cand.ts > 0) {
            String m = trim(cand.merchant);
            for (Txn e : existing) {
                if (e == null || used.contains(e.id)) continue;
                if (sameImageDifferentRow(cand.raw, e.raw)) continue;
                if (e.ts != cand.ts || e.cents != cand.cents || e.kind != cand.kind) continue;
                if (!m.equals(trim(e.merchant))) continue;
                return new Match(e, true, R_EXACT);
            }
            Txn near = null;
            long best = Long.MAX_VALUE;
            for (Txn e : existing) {
                if (e == null || used.contains(e.id)) continue;
                if (sameImageDifferentRow(cand.raw, e.raw)) continue;
                long d = Math.abs(e.ts - cand.ts);
                if (d > 180000L) continue;
                if (e.cents != cand.cents || e.kind != cand.kind) continue;
                if (d < best) {
                    best = d;
                    near = e;
                }
            }
            if (near != null) return new Match(near, false, R_WEAK);
        }
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * 同一张截图里不同行的两笔，即使时间/金额/商户完全一样，也必须是独立交易。
     * 不能因为第一行已入账，就把第二行当成重复；否则“同图两笔同额同商户”永远只能进一笔。
     */
    private static boolean sameImageDifferentRow(String candRaw, String existingRaw) {
        String a = candRaw == null ? "" : candRaw;
        String b = existingRaw == null ? "" : existingRaw;
        Matcher c = IMAGE_MARKER.matcher(a);
        if (!c.find()) return false;
        Matcher e = IMAGE_MARKER.matcher(b);
        if (!e.find()) return false;
        return c.group(1).equals(e.group(1)) && !c.group(2).equals(e.group(2));
    }
}
