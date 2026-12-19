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
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CSV 导入/导出。支持微信支付账单、支付宝账单，以及本应用自己导出的格式。
 * 纯 Java 实现，不依赖 Android，方便在桌面 JVM 上测试。
 */
public final class Csv {

    // ---------------- 智能对账（A09）行级分类 ----------------
    // 这些分类只服务「智能对账」预览与匹配；普通导入的 items / skippedRows 语义保持不变
    // （例如转账与部分退款仍按旧规则进入 items，只有对账时才单独排除或列为待核对）。
    public static final int RECON_OK = 0;
    public static final int RECON_MISSING_DATE = 1;      // 缺日期 / 时间无法解析
    public static final int RECON_MISSING_AMOUNT = 2;    // 无金额 / 金额无法解析
    public static final int RECON_REFUND_FULL = 3;       // 整笔退款，排除
    public static final int RECON_REFUND_PARTIAL = 4;    // 部分退款 / 退款状态不明，待核对
    public static final int RECON_CLOSED = 5;            // 交易关闭
    public static final int RECON_FAILED = 6;            // 交易失败
    public static final int RECON_CANCELLED = 7;         // 已撤销 / 已取消
    public static final int RECON_UNPAID = 8;            // 待付款 / 未付款
    public static final int RECON_TRANSFER = 9;          // 转账 / 提现 / 还款等资金划转
    public static final int RECON_NON_FLOW = 10;         // 不计收支 / 其他
    public static final int RECON_UNKNOWN_DIRECTION = 11;// 收支方向无法判断，待核对

    /** 待核对（不确定，不直接落支出、不计入收入支出合计，也不进入四组计数）。 */
    public static boolean reconUncertain(int code) {
        return code == RECON_REFUND_PARTIAL || code == RECON_UNKNOWN_DIRECTION;
    }

    /** 明确排除（不计入有效记录、合计和四组计数），但会带原因列出。 */
    public static boolean reconExcluded(int code) {
        return code != RECON_OK && !reconUncertain(code);
    }

    /** 一条数据行的解析明细：供智能对账展示来源/原因/稳定行号；普通导入不受影响。 */
    public static final class Row {
        public int rowNo;           // 文件/工作表内物理行号（1 起，含表头），用于失败定位
        public int dataNo;          // 数据行序号（1 起，不含空白/说明行）
        public int itemIndex = -1;  // 在 Parsed.items 中的下标；未进入 items 为 -1
        public Txn txn;             // 始终非空：解析到的字段（缺失金额时 cents=0、缺失时间时 ts=0）
        public String rawTime = "";
        public String rawKind = "";
        public String rawType = "";
        public String rawStatus = "";
        public String rawAmount = "";
        public int recon = RECON_OK;   // RECON_* 分类
        public String reconDetail = ""; // 简短原因（不含账单正文）
    }

    public static final class Parsed {
        public String format = "未知";
        public final List<Txn> items = new ArrayList<Txn>();
        public int skippedRows;
        public String error = "";
        /** 全部数据行的解析明细（不含完全空白的行）。 */
        public final List<Row> rows = new ArrayList<Row>();
        /** 完全空白或只有说明文字的行数（既无时间也无金额），未计入 rows。 */
        public int ignoredRows;
        /** 文件声明的账期；未声明时 periodExplicit=false。 */
        public boolean periodExplicit;
        public long periodFrom;
        public long periodTo;
        public String periodText = "";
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
        parsePeriod(rows, headerIdx, out);

        int iDateTime = col(header, "交易时间");
        int iDate = col(header, "日期");
        int iClock = col(header, "时间", "时刻");
        int iAmount = col(header, "金额(元)", "金额", "发生金额", "交易金额");
        int iKind = col(header, "收/支", "收支", "收支类型", "类型");
        int iType = col(header, "交易类型");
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

        int dataNo = 0;
        for (int r = headerIdx + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.isEmpty()) continue;
            String rawTime = at(row, iDateTime);
            String rawDate = at(row, iDate);
            String rawClock = at(row, iClock);
            String rawAmount = at(row, iAmount);
            if (rawTime.isEmpty() && rawDate.isEmpty() && rawClock.isEmpty() && rawAmount.isEmpty()) {
                out.ignoredRows++;
                continue;
            }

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

            String kindText = at(row, iKind);
            int kind;
            if (kindText.contains("收入") || kindText.contains("入账")) kind = 1;
            else if (kindText.contains("支出") || kindText.contains("出账")) kind = 0;
            else kind = 0;

            String status = at(row, iStatus);
            String merchant = at(row, iMerchant);
            String note = at(row, iNote);
            String csvCategory = at(row, iCategory);
            String tradeNo = at(row, iTradeNo);
            String typeText = at(row, iType);

            Txn t = new Txn();
            t.ts = ts;
            t.cents = Math.max(0L, cents);
            t.kind = kind;
            t.merchant = merchant;
            t.note = note;
            t.tradeNo = tradeNo;
            t.source = 2;
            t.srcCat = csvCategory;
            t.category = Rules.guessCategory(merchant, csvCategory + " " + note, kind);
            t.raw = "csv:" + out.format;

            // 普通导入的保留/跳过规则与旧版完全一致：
            // 缺时间/金额、不计收支、全额退款/关闭/失败/撤销不进入 items 和账本；
            // 部分退款（如「已退款(¥80.00)」）与转账仍然保留，保证普通导入净额与旧行为不回归。
            boolean keep = true;
            if (ts <= 0 || cents <= 0) {
                keep = false;
            } else if (kindText.contains("不计") || kindText.contains("其他")) {
                keep = false;
            } else if (status.contains("全额") || status.contains("关闭") || status.contains("失败")
                    || status.contains("撤销")) {
                keep = false;
            }

            Row info = new Row();
            info.rowNo = r + 1;
            info.dataNo = ++dataNo;
            info.rawTime = !rawTime.isEmpty() ? rawTime
                    : (!rawDate.isEmpty() && !rawClock.isEmpty() ? rawDate + " " + rawClock : rawDate);
            info.rawKind = kindText;
            info.rawType = typeText;
            info.rawStatus = status;
            info.rawAmount = rawAmount;
            info.txn = t;
            classifyRecon(info, ts, cents, kindText, typeText, status);
            if (keep) {
                info.itemIndex = out.items.size();
                out.items.add(t);
            } else {
                out.skippedRows++;
            }
            out.rows.add(info);
        }
        return out;
    }

    /** 智能对账的行级分类：把「缺日期 / 无金额 / 退款 / 关闭 / 转账 / 不计收支 / 方向不明」分开。 */
    private static void classifyRecon(Row info, long ts, long cents, String kindText,
                                      String typeText, String status) {
        if (ts <= 0) {
            info.recon = RECON_MISSING_DATE;
            info.reconDetail = cents <= 0 ? "时间与金额都无法解析" : "交易时间缺失或无法解析";
            return;
        }
        if (cents <= 0) {
            info.recon = RECON_MISSING_AMOUNT;
            info.reconDetail = "金额为空或无法解析";
            return;
        }
        boolean refundish = typeText.contains("退款") || status.contains("退款");
        if (refundish) {
            boolean full = status.contains("全额") || status.contains("退款成功")
                    || status.contains("已退款成功")
                    || (status.contains("已退款") && !hasDigit(status));
            if (full) {
                info.recon = RECON_REFUND_FULL;
                info.reconDetail = "整笔退款，不参与消费对账";
            } else {
                info.recon = RECON_REFUND_PARTIAL;
                info.reconDetail = "部分退款或退款状态不明确，净额需核对";
            }
            return;
        }
        if (status.contains("关闭")) {
            info.recon = RECON_CLOSED;
            info.reconDetail = "交易已关闭";
            return;
        }
        if (status.contains("失败")) {
            info.recon = RECON_FAILED;
            info.reconDetail = "交易失败";
            return;
        }
        if (status.contains("撤销") || status.contains("取消")) {
            info.recon = RECON_CANCELLED;
            info.reconDetail = "交易已撤销或取消";
            return;
        }
        if (status.contains("待付款") || status.contains("未付款") || status.contains("等待付款")) {
            info.recon = RECON_UNPAID;
            info.reconDetail = "订单未付款";
            return;
        }
        if (typeText.contains("转账") || typeText.contains("提现") || typeText.contains("还款")
                || typeText.contains("理财") || info.txn != null && info.txn.srcCat != null
                && (info.txn.srcCat.contains("转账") || info.txn.srcCat.contains("提现")
                || info.txn.srcCat.contains("还款"))) {
            info.recon = RECON_TRANSFER;
            info.reconDetail = "转账或资金划转，不参与消费对账";
            return;
        }
        if (kindText.contains("不计") || kindText.contains("其他")) {
            info.recon = RECON_NON_FLOW;
            info.reconDetail = "不计收支";
            return;
        }
        boolean hasDirection = kindText.contains("收入") || kindText.contains("入账")
                || kindText.contains("支出") || kindText.contains("出账");
        if (!hasDirection) {
            info.recon = RECON_UNKNOWN_DIRECTION;
            info.reconDetail = "收支方向无法判断，未直接落成支出";
        }
    }

    private static boolean hasDigit(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') return true;
        }
        return false;
    }

    private static final Pattern P_START = Pattern.compile(
            "起始时间[^0-9]{0,8}(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})");
    private static final Pattern P_END = Pattern.compile(
            "(?:终止|结束)时间[^0-9]{0,8}(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})");
    private static final Pattern P_RANGE = Pattern.compile(
            "(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})日?\\s*(?:至|到|~|—|－)\\s*"
                    + "(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})");

    /**
     * 从表头之前的说明行里读账期（微信/支付宝导出都带「起始时间 / 终止时间」）。
     * 账期只用于智能对账判断可比范围；普通导入不依赖它。
     */
    private static void parsePeriod(List<List<String>> rows, int headerIdx, Parsed out) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < headerIdx && i < rows.size(); i++) {
            for (String c : rows.get(i)) {
                if (c != null && !c.trim().isEmpty()) sb.append(c.trim()).append(' ');
            }
            sb.append('\n');
        }
        String pre = sb.toString();
        long from = -1;
        long to = -1;
        Matcher m = P_START.matcher(pre);
        if (m.find()) from = dayStart(m.group(1), m.group(2), m.group(3));
        m = P_END.matcher(pre);
        if (m.find()) to = dayEnd(m.group(1), m.group(2), m.group(3));
        if (!(from > 0 && to > 0 && to >= from)) {
            m = P_RANGE.matcher(pre);
            if (m.find()) {
                from = dayStart(m.group(1), m.group(2), m.group(3));
                to = dayEnd(m.group(4), m.group(5), m.group(6));
            }
        }
        if (from > 0 && to > 0 && to >= from) {
            out.periodExplicit = true;
            out.periodFrom = from;
            out.periodTo = to;
            out.periodText = ymd(from) + " 至 " + ymd(to);
        }
    }

    private static long dayStart(String y, String m, String d) {
        return dayMillis(y, m, d, 0, 0, 0, 0);
    }

    private static long dayEnd(String y, String m, String d) {
        return dayMillis(y, m, d, 23, 59, 59, 999);
    }

    private static long dayMillis(String y, String m, String d, int hh, int mm, int ss, int ms) {
        try {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(Integer.parseInt(y), Integer.parseInt(m) - 1, Integer.parseInt(d), hh, mm, ss);
            c.set(Calendar.MILLISECOND, ms);
            return c.getTimeInMillis();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String ymd(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ms));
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

    /** 读取整个输入流；智能对账与普通导入共用（公开给 recon 子包）。 */
    public static byte[] readAll(InputStream in) throws IOException {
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
