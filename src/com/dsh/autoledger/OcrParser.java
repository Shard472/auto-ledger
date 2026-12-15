package com.dsh.autoledger;

import java.util.Calendar;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把截图 OCR 出来的文字解析成一条账目（纯 Java，可单测）。
 * 只做"尽量猜"，最终由用户在确认弹窗里改。
 */
public final class OcrParser {

    public static final class Hit {
        public long cents;        // 0 = 没认出金额
        public long ts;           // 0 = 没认出时间（用当前时间）
        public int kind = 0;      // 0 支出 / 1 收入
        public String merchant = "";
        public String category = "";
    }

    private static final String[] LABELS = {
            "收款方", "收款人", "商户名称", "商户", "商家", "收款商户", "付款给", "对方", "交易对方"
    };

    private static final Pattern TIME = Pattern.compile(
            "(\\d{4})\\s*[-/年]\\s*(\\d{1,2})\\s*[-/月]\\s*(\\d{1,2})\\s*日?[\\sT]*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?");

    /** 账单列表里的时间：12月13日 17:58（没有年份，用账单头部的年份或今年） */
    private static final Pattern MD_TIME = Pattern.compile(
            "(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日[\\s]*([01]?\\d|2[0-3]):(\\d{2})");
    /** 账单列表里的金额：-18.00 / +33.00（带正负号） */
    private static final Pattern SIGNED_AMOUNT = Pattern.compile(
            "([+-])\\s*[¥￥]?\\s*(\\d[\\d,]*\\.\\d{2})");
    /** 只由金额组成的行（没有商户名时，商户名在上一行） */
    private static final Pattern AMOUNT_ONLY = Pattern.compile(
            "^[¥￥]?\\s*([+-])?\\s*(\\d[\\d,]*\\.\\d{2})\\s*$");

    /** ML Kit 的一行文字（带纵向坐标，用来把「商户」和右边的「金额」拼成一行） */
    public static final class Line {
        public final String text;
        public final int top;
        public final int bottom;
        public final int left;

        public Line(String text, int top, int bottom, int left) {
            this.text = text == null ? "" : text;
            this.top = top;
            this.bottom = bottom;
            this.left = left;
        }
    }

    /** 多笔账单截图解析结果 */
    public static final class Bill {
        public boolean billLike;
        public final java.util.List<Hit> items = new java.util.ArrayList<Hit>();
    }

    private static final Pattern YEAR = Pattern.compile("(20\\d{2})\\s*年");

    private static final String[] BILL_NOISE = {
            "账单", "筛选交易", "查找交易", "收支统计", "全部交易", "收支明细", "搜索", "统计",
            "本月", "上月", "已全部加载", "没有更多", "支出统计", "收入统计"
    };

    /**
     * 解析「账单列表」截图（一图多笔）。
     * ML Kit 返回的文字块顺序不等于阅读顺序（往往先左列商户/日期、再右列金额），
     * 所以按每行的纵向坐标聚成"视觉行"，同一行里的「商户 + 金额」配对；
     * 下一行的日期归给上一笔。汇总行（支出¥… 收入¥…）直接丢弃。
     */
    public static Bill parseBill(java.util.List<Line> lines) {
        Bill out = new Bill();
        if (lines == null || lines.isEmpty()) return out;

        int dateCount = 0, amtCount = 0;
        for (Line l : lines) {
            String s = l.text.trim();
            if (s.isEmpty()) continue;
            if (MD_TIME.matcher(s).find()) dateCount++;
            if (SIGNED_AMOUNT.matcher(s).find() || AMOUNT_ONLY.matcher(s).find()) amtCount++;
        }
        if (dateCount < 2 || amtCount < 2) return out;
        out.billLike = true;

        int year = Calendar.getInstance().get(Calendar.YEAR);
        for (Line l : lines) {
            Matcher ym = YEAR.matcher(l.text);
            if (ym.find()) {
                year = Integer.parseInt(ym.group(1));
                break;
            }
        }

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

            // 汇总行：同时有支出和收入，绝不是一笔交易
            if (rowText.contains("支出") && rowText.contains("收入")) continue;
            if (isBillNoise(rowText)) continue;

            Line amountLine = null;
            Line dateLine = null;
            StringBuilder merchantBuf = new StringBuilder();
            for (Line x : row) {
                String s = x.text.trim();
                if (s.isEmpty()) continue;
                if (dateLine == null && MD_TIME.matcher(s).find()) {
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
                Matcher dm = MD_TIME.matcher(dateLine.text);
                if (dm.find()) {
                    long t = toMillis(year, dm);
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
                if (!merchant.isEmpty() && !looksLikeHeader(merchant)) pendingMerchant = merchant;
                continue;
            }

            Matcher am = SIGNED_AMOUNT.matcher(amountLine.text);
            if (!am.find()) continue;
            String sign = am.group(1);
            long cents = Rules.toCents(am.group(2));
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
            out.items.add(h);
            pendingMerchant = "";
            pendingTime = 0;
        }
        return out;
    }

    private static long toMillis(int year, Matcher dm) {
        try {
            int mo = Integer.parseInt(dm.group(1));
            int d = Integer.parseInt(dm.group(2));
            int hh = Integer.parseInt(dm.group(3));
            int mm = Integer.parseInt(dm.group(4));
            if (mo < 1 || mo > 12 || d < 1 || d > 31 || hh > 23 || mm > 59) return 0;
            Calendar c = Calendar.getInstance();
            c.set(year, mo - 1, d, hh, mm, 0);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean isBillNoise(String line) {
        for (String n : BILL_NOISE) {
            if (line.equals(n)) return true;
        }
        return line.matches("^\\d{1,2}:\\d{2}$");
    }

    private static boolean looksLikeHeader(String line) {
        if (line.length() > 30) return true;
        return line.matches(".*(筛选|查找|统计|账单|收支).*");
    }
    public static Hit parse(String ocrText) {
        Hit h = new Hit();
        if (ocrText == null || ocrText.trim().isEmpty()) return h;
        String text = ocrText.trim();

        long cents = Rules.findCents(text);
        h.cents = cents > 0 ? cents : 0;
        h.kind = Rules.guessKind(text);
        h.merchant = findMerchant(text);
        h.ts = findTime(text);
        h.category = Rules.guessCategory(h.merchant, text, h.kind);
        return h;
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
