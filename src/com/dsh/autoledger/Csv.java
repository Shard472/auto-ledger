package com.dsh.autoledger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * CSV 导入/导出。支持微信支付账单、支付宝账单，以及本应用自己导出的格式。
 * 纯 Java 实现，不依赖 Android，方便在桌面 JVM 上测试。
 */
public final class Csv {

    public static final class Parsed {
        public String format = "未知";
        public final List<Txn> items = new ArrayList<Txn>();
        public int skippedRows;
        public String error = "";
    }

    // ---------------- 导出 ----------------

    public static void export(List<Txn> list, OutputStream os) throws IOException {
        Writer w = new OutputStreamWriter(os, Charset.forName("UTF-8"));
        w.write('\ufeff'); // BOM，Excel 直接打开不乱码
        w.write("日期,时间,类型,分类,商户,备注,金额(元),来源,时间戳(ms)\n");
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.US);
        for (Txn t : list) {
            w.write(esc(df.format(new Date(t.ts))));
            w.write(',');
            w.write(esc(tf.format(new Date(t.ts))));
            w.write(',');
            w.write(t.kind == 0 ? "支出" : "收入");
            w.write(',');
            w.write(esc(t.category));
            w.write(',');
            w.write(esc(t.merchant));
            w.write(',');
            w.write(esc(t.note));
            w.write(',');
            w.write(yuan(t.cents));
            w.write(',');
            w.write(Txn.sourceName(t.source));
            w.write(',');
            w.write(String.valueOf(t.ts));   // 毫秒时间戳：导回本应用时用它精确匹配，避免多出重复
            w.write('\n');
        }
        w.flush();
    }

    static String yuan(long cents) {
        return String.format(Locale.US, "%d.%02d", Math.abs(cents) / 100, Math.abs(cents) % 100);
    }

    static String esc(String s) {
        if (s == null) return "";
        boolean need = s.indexOf(',') >= 0 || s.indexOf('"') >= 0
                || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
        if (!need) return s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ---------------- 导入 ----------------

    public static Parsed parse(InputStream in) throws IOException {
        return parseBytes(readAll(in));
    }

    public static Parsed parseBytes(byte[] all) throws IOException {
        String text = decode(all);
        // 去掉 BOM
        if (!text.isEmpty() && text.charAt(0) == '\ufeff') text = text.substring(1);
        return consume(parseCsv(text), new Parsed());
    }

    /** 已经摊平成行列的数据（CSV 与 xlsx 共用这套表头识别和字段映射） */
    static Parsed consume(List<List<String>> rows, Parsed out) {
        int headerIdx = findHeader(rows);
        if (headerIdx < 0) {
            out.error = "没找到表头。请确认这是微信或支付宝导出的账单（CSV 或 Excel）。";
            return out;
        }
        List<String> header = rows.get(headerIdx);
        if (isAlipay(header)) out.format = "支付宝账单";
        else if (isWechat(header)) out.format = "微信账单";
        else out.format = "通用账单";

        int iDateTime = col(header, "交易时间");
        int iDate = col(header, "日期");
        int iClock = col(header, "时间", "时刻");
        int iAmount = col(header, "金额(元)", "金额", "发生金额", "交易金额");
        int iKind = col(header, "收/支", "收支", "收支类型", "类型");
        int iMerchant = col(header, "交易对方", "商户", "对方", "交易商户");
        int iNote = col(header, "商品", "商品说明", "备注", "摘要", "商品名称");
        int iStatus = col(header, "交易状态", "当前状态", "状态");
        int iCategory = col(header, "交易分类", "分类");
        int iTradeNo = col(header, "交易单号", "交易订单号", "交易号");
        int iMillis = col(header, "时间戳(ms)", "时间戳");

        boolean hasTime = iDateTime >= 0 || iDate >= 0 || iClock >= 0;
        if (!hasTime || iAmount < 0) {
            out.error = "表头缺少「时间」或「金额」列，无法导入。";
            return out;
        }

        for (int r = headerIdx + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.isEmpty()) continue;
            String rawTime = at(row, iDateTime);
            String rawDate = at(row, iDate);
            String rawClock = at(row, iClock);
            String rawAmount = at(row, iAmount);
            if (rawTime.isEmpty() && rawDate.isEmpty() && rawClock.isEmpty() && rawAmount.isEmpty()) continue;

            long ts;
            String rawMillis = at(row, iMillis);
            long ms = -1;
            if (!rawMillis.isEmpty()) {
                try {
                    ms = Long.parseLong(rawMillis.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            if (ms > 0) {
                // 本应用导出的格式：直接用毫秒时间戳，禁止秒级截断造成的「导回变重复」
                ts = ms;
            } else if (!rawTime.isEmpty()) {
                ts = parseTime(rawTime);
            } else if (!rawDate.isEmpty() && !rawClock.isEmpty()) {
                // 日期、时间分两列（本应用的导出格式就是这样）
                ts = parseTime(rawDate + " " + rawClock);
            } else if (!rawDate.isEmpty()) {
                ts = parseTime(rawDate);
            } else {
                ts = parseTime(rawClock);
            }
            long cents = parseAmount(rawAmount);
            if (ts <= 0 || cents <= 0) {
                out.skippedRows++;
                continue;
            }

            String kindText = at(row, iKind);
            if (kindText.contains("不计") || kindText.contains("其他")) {
                out.skippedRows++;
                continue;
            }
            int kind;
            if (kindText.contains("收入") || kindText.contains("入账")) kind = 1;
            else if (kindText.contains("支出") || kindText.contains("出账")) kind = 0;
            else kind = cents > 0 ? 0 : 0;

            String status = at(row, iStatus);
            // 全额退款 / 交易关闭：钱没有真正动，丢弃。
            // 部分退款（如「已退款(¥80.00)」）必须保留：原支出和退款收入都在账单里，
            // 一起记下来净额才对；整笔丢掉会少算实际花掉的那部分（实测会吞掉 15 元）。
            if (status.contains("全额") || status.contains("关闭") || status.contains("失败")
                    || status.contains("撤销")) {
                out.skippedRows++;
                continue;
            }

            String merchant = at(row, iMerchant);
            String note = at(row, iNote);
            String csvCategory = at(row, iCategory);
            String tradeNo = at(row, iTradeNo);

            Txn t = new Txn();
            t.ts = ts;
            t.cents = cents;
            t.kind = kind;
            t.merchant = merchant;
            t.note = note;
            t.tradeNo = tradeNo;
            t.source = 2;
            t.srcCat = csvCategory;
            t.category = Rules.guessCategory(merchant, csvCategory + " " + note, kind);
            t.raw = "csv:" + out.format;
            out.items.add(t);
        }
        return out;
    }

    private static String at(List<String> row, int i) {
        if (i < 0 || i >= row.size()) return "";
        String s = row.get(i);
        return s == null ? "" : s.trim();
    }

    private static boolean isWechat(List<String> h) {
        for (String s : h) if (s.contains("当前状态") || s.contains("交易单号")) return true;
        return false;
    }

    private static boolean isAlipay(List<String> h) {
        for (String s : h) if (s.contains("收/付款方式") || s.contains("交易分类")) return true;
        return false;
    }

    private static int findHeader(List<List<String>> rows) {
        for (int i = 0; i < Math.min(rows.size(), 40); i++) {
            List<String> r = rows.get(i);
            if (r.size() < 3) continue;
            boolean hasTime = false;
            boolean hasAmount = false;
            for (String c : r) {
                if (c.contains("交易时间") || c.equals("时间")) hasTime = true;
                if (c.contains("金额")) hasAmount = true;
            }
            if (hasTime && hasAmount) return i;
        }
        return -1;
    }

    static int col(List<String> header, String... names) {
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i).trim();
            for (String n : names) {
                if (h.equals(n) || h.startsWith(n)) return i;
            }
        }
        return -1;
    }

    static long parseAmount(String s) {
        if (s == null) return -1;
        String t = s.replace("¥", "").replace("￥", "").replace("元", "")
                .replace(",", "").replace(" ", "").trim();
        if (t.startsWith("+")) t = t.substring(1);
        if (t.startsWith("-")) t = t.substring(1);
        if (t.isEmpty()) return -1;
        try {
            return Rules.parseCents(t);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static final String[] TIME_PATTERNS = {
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/M/d H:mm:ss",
            "yyyy/M/d H:mm", "yyyy-MM-dd", "yyyy年M月d日 HH:mm", "yyyy年M月d日"
    };

    static long parseTime(String s) {
        if (s == null) return -1;
        String t = s.trim().replace('：', ':');
        if (t.isEmpty()) return -1;
        // Excel 把日期存成序列号（如 46000.5694），先按这个还原
        if (t.matches("\\d{5}(\\.\\d+)?")) {
            double serial = Double.parseDouble(t);
            if (serial > 20000 && serial < 80000) return excelSerialToMillis(serial);
        }
        for (String p : TIME_PATTERNS) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
                f.setLenient(false);
                Date d = f.parse(t);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    /** Excel 序列号（1899-12-30 起算的天数）→ 本地时区的毫秒 */
    static long excelSerialToMillis(double serial) {
        long days = (long) Math.floor(serial);
        double frac = serial - days;
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(1899, java.util.Calendar.DECEMBER, 30, 0, 0, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        c.add(java.util.Calendar.DAY_OF_MONTH, (int) days);
        c.add(java.util.Calendar.MILLISECOND, (int) Math.round(frac * 86400000.0));
        return c.getTimeInMillis();
    }

    // ---------------- 编解码 ----------------

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    static String decode(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF) {
            return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        }
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(b, Charset.forName("GBK"));
            } catch (Exception e2) {
                return new String(b, Charset.forName("ISO-8859-1"));
            }
        }
    }

    /** 极简 CSV 解析：支持双引号包裹与转义，兼容 \r\n。 */
    static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<List<String>>();
        List<String> row = new ArrayList<String>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else {
                if (c == '"') {
                    quoted = true;
                } else if (c == ',') {
                    row.add(cell.toString());
                    cell.setLength(0);
                } else if (c == '\n' || c == '\r') {
                    if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    row.add(cell.toString());
                    cell.setLength(0);
                    rows.add(row);
                    row = new ArrayList<String>();
                } else {
                    cell.append(c);
                }
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }
}
