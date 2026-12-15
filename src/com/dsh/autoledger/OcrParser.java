package com.dsh.autoledger;

import java.util.Calendar;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把截图 OCR 出来的文字解析成账目（纯 Java，可单测）。
 * 只做"尽量猜"，最终由用户在确认/勾选弹窗里改。
 */
public final class OcrParser {

    public static final class Hit {
        public long cents;             // 0 = 没认出金额
        public long ts;                // 0 = 没认出时间（用当前时间）
        public int kind = 0;           // 0 支出 / 1 收入
        public String merchant = "";
        public String category = "";
        public boolean uncertain;      // 金额行置信度偏低：弹窗里标「请核对」
        public boolean kindUncertain;  // 金额符号和状态文案冲突：提示核对收支方向
        public long altCents;          // 放大复核读到的另一个金额（0=没复核/一致）
        public int altKind = -1;       // 放大复核读到的收支方向（-1=没复核）
        public int amtCenter;          // 金额行的纵向中心（像素），二次复核用
        public int amtTol;             // 金额行高度容差（像素）
        public String correctedFrom = "";   // 商户名被账本纠正前的原文（空=没纠正）
    }

    /** 低于这个置信度的金额行会标「请核对」（3/5 这类数字最容易认错） */
    public static final float LOW_CONF = 0.80f;

    private static final String[] LABELS = {
            "收款方", "收款人", "商户名称", "商户", "商家", "收款商户", "付款给", "对方", "交易对方"
    };

    private static final Pattern TIME = Pattern.compile(
            "(\\d{4})\\s*[-/年]\\s*(\\d{1,2})\\s*[-/月]\\s*(\\d{1,2})\\s*日?[\\sT]*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?");

    /** 账单列表里的完整日期：2026-12-13 17:58 / 2026年12月13日 17:58 */
    private static final Pattern BILL_FULL_TIME = Pattern.compile(
            "(20\\d{2})\\s*[-/年]\\s*(\\d{1,2})\\s*[-/月]\\s*(\\d{1,2})\\s*日?[\\sT]*([01]?\\d|2[0-3]):(\\d{2})(?::\\d{2})?");
    /** 账单列表里的月日：12月13日 17:58（没有年份，用账单头部的年份或今年） */
    private static final Pattern BILL_MD_TIME = Pattern.compile(
            "(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日[\\s]*([01]?\\d|2[0-3]):(\\d{2})");
    /** 部分版本账单列表用 12-13 17:58 / 12/13 17:58 */
    private static final Pattern BILL_NUM_MD_TIME = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s*[-/]\\s*(\\d{1,2})\\s+([01]?\\d|2[0-3]):(\\d{2})(?!\\d)");
    /** 支付宝账单列表常用相对日期：今天 09:07 / 昨天 20:15 / 前天 08:30 */
    private static final Pattern BILL_REL_TIME = Pattern.compile(
            "(今天|昨天|前天)\\s*([01]?\\d|2[0-3]):(\\d{2})");
    /** 账单列表里的金额：-18.00 / +33.00（带正负号） */
    private static final Pattern SIGNED_AMOUNT = Pattern.compile(
            "([+-])\\s*[¥￥]?\\s*(\\d[\\d,]*\\.\\d{2})");
    /** 只由金额组成的行（没有商户名时，商户名在上一行） */
    private static final Pattern AMOUNT_ONLY = Pattern.compile(
            "^[¥￥]?\\s*([+-])?\\s*(\\d[\\d,]*\\.\\d{2})\\s*$");

    /** 单笔页面上的金额标签：优先按标签取，避免取到原价/优惠/余额（顺序=优先级） */
    private static final Pattern[] LABELED_PAY = {
            Pattern.compile("(?:实付款|实付金额|实付|实际支付|实际付款)\\s*[:：]?\\s*[¥￥]?\\s*(\\d[\\d,]*(?:\\.\\d{1,2})?)"),
            Pattern.compile("(?:支付金额|付款金额|交易金额|付款总额)\\s*[:：]?\\s*[¥￥]?\\s*(\\d[\\d,]*(?:\\.\\d{1,2})?)")
    };
    /** 合计类标签：前面带「优惠/红包/立减/积分/余额/原价/退款」时不算实付 */
    private static final Pattern[] LABELED_TOTAL = {
            Pattern.compile("(?:应付金额|应付|合计|总计|共计)\\s*[:：]?\\s*[¥￥]?\\s*(\\d[\\d,]*(?:\\.\\d{1,2})?)")
    };
    /** 原价/订单金额类：只在没有更准的标签时才用 */
    private static final Pattern[] LABELED_ORDER = {
            Pattern.compile("(?:订单金额|商品总价|商品金额)\\s*[:：]?\\s*[¥￥]?\\s*(\\d[\\d,]*(?:\\.\\d{1,2})?)")
    };
    private static final Pattern NEG_PREFIX = Pattern.compile("(?:优惠|红包|立减|积分|折扣|余额|原价|退款|退回|减免)");
    private static final Pattern YEAR = Pattern.compile("(20\\d{2})\\s*(?:年|[-/])");
    private static final Pattern AMOUNT_TOKEN = Pattern.compile(
            "[¥￥]\\s*\\d[\\d,]*\\.\\d{1,2}|\\d[\\d,]*\\.\\d{1,2}\\s*元|\\d[\\d,]*\\.\\d{2}");
    /** 带正负号的金额：-17.23 / -¥17.23 / +¥3.00（符号在货币符号前后都能认） */
    private static final Pattern SIGNED_AMOUNT_TOKEN = Pattern.compile(
            "([+-])\\s*[¥￥]?\\s*(\\d[\\d,]*\\.\\d{1,2})");

    /** ML Kit 的一行文字（带纵向坐标与置信度） */
    public static final class Line {
        public final String text;
        public final int top;
        public final int bottom;
        public final int left;
        public final float confidence;

        public Line(String text, int top, int bottom, int left) {
            this(text, top, bottom, left, 1f);
        }

        public Line(String text, int top, int bottom, int left, float confidence) {
            this.text = text == null ? "" : text;
            this.top = top;
            this.bottom = bottom;
            this.left = left;
            this.confidence = confidence;
        }
    }

    /** 多笔账单截图解析结果 */
    public static final class Bill {
        public boolean billLike;
        public final java.util.List<Hit> items = new java.util.ArrayList<Hit>();
    }

    private static final String[] BILL_NOISE = {
            "账单", "筛选交易", "查找交易", "收支统计", "全部交易", "收支明细", "搜索", "统计",
            "本月", "上月", "已全部加载", "没有更多", "支出统计", "收入统计",
            "搜索交易记录", "翻翻账单有惊喜", "收支分析", "全部", "支出", "收入", "转账", "退款", "筛选"
    };

    /** 支付宝账单列表里商户下方的分类 / 状态行，不能当成商户 */
    private static final String[] BILL_AUX = {
            "餐饮美食", "日用百货", "文化休闲", "交通出行", "服饰装扮", "数码电器", "家居生活",
            "医疗健康", "教育培训", "运动户外", "母婴亲子", "美妆护肤", "酒店旅游", "生活服务",
            "充值缴费", "转账红包", "投资理财", "保险", "公益", "其他",
            "等待确认收货", "等待付款", "交易成功", "支付成功", "退款成功", "已到账", "已收钱",
            "交易关闭", "已全额退款", "已完成", "退款中"
    };

    /**
     * OCR 常把半角符号认成全角/数学符号：统一成半角，避免金额行漏识别。
     * 只处理符号、全角数字和全角点，不动中文标点（商户名里可能有）。
     */
    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '＋': sb.append('+'); break;
                case '－': sb.append('-'); break;
                case '−': sb.append('-'); break;   // U+2212 数学减号
                case '–': sb.append('-'); break;   // U+2013
                case '—': sb.append('-'); break;   // U+2014
                case '．': sb.append('.'); break;
                case '￥': sb.append('¥'); break;
                default:
                    if (c >= '０' && c <= '９') sb.append((char) ('0' + (c - '０')));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    private static long toCents(String s) {
        if (s == null) return -1;
        return Rules.toCents(s.replace(",", "").trim());
    }

    /** 先按「实付 / 支付金额 / 合计」等标签取金额；取不到再交给通用规则 */
    static long findLabeledAmount(String text) {
        for (Pattern p : LABELED_PAY) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                long c = toCents(m.group(1));
                if (c > 0) return c;
            }
        }
        for (Pattern p : LABELED_TOTAL) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                int from = Math.max(0, m.start() - 6);
                String pre = text.substring(from, m.start());
                if (NEG_PREFIX.matcher(pre).find()) continue;   // 优惠合计 / 红包总计…
                long c = toCents(m.group(1));
                if (c > 0) return c;
            }
        }
        for (Pattern p : LABELED_ORDER) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                long c = toCents(m.group(1));
                if (c > 0) return c;
            }
        }
        return 0;
    }

    /**
     * 解析「账单列表」截图（一图多笔）。
     * ML Kit 的文字块顺序≠阅读顺序（先左列商户/日期、再右列金额），按纵向坐标聚成视觉行，
     * 同行里「商户 + 金额」配对、下一行日期归上一笔；汇总行（支出¥… 收入¥…）只取合计值，不当交易。
     */
    public static Bill parseBill(java.util.List<Line> lines) {
        Bill out = new Bill();
        if (lines == null || lines.isEmpty()) return out;

        // 归一化符号/全角数字（保留原坐标与置信度）
        java.util.List<Line> norm = new java.util.ArrayList<Line>(lines.size());
        for (Line l : lines) {
            String t = normalize(l.text);
            norm.add(t.equals(l.text) ? l : new Line(t, l.top, l.bottom, l.left, l.confidence));
        }
        lines = norm;

        int year = Calendar.getInstance().get(Calendar.YEAR);
        for (Line l : lines) {
            Matcher ym = YEAR.matcher(l.text);
            if (ym.find()) {
                year = Integer.parseInt(ym.group(1));
                break;
            }
        }

        int dateCount = 0, amtCount = 0;
        for (Line l : lines) {
            String s = l.text.trim();
            if (s.isEmpty()) continue;
            if (billTime(s, year) > 0) dateCount++;
            if (SIGNED_AMOUNT.matcher(s).find() || AMOUNT_ONLY.matcher(s).find()) amtCount++;
        }
        if (dateCount < 2 || amtCount < 2) return out;
        out.billLike = true;

        // 按纵向位置聚成视觉行
        java.util.List<Line> sorted = new java.util.ArrayList<Line>(lines);
        java.util.Collections.sort(sorted, new java.util.Comparator<Line>() {
            @Override
            public int compare(Line a, Line b) {
                int ca = (a.top + a.bottom) / 2;
                int cb = (b.top + b.bottom) / 2;
                if (ca != cb) return ca - cb;
                return a.left - b.left;
            }
        });
        java.util.List<java.util.List<Line>> rows = new java.util.ArrayList<java.util.List<Line>>();
        for (Line l : sorted) {
            if (l.text.trim().isEmpty()) continue;
            int cy = (l.top + l.bottom) / 2;
            int tol = Math.max(18, (int) ((l.bottom - l.top) * 0.75));
            if (!rows.isEmpty()) {
                java.util.List<Line> last = rows.get(rows.size() - 1);
                int ly = 0;
                for (Line x : last) ly += (x.top + x.bottom) / 2;
                ly /= last.size();
                if (Math.abs(cy - ly) <= tol) {
                    last.add(l);
                    continue;
                }
            }
            java.util.List<Line> row = new java.util.ArrayList<Line>();
            row.add(l);
            rows.add(row);
        }

        String pendingMerchant = "";
        long pendingTime = 0;
        for (java.util.List<Line> row : rows) {
            java.util.Collections.sort(row, new java.util.Comparator<Line>() {
                @Override
                public int compare(Line a, Line b) {
                    return a.left - b.left;
                }
            });
            StringBuilder all = new StringBuilder();
            for (Line x : row) all.append(x.text).append(' ');
            String rowText = all.toString().trim();

            // 顶部汇总行（支出¥… 收入¥…）：一律跳过，既不当交易，也不拿来算账/校验
            // —— 截图可能没截全，顶部合计不一定等于可见明细之和，不能依赖它。
            if (rowText.contains("支出") && rowText.contains("收入")) continue;
            if (rowText.matches("^支出\\s*[¥￥]?\\s*[\\d,]+\\.\\d{1,2}\\s*$")) continue;
            if (rowText.matches("^收入\\s*[¥￥]?\\s*[\\d,]+\\.\\d{1,2}\\s*$")) continue;
            if (isBillNoise(rowText)) continue;

            Line amountLine = null;
            Line dateLine = null;
            StringBuilder merchantBuf = new StringBuilder();
            for (Line x : row) {
                String s = x.text.trim();
                if (s.isEmpty()) continue;
                if (dateLine == null && billTime(s, year) > 0) {
                    dateLine = x;
                    continue;
                }
                if (amountLine == null) {
                    Matcher am = SIGNED_AMOUNT.matcher(s);
                    if (am.find()) {
                        amountLine = x;
                        // 商户名和金额在同一行时，金额前面的文字就是商户
                        String prefix = s.substring(0, am.start()).trim();
                        if (!prefix.isEmpty()) {
                            if (merchantBuf.length() > 0) merchantBuf.append(' ');
                            merchantBuf.append(prefix);
                        }
                        continue;
                    }
                }
                if (merchantBuf.length() > 0) merchantBuf.append(' ');
                merchantBuf.append(s);
            }
            String merchant = merchantBuf.toString().trim();

            if (dateLine != null) {
                long t = billTime(dateLine.text, year);
                if (t > 0) {
                    if (amountLine == null) {
                        // 只有日期：补给上一笔
                        for (int i = out.items.size() - 1; i >= 0; i--) {
                            if (out.items.get(i).ts == 0) {
                                out.items.get(i).ts = t;
                                break;
                            }
                        }
                    } else {
                        pendingTime = t;
                    }
                }
            }

            if (amountLine == null) {
                if (!merchant.isEmpty() && !looksLikeHeader(merchant) && !isBillAux(merchant)) {
                    pendingMerchant = merchant;
                }
                continue;
            }

            Matcher am = SIGNED_AMOUNT.matcher(amountLine.text);
            if (!am.find()) continue;
            String sign = am.group(1);
            long cents = toCents(am.group(2));
            if (cents <= 0) continue;

            if (merchant.isEmpty()) merchant = pendingMerchant;
            merchant = merchant.replaceAll("[\\s:：\\-]+$", "").trim();
            if (merchant.isEmpty() || merchant.length() < 2 || looksLikeHeader(merchant)) {
                pendingMerchant = "";
                continue;
            }

            Hit h = new Hit();
            h.cents = cents;
            h.kind = "+".equals(sign) ? 1 : 0;
            h.merchant = merchant;
            h.ts = pendingTime;
            h.category = Rules.guessCategory(merchant, merchant, h.kind);
            h.uncertain = amountLine.confidence > 0f && amountLine.confidence < LOW_CONF;
            h.amtCenter = (amountLine.top + amountLine.bottom) / 2;
            h.amtTol = Math.max(20, amountLine.bottom - amountLine.top);
            out.items.add(h);
            pendingMerchant = "";
            pendingTime = 0;
        }
        return out;
    }

    /**
     * 金额二次复核：拿「放大后的右列金额区」再识别一遍，和第一次的金额逐行比对。
     * 对不上的行标 uncertain 并记下复核值 altCents（3/5 这类数字最容易认错，两次不一致就提示人看）。
     * @param amountLines 复核图里的行（已换算回原图坐标）
     * @return 不一致的行数
     */
    public static int recheckAmounts(Bill bill, java.util.List<Line> amountLines) {
        if (bill == null || amountLines == null) return 0;
        int mismatches = 0;
        for (Hit h : bill.items) {
            if (h.amtCenter <= 0) continue;
            long bestCents = 0;
            int bestKind = -1;
            int bestDist = Integer.MAX_VALUE;
            for (Line l : amountLines) {
                String s = normalize(l.text);
                Matcher m = SIGNED_AMOUNT.matcher(s);
                if (!m.find()) continue;
                int cy = (l.top + l.bottom) / 2;
                int dist = Math.abs(cy - h.amtCenter);
                if (dist > h.amtTol) continue;
                long c = toCents(m.group(2));
                if (c <= 0) continue;
                if (dist < bestDist) {
                    bestDist = dist;
                    bestCents = c;
                    bestKind = "+".equals(m.group(1)) ? 1 : 0;
                }
            }
            if (bestCents > 0 && (bestCents != h.cents || bestKind != h.kind)) {
                h.uncertain = true;
                h.altCents = bestCents;
                h.altKind = bestKind;
                mismatches++;
            }
        }
        return mismatches;
    }
    /** 账单列表日期：完整日期 / 月日 / 12-13 / 今天、昨天、前天；解析失败返回 0。 */
    private static long billTime(String line, int headerYear) {
        if (line == null) return 0;
        String s = normalize(line);
        Matcher m = BILL_FULL_TIME.matcher(s);
        if (m.find()) {
            return makeMillis(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)),
                    Integer.parseInt(m.group(5)));
        }
        m = BILL_REL_TIME.matcher(s);
        if (m.find()) {
            return relativeMillis(m.group(1), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
        }
        m = BILL_MD_TIME.matcher(s);
        if (m.find()) {
            return makeMillis(headerYear, Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)));
        }
        m = BILL_NUM_MD_TIME.matcher(s);
        if (m.find()) {
            return makeMillis(headerYear, Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)));
        }
        return 0;
    }

    private static long makeMillis(int year, int mo, int d, int hh, int mm) {
        try {
            if (year < 2000 || year > 2100 || mo < 1 || mo > 12 || d < 1 || d > 31
                    || hh < 0 || hh > 23 || mm < 0 || mm > 59) return 0;
            Calendar c = Calendar.getInstance();
            c.setLenient(false);
            c.set(year, mo - 1, d, hh, mm, 0);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 支付宝账单列表的相对日期按解析当天计算：今天 / 昨天 / 前天。 */
    private static long relativeMillis(String label, int hh, int mm) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hh);
        c.set(Calendar.MINUTE, mm);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if ("昨天".equals(label)) c.add(Calendar.DAY_OF_MONTH, -1);
        else if ("前天".equals(label)) c.add(Calendar.DAY_OF_MONTH, -2);
        return c.getTimeInMillis();
    }

    private static boolean isBillNoise(String line) {
        for (String n : BILL_NOISE) {
            if (line.equals(n)) return true;
        }
        if (line.matches("^\\d{1,2}:\\d{2}$")) return true;
        if (line.matches("^20\\d{2}年\\d{1,2}月.*$")) return true;
        return line.matches("^\\d{1,2}月$");
    }

    private static boolean looksLikeHeader(String line) {
        if (line.length() > 30) return true;
        if (line.matches("^20\\d{2}年\\d{1,2}月.*$")) return true;
        return line.matches(".*(筛选|查找|统计|账单|收支).*");
    }

    /** 支付宝列表里商户下方的分类和状态：整行都由这些词组成时才忽略，避免误伤真实商户名。 */
    private static boolean isBillAux(String line) {
        if (line == null) return false;
        String[] parts = line.trim().split("\\s+");
        boolean any = false;
        for (String p : parts) {
            if (p.isEmpty()) continue;
            boolean hit = false;
            for (String w : BILL_AUX) {
                if (p.equals(w)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) return false;
            any = true;
        }
        return any;
    }

    public static Hit parse(String ocrText) {
        Hit h = new Hit();
        if (ocrText == null || ocrText.trim().isEmpty()) return h;
        String text = normalize(ocrText.trim());

        long cents = findLabeledAmount(text);
        if (cents <= 0) cents = Rules.findCents(text);
        h.cents = cents > 0 ? cents : 0;
        decideKind(h, text, h.cents);
        h.merchant = findMerchant(text);
        h.ts = findTime(text);
        h.category = Rules.guessCategory(h.merchant, text, h.kind);
        return h;
    }

    /**
     * 收支方向：明确退款到账/退款成功优先；否则看主金额符号；再否则看状态文案。
     * 符号和状态冲突时仍给一个方向，但标 kindUncertain，让确认弹窗里提示核对。
     */
    private static void decideKind(Hit h, String text, long cents) {
        int sign = amountSign(text, cents);
        boolean refundSuccess = Rules.hasRefundSuccess(text);
        boolean income = Rules.hasIncomeSignal(text);
        boolean expense = Rules.hasExpenseSignal(text);

        if (refundSuccess) {
            h.kind = 1;
            h.kindUncertain = sign < 0 || expense;
        } else if (sign == 2) {
            h.kind = Rules.guessKind(text);
            h.kindUncertain = true;
        } else if (sign == 1) {
            h.kind = 1;
            h.kindUncertain = expense;
        } else if (sign == -1) {
            h.kind = 0;
            h.kindUncertain = income;
        } else {
            h.kind = Rules.guessKind(text);
            h.kindUncertain = income && expense;
        }
    }

    /**
     * 主金额前面的符号：-1 支出、+1 收入、0 没有符号、2 同一金额出现互相矛盾的符号。
     */
    static int amountSign(String text, long cents) {
        if (text == null || cents <= 0) return 0;
        Matcher m = SIGNED_AMOUNT_TOKEN.matcher(normalize(text));
        int found = 0;
        while (m.find()) {
            if (toCents(m.group(2)) != cents) continue;
            int s = "-".equals(m.group(1)) ? -1 : 1;
            if (found == 0) found = s;
            else if (found != s) return 2;
        }
        return found;
    }

    /** 带 OCR 行信息：金额所在行置信度偏低时标 uncertain */
    public static Hit parse(String ocrText, java.util.List<Line> lines) {
        Hit h = parse(ocrText);
        if (h.cents <= 0 || lines == null || lines.isEmpty()) return h;
        float conf = 1f;
        boolean found = false;
        for (Line l : lines) {
            String s = normalize(l.text);
            if (!mentionsAmount(s, h.cents)) continue;
            if (l.confidence > 0f && l.confidence < conf) conf = l.confidence;
            found = true;
        }
        if (found && conf < LOW_CONF) h.uncertain = true;
        return h;
    }

    /** 这一行文字里是否出现了等于 cents 的金额（带小数或 ¥/元 的才算，避免把日期当金额） */
    static boolean mentionsAmount(String line, long cents) {
        if (line == null || cents <= 0) return false;
        Matcher m = AMOUNT_TOKEN.matcher(normalize(line));
        while (m.find()) {
            String tok = m.group().replaceAll("[¥￥元\\s]", "");
            if (toCents(tok) == cents) return true;
        }
        return false;
    }

    /** 先按「标签行 + 下一行」找；找不到再用 Rules 里的句式正则 */
    static String findMerchant(String text) {
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.isEmpty()) continue;
            for (String label : LABELS) {
                if (l.equals(label) || l.equals(label + "：") || l.equals(label + ":")) {
                    for (int j = i + 1; j < lines.length && j <= i + 2; j++) {
                        String v = lines[j].trim();
                        if (v.isEmpty()) continue;
                        if (isLabelOrNoise(v)) continue;
                        return v;
                    }
                } else if (l.startsWith(label + "：") || l.startsWith(label + ":")) {
                    String v = l.substring(label.length() + 1).trim();
                    if (!v.isEmpty()) return v;
                } else if (l.startsWith(label + " ")) {
                    String v = l.substring(label.length()).trim();
                    if (!v.isEmpty()) return v;
                }
            }
        }
        return Rules.findMerchant(text);
    }

    private static boolean isLabelOrNoise(String v) {
        for (String label : LABELS) {
            if (v.equals(label) || v.equals(label + "：") || v.equals(label + ":")) return true;
        }
        String[] noise = {"支付成功", "付款成功", "支付方式", "付款方式", "完成", "交易时间",
                "支付时间", "商品说明", "订单号", "交易单号"};
        for (String n : noise) {
            if (v.equals(n)) return true;
        }
        return false;
    }

    static long findTime(String text) {
        Matcher m = TIME.matcher(text);
        if (!m.find()) return 0;
        try {
            int y = Integer.parseInt(m.group(1));
            int mo = Integer.parseInt(m.group(2));
            int d = Integer.parseInt(m.group(3));
            int hh = Integer.parseInt(m.group(4));
            int mm = Integer.parseInt(m.group(5));
            int ss = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
            if (y < 2000 || y > 2100 || mo < 1 || mo > 12 || d < 1 || d > 31 || hh > 23 || mm > 59 || ss > 59) {
                return 0;
            }
            Calendar c = Calendar.getInstance();
            c.set(y, mo - 1, d, hh, mm, ss);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0;
        }
    }
}
