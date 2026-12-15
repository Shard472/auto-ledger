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
