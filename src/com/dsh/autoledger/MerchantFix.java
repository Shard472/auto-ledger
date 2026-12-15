package com.dsh.autoledger;

import java.util.ArrayList;
import java.util.List;

/**
 * 截图 OCR 商户名纠错：把认错字 / 多字 / 截断的商户名对齐到账本里已有的标准商户名。
 * 纯 Java，可单测。只做高置信匹配（完全相同、截断前缀、包含、编辑距离 1），拿不准就原样返回。
 */
public final class MerchantFix {

    public static final class Result {
        public String name = "";
        public String from = "";
        public boolean corrected;
    }

    /**
     * @param ocr     OCR 认出来的商户名
     * @param memory  商户记忆里的商户名（用户确认过的分类对应的商户）
     * @param history 账本历史商户名（按出现次数从多到少）
     */
    public static Result fix(String ocr, List<String> memory, List<String> history) {
        Result r = new Result();
        r.from = ocr == null ? "" : ocr.trim();
        r.name = r.from;
        String q = norm(r.from);                 // 去掉省略号后的核心
        if (q.length() < 2) return r;

        // 截断：账单里显示成「扫二维码付款-给示例小吃……」时，去掉尾巴再前缀匹配
        String rawNorm = normKeepEllipsis(r.from);
        boolean truncated = rawNorm.length() > q.length() && q.length() >= 4;

        List<String> mem = clean(memory);
        List<String> his = clean(history);

        // 1) 完全相同 / 截断前缀 / 包含关系：记忆表优先，其次历史
        String hit = structured(q, truncated, mem);
        if (hit == null) hit = structured(q, truncated, his);
        if (hit != null) {
            r.name = hit;
            r.corrected = !norm(hit).equals(q);
            return r;
        }

        // 2) 编辑距离 ≤ 1（长度 ≥ 3）：先看记忆表，再看历史
        String best = fuzzy(q, mem);
        if (best == null) best = fuzzy(q, his);
        if (best != null) {
            r.name = best;
            r.corrected = !norm(best).equals(q);
        }
        return r;
    }

    private static String structured(String q, boolean truncated, List<String> cands) {
        for (String c : cands) {
            String cn = norm(c);
            if (cn.length() < 2) continue;
            if (cn.equals(q)) return c;                                   // 完全一致
            if (truncated && cn.startsWith(q) && cn.length() > q.length()) return c;   // OCR 截断
            if (q.length() >= 6 && cn.startsWith(q) && cn.length() - q.length() <= 6) return c;  // OCR 丢了后缀
            if (cn.length() >= 6 && q.startsWith(cn) && q.length() - cn.length() <= 4) return c; // OCR 多了后缀
        }
        return null;
    }

    private static String fuzzy(String q, List<String> cands) {
        if (q.length() < 3) return null;
        String best = null;
        for (String c : cands) {
            String cn = norm(c);
            if (cn.length() < 3) continue;
            if (Math.abs(cn.length() - q.length()) > 1) continue;
            if (dist1(q, cn) <= 1) {
                best = c;
                break;   // 列表已按可信度排序，取第一个
            }
        }
        return best;
    }

    private static List<String> clean(List<String> in) {
        List<String> out = new ArrayList<String>();
        if (in == null) return out;
        List<String> seen = new ArrayList<String>();
        for (String s : in) {
            if (s == null) continue;
            String t = s.trim();
            String k = norm(t);
            if (k.length() < 2 || seen.contains(k)) continue;
            seen.add(k);
            out.add(t);
        }
        return out;
    }

    /** 匹配用的归一化：去空白、转小写、去掉省略号 */
    static String norm(String s) {
        if (s == null) return "";
        String t = s.replace("……", "").replace("…", "").replace("...", "").replace("．", "");
        return normKeepEllipsis(t);
    }

    /** 同 norm，但保留省略号（用来判断 OCR 结果是不是被账单截断了） */
    static String normKeepEllipsis(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '\u00a0') continue;
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** 编辑距离是否 ≤ 1（长度差 > 1 直接判 2） */
    public static int dist1(String a, String b) {
        int n = a.length(), m = b.length();
        if (Math.abs(n - m) > 1) return 2;
        if (n == m) {
            int diff = 0;
            for (int i = 0; i < n; i++) {
                if (a.charAt(i) != b.charAt(i) && ++diff > 1) return 2;
            }
            return diff;
        }
        String s = n < m ? a : b;
        String l = n < m ? b : a;
        int i = 0, j = 0, skip = 0;
        while (i < s.length() && j < l.length()) {
            if (s.charAt(i) == l.charAt(j)) {
                i++;
                j++;
            } else {
                j++;
                skip++;
                if (skip > 1) return 2;
            }
        }
        skip += (l.length() - j);
        return skip <= 1 ? 1 : 2;
    }
}
