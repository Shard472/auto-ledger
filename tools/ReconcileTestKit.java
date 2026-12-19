import com.dsh.autoledger.Txn;
import com.dsh.autoledger.recon.ReconAction;
import com.dsh.autoledger.recon.ReconCommit;
import com.dsh.autoledger.recon.ReconEngine;
import com.dsh.autoledger.recon.ReconFile;
import com.dsh.autoledger.recon.ReconLedger;
import com.dsh.autoledger.recon.ReconLinks;
import com.dsh.autoledger.recon.ReconResult;
import com.dsh.autoledger.recon.ReconRow;
import com.dsh.autoledger.recon.ReconText;

import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 智能对账桌面测试工具（全部虚构数据，不依赖 Android）：
 * - MemLedger：内存账本，语义对齐 Db（按 fp 去重、仅补空白、可注入新增/补全失败）；
 * - MemLinks：内存关联映射，可注入保存失败；
 * - T20 固定样例构造、断言与证据打印。
 */
public final class ReconcileTestKit {

    public static int pass = 0;
    public static int fail = 0;

    private ReconcileTestKit() {
    }

    // ---------------- 断言 ----------------

    public static void check(String name, Object actual, Object expected) {
        boolean ok = (actual == null ? expected == null : actual.equals(expected));
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    public static void truth(String name, boolean cond) {
        check(name, Boolean.valueOf(cond), Boolean.TRUE);
    }

    public static void section(String title) {
        System.out.println("\n== " + title);
    }

    public static void summary(String name) {
        System.out.println("\n--------------------------------");
        System.out.println(name + ": PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    // ---------------- 时间 / 构造 ----------------

    public static long ms(String s) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(s).getTime();
        } catch (Exception e) {
            throw new IllegalArgumentException("bad time: " + s, e);
        }
    }

    public static Txn txn(long id, String time, long cents, int kind, String category, String merchant,
                          String note, int source, String raw, String tradeNo, String srcCat) {
        Txn t = new Txn();
        t.id = id;
        t.ts = ms(time);
        t.cents = cents;
        t.kind = kind;
        t.category = category == null ? "其他" : category;
        t.merchant = merchant == null ? "" : merchant;
        t.note = note == null ? "" : note;
        t.source = source;
        t.raw = raw == null ? "" : raw;
        t.tradeNo = tradeNo == null ? "" : tradeNo;
        t.srcCat = srcCat == null ? "" : srcCat;
        return t;
    }

    public static byte[] bytes(String s) {
        return s.getBytes(Charset.forName("UTF-8"));
    }

    /** 微信格式 CSV：带账期说明行（2026-11）。 */
    public static String wechatCsv(String... dataRows) {
        StringBuilder sb = new StringBuilder();
        sb.append("微信支付账单明细,,,,,,,,,,,\n");
        sb.append("微信昵称：[示例用户],,,,,,,,,,,\n");
        sb.append("起始时间：[2026-11-01 00:00:00] 终止时间：[2026-11-30 23:59:59],,,,,,,,,,,\n");
        sb.append(",,,,,,,,,,,\n");
        sb.append("----------------------微信支付账单明细列表--------------------,,,,,,,,,,,\n");
        sb.append("交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n");
        for (String r : dataRows) sb.append(r).append('\n');
        return sb.toString();
    }

    /** 支付宝格式 CSV：带账期说明行（2026-11）。 */
    public static String alipayCsv(String... dataRows) {
        StringBuilder sb = new StringBuilder();
        sb.append("支付宝账单明细\n");
        sb.append("起始时间：[2026-11-01 00:00:00] 终止时间：[2026-11-30 23:59:59]\n");
        sb.append("交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注\n");
        for (String r : dataRows) sb.append(r).append('\n');
        return sb.toString();
    }

    public static ReconFile parse(String csv, String name) {
        return ReconFile.parse(bytes(csv), name);
    }

    /** 读入文本文件（UTF-8；去掉可能的 BOM，统一换行）。 */
    public static String readFile(String path) throws java.io.IOException {
        byte[] b = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
        String s = new String(b, Charset.forName("UTF-8"));
        if (!s.isEmpty() && s.charAt(0) == '\ufeff') s = s.substring(1);
        return s.replace("\r\n", "\n");
    }

    public static ReconFile parseFile(String path, String name) throws java.io.IOException {
        return parse(readFile(path), name);
    }

    public static int countExcluded(ReconFile f, int code) {
        int n = 0;
        for (ReconRow r : f.excluded) if (r.reconCode == code) n++;
        return n;
    }

    public static int countUncertain(ReconFile f, int code) {
        int n = 0;
        for (ReconRow r : f.uncertain) if (r.reconCode == code) n++;
        return n;
    }

    // ---------------- T20 固定样例 ----------------

    /** T20 固定样例文件（全部虚构，同一平台、同一账期、均为支出）。 */
    public static String t20Csv() {
        return wechatCsv(
                "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注",
                "2026-11-11 10:00:00,商户消费,乙店,乙商品,支出,¥17.00,零钱,支付成功,DEMO-B,M-B,乙备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注",
                "2026-11-15 12:30:20,商户消费,丁店,丁商品,支出,¥29.00,零钱,支付成功,,M-D,丁备注");
    }

    /** T20 账本：甲店 DEMO-A 11、乙店 DEMO-B 17、同分钟两笔丁店 29 无订单号；支出合计 86。 */
    public static MemLedger t20Ledger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-10 09:00:00", 1100, 0, "其他", "甲店", "原备注甲", 2,
                "csv:微信账单", "DEMO-A", "微信"));
        l.addRaw(txn(0, "2026-11-11 10:00:00", 1700, 0, "其他", "乙店", "原备注乙", 2,
                "csv:微信账单", "DEMO-B", "微信"));
        l.addRaw(txn(0, "2026-11-15 12:30:10", 2900, 0, "其他", "丁店", "原备注丁1", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-15 12:30:40", 2900, 0, "其他", "丁店", "原备注丁2", 1,
                "", "", ""));
        return l;
    }

    public static ReconResult t20Preview(MemLedger ledger, MemLinks links) {
        ReconFile f = parse(t20Csv(), "t20-demo.csv");
        return ReconEngine.analyze(f, ledger.snapshot(), links);
    }

    /**
     * T19 微信虚构样例的账本（9 笔，全部虚构）：4 笔可匹配（含 2 笔自动记账待补全）、
     * 2 笔候选（不同商户同秒 / 同商户临近）、1 笔现金、1 笔其他平台、1 笔自动记账未在文件列出。
     */
    public static MemLedger t19WechatLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-02 09:15:00", 1250, 0, "餐饮", "示例包子铺", "原备注", 2,
                "csv:微信账单", "WX-DEMO-0001", "微信"));
        l.addRaw(txn(0, "2026-11-03 12:40:00", 2800, 0, "餐饮", "示例小馆", "原备注", 2,
                "csv:微信账单", "WX-DEMO-0002", "微信"));
        l.addRaw(txn(0, "2026-11-06 20:10:00", 4500, 0, "其他", "示例电影院", "", 0,
                "微信支付 | 支付成功 ¥45.00 示例电影院", "", ""));
        l.addRaw(txn(0, "2026-11-15 12:30:00", 1500, 0, "其他", "示例茶饮", "", 0,
                "微信支付 | 支付成功 ¥15.00 示例茶饮", "", ""));
        l.addRaw(txn(0, "2026-11-16 10:00:00", 600, 0, "餐饮", "示例咖啡", "", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-17 08:31:10", 990, 0, "餐饮", "示例面包店", "", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-12 12:00:00", 2000, 0, "餐饮", "现金买菜", "", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-13 12:00:00", 3000, 0, "购物", "其他平台店", "", 2,
                "csv:支付宝账单", "", ""));
        l.addRaw(txn(0, "2026-11-20 08:00:00", 9900, 0, "娱乐", "自动记的店", "", 0,
                "微信支付 | 支付成功 ¥99.00 自动记的店", "", ""));
        return l;
    }

    /**
     * T19 支付宝虚构样例的账本（7 笔，全部虚构）：3 笔可匹配（2 笔自动/手动待补全）、
     * 1 笔微信渠道自动记账（跨平台候选）、1 笔现金、1 笔其他平台、1 笔自动记账未列出。
     */
    public static MemLedger t19AlipayLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-02 10:05:00", 2600, 0, "餐饮", "示例面馆", "原备注", 2,
                "csv:支付宝账单", "ALI-DEMO-0001", "餐饮美食"));
        l.addRaw(txn(0, "2026-11-04 19:20:00", 600, 0, "其他", "示例地铁", "", 0,
                "支付宝 | 付款成功 ¥6.00 示例地铁", "", ""));
        l.addRaw(txn(0, "2026-11-14 11:00:00", 4500, 0, "其他", "示例理发店", "", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-13 18:30:00", 8800, 0, "餐饮", "示例烤肉", "", 0,
                "微信支付 | 支付成功 ¥88.00 示例烤肉", "", ""));
        l.addRaw(txn(0, "2026-11-12 12:00:00", 3000, 0, "餐饮", "现金买菜", "", 1,
                "", "", ""));
        l.addRaw(txn(0, "2026-11-15 09:00:00", 1200, 0, "购物", "其他平台店", "", 2,
                "csv:微信账单", "", ""));
        l.addRaw(txn(0, "2026-11-25 08:00:00", 2500, 0, "餐饮", "自动记的店", "", 0,
                "支付宝 | 付款成功 ¥25.00 示例书店", "", ""));
        return l;
    }

    // ---------------- T21 小型场景账本（设备复现用；与 seed-*.sql 同源） ----------------

    public static MemLedger t21CrossLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-21 18:00:00", 2300, 0, "餐饮", "丙店", "", 0,
                "微信支付 | 支付成功 ¥23.00 丙店", "", ""));
        return l;
    }

    public static MemLedger t21MultiLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-22 13:58:00", 2000, 0, "餐饮", "辛店", "候选1", 1, "", "", ""));
        l.addRaw(txn(0, "2026-11-22 14:00:00", 2000, 0, "餐饮", "辛店", "候选2", 1, "", "", ""));
        return l;
    }

    public static MemLedger t21EnrichLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "", 1, "", "", ""));
        return l;
    }

    public static MemLedger t21SameAmountLedger() {
        MemLedger l = new MemLedger();
        l.addRaw(txn(0, "2026-11-20 12:00:00", 1500, 0, "其他", "己店", "订单1", 2,
                "csv:微信账单", "ORDER-1", "微信"));
        return l;
    }

    /**
     * T23 1000 行样例的账本：文件前 800 行（交易单号 T23M*）已在账本，另有 100 笔账本独有
     * （金额 70.10..80.00，与文件金额不重叠；来源含手动/其他平台/自动）。共 900 笔。
     */
    public static MemLedger t23Ledger(ReconFile f) {
        MemLedger l = new MemLedger();
        for (ReconRow row : f.valid) {
            if (row.seq <= 800) {
                Txn t = copy(row.txn);
                t.id = 0;
                t.category = "其他";
                t.note = "账本备注";
                t.source = 2;
                t.raw = "csv:微信账单";
                t.srcCat = "微信";
                l.addRaw(t);
            }
        }
        long base = ms("2026-11-01 00:00:00");
        for (int i = 1; i <= 100; i++) {
            long ts = base + (i % 29) * 86400000L + 21L * 3600000L
                    + (i % 60) * 60000L + ((i * 7) % 60) * 1000L;
            int source;
            String raw;
            if (i % 3 == 0) {
                source = 1;
                raw = "";
            } else if (i % 3 == 1) {
                source = 2;
                raw = "csv:支付宝账单";
            } else {
                source = 0;
                raw = "微信支付 | 支付成功 示例账本独有";
            }
            Txn t = new Txn();
            t.ts = ts;
            t.cents = 7000 + i * 10;
            t.kind = 0;
            t.category = "其他";
            t.merchant = "示例账本独有" + (i < 10 ? "0" : "") + i;
            t.note = "账本独有";
            t.source = source;
            t.raw = raw;
            l.addRaw(t);
        }
        return l;
    }

    // ---------------- 查找 / 打印 ----------------

    public static ReconResult.RowResult bySeq(ReconResult r, int seq) {
        for (ReconResult.RowResult rr : r.rows) if (rr.row.seq == seq) return rr;
        return null;
    }

    public static ReconResult.RowResult byLine(ReconResult r, int lineNo) {
        for (ReconResult.RowResult rr : r.rows) if (rr.row.lineNo == lineNo) return rr;
        return null;
    }

    public static ReconResult.RowResult byMerchant(ReconResult r, String merchant) {
        for (ReconResult.RowResult rr : r.rows) if (merchant.equals(rr.row.txn.merchant)) return rr;
        return null;
    }

    public static int groupOf(ReconResult r, String merchant) {
        ReconResult.RowResult rr = byMerchant(r, merchant);
        return rr == null ? -1 : rr.group;
    }

    public static String groups(ReconResult r) {
        return r.matchedCount + "/" + r.missingCount + "/" + r.duplicateCount + "/" + r.reviewCount;
    }

    /** 预览摘要（用于证据文件；全部为虚构数据）。 */
    public static String dumpPreview(ReconResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("文件: ").append(r.file.fileName).append(" | 来源: ").append(r.file.format)
                .append(" | 账期: ").append(r.file.periodExplicit ? r.file.periodText : "未注明").append('\n');
        sb.append("数据行: ").append(r.file.totalRows).append("（有效 ").append(r.file.validCount)
                .append("，排除 ").append(r.file.excludedCount).append("，待核对/不确定 ")
                .append(r.file.uncertainCount).append("，忽略空白/说明 ").append(r.file.ignoredRows).append("）\n");
        sb.append("有效合计: 支出 ").append(ReconText.yuan(r.file.expenseCents))
                .append("，收入 ").append(ReconText.yuan(r.file.incomeCents)).append('\n');
        sb.append("四组(已匹配/疑似漏记/疑似重复/待核对): ").append(groups(r))
                .append("，之和 ").append(r.groupSum()).append(" = 参与对账行数 ").append(r.validCount()).append('\n');
        sb.append("范围: ").append(r.scopeText);
        if (!r.comparable) sb.append(" | ").append(r.scopeWarning);
        sb.append('\n');
        if (r.file.excludedCount > 0) {
            sb.append("排除行:\n");
            for (ReconRow row : r.file.excluded) {
                sb.append("  - 第 ").append(row.lineNo).append(" 行 ").append(row.reasonLabel())
                        .append("：").append(row.reasonExplain()).append('\n');
            }
        }
        if (r.file.uncertainCount > 0) {
            sb.append("待核对（不确定，单列）:\n");
            for (ReconRow row : r.file.uncertain) {
                sb.append("  - 第 ").append(row.lineNo).append(" 行 ").append(ReconText.time(row.txn.ts))
                        .append(" ").append(row.txn.merchant).append(" ")
                        .append(ReconText.signedAmount(row.txn.cents, row.txn.kind))
                        .append(" | ").append(row.reasonLabel()).append("：").append(row.reasonExplain()).append('\n');
            }
        }
        sb.append("逐行:\n");
        for (ReconResult.RowResult rr : r.rows) {
            sb.append("  #").append(rr.row.seq).append(" [").append(rr.groupLabel()).append("] ")
                    .append(ReconText.time(rr.row.txn.ts)).append(' ')
                    .append(rr.row.txn.merchant).append(' ')
                    .append(ReconText.signedAmount(rr.row.txn.cents, rr.row.txn.kind))
                    .append(" | 依据: ").append(rr.basis);
            if (rr.ledger != null) sb.append(" | 账本#").append(rr.ledger.id);
            if (!rr.candidates.isEmpty()) {
                sb.append(" | 候选:");
                for (Txn t : rr.candidates) sb.append(" #").append(t.id).append("(").append(t.merchant).append(")");
            }
            if (rr.enrichable) sb.append(" | 可补:").append(rr.fillFields);
            sb.append('\n');
        }
        sb.append("账本独有项(不计入文件合计): ").append(r.ledgerOnly.size()).append(" 笔");
        for (Txn t : r.ledgerOnly) {
            sb.append("\n  - #").append(t.id).append(' ').append(ReconText.time(t.ts)).append(' ')
                    .append(t.merchant).append(' ').append(ReconText.signedAmount(t.cents, t.kind))
                    .append("（").append(ReconText.ledgerSourceNote(t, r.file.channel)).append("）");
        }
        sb.append('\n').append("说明: ").append(r.ledgerOnlyNote).append('\n');
        if (!r.uncertainNote.isEmpty()) sb.append(r.uncertainNote).append('\n');
        return sb.toString();
    }

    public static String dumpCommit(ReconCommit.Result res) {
        StringBuilder sb = new StringBuilder();
        sb.append(res.countsLine()).append('\n');
        sb.append(res.addedAmountLine()).append('\n');
        sb.append("明细:\n");
        for (ReconCommit.Outcome o : res.outcomes) {
            sb.append("  - 第 ").append(o.row.lineNo).append(" 行 ").append(o.row.txn.merchant)
                    .append(" [").append(ReconText.actionLabel(o.action)).append("] → ")
                    .append(o.stateLabel()).append("：").append(o.detail).append('\n');
        }
        return sb.toString();
    }

    public static String ledgerLine(MemLedger l) {
        return "账本条数=" + l.count() + " 支出=" + l.expenseText() + " 收入=" + l.incomeText();
    }

    /** 便于测试中快速构造决定：只把指定行设为某动作。 */
    public static Map<String, ReconAction.Decision> decisions(Object... pairs) {
        Map<String, ReconAction.Decision> m = new HashMap<String, ReconAction.Decision>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            ReconResult.RowResult rr = (ReconResult.RowResult) pairs[i];
            ReconAction.Decision d = (ReconAction.Decision) pairs[i + 1];
            m.put(rr.row.rowFp, d);
        }
        return m;
    }

    // =====================================================================
    // 内存账本（语义对齐 Db：按 fp 去重、强制新增跳过去重、仅补空白字段）
    // =====================================================================

    public static final class MemLedger implements ReconLedger {
        private final List<Txn> list = new ArrayList<Txn>();
        private final Map<String, Long> fpToId = new HashMap<String, Long>();
        private long nextId = 1;
        /** 测试注入：新增调用次数 / 下一次新增失败 / 指定商户失败次数 / 指定交易单号失败次数 / 补全失败次数。 */
        public int addCalls = 0;
        public int failNextAdds = 0;
        public String failMerchant = null;
        public int failMerchantRemaining = 0;
        public String failTradeNo = null;
        public int failTradeNoRemaining = 0;
        public int failFills = 0;
        public int fillCalls = 0;
        public int overwriteAttempts = 0;

        public synchronized long addRaw(Txn t) {
            Txn n = copy(t);
            n.id = nextId++;
            list.add(n);
            return n.id;
        }

        public synchronized Txn get(long id) {
            for (Txn t : list) if (t.id == id) return t;
            return null;
        }

        public synchronized int count() {
            return list.size();
        }

        public synchronized long expense() {
            long s = 0;
            for (Txn t : list) if (t.kind == 0) s += t.cents;
            return s;
        }

        public synchronized long income() {
            long s = 0;
            for (Txn t : list) if (t.kind == 1) s += t.cents;
            return s;
        }

        public synchronized String expenseText() {
            return ReconText.yuan(expense());
        }

        public synchronized String incomeText() {
            return ReconText.yuan(income());
        }

        public synchronized List<Txn> all() {
            List<Txn> out = new ArrayList<Txn>();
            for (Txn t : list) out.add(copy(t));
            return out;
        }

        public synchronized int countTradeNo(String tradeNo) {
            int n = 0;
            for (Txn t : list) if (tradeNo.equals(t.tradeNo)) n++;
            return n;
        }

        public synchronized int countMerchant(String merchant) {
            int n = 0;
            for (Txn t : list) if (merchant.equals(t.merchant)) n++;
            return n;
        }

        /** 模拟用户在账本里编辑备注（不改其他字段）。 */
        public synchronized void editNote(long id, String note) {
            Txn t = get(id);
            if (t != null) t.note = note;
        }

        public synchronized void editCategory(long id, String category) {
            Txn t = get(id);
            if (t != null) t.category = category;
        }

        public synchronized void editAmount(long id, long cents) {
            Txn t = get(id);
            if (t != null) t.cents = cents;
        }

        public synchronized boolean delete(long id) {
            Txn t = get(id);
            if (t == null) return false;
            list.remove(t);
            return true;
        }

        public synchronized List<Txn> snapshot() {
            List<Txn> out = new ArrayList<Txn>();
            for (Txn t : list) out.add(copy(t));
            return out;
        }

        public synchronized AddResult add(Txn t, String fp, boolean force) {
            addCalls++;
            if (failNextAdds > 0) {
                failNextAdds--;
                return new AddResult(ADD_FAILED, 0);
            }
            if (failMerchant != null && failMerchantRemaining > 0 && failMerchant.equals(t.merchant)) {
                failMerchantRemaining--;
                return new AddResult(ADD_FAILED, 0);
            }
            if (failTradeNo != null && failTradeNoRemaining > 0 && failTradeNo.equals(t.tradeNo)) {
                failTradeNoRemaining--;
                return new AddResult(ADD_FAILED, 0);
            }
            if (!force && fp != null && !fp.isEmpty() && fpToId.containsKey(fp)) {
                return new AddResult(ADD_DUPLICATE, 0);
            }
            Txn n = copy(t);
            n.id = nextId++;
            list.add(n);
            if (fp != null && !fp.isEmpty()) {
                if (force) fpToId.put("force|" + n.id, n.id);
                else fpToId.put(fp, n.id);
            }
            return new AddResult(ADD_OK, n.id);
        }

        public synchronized int fill(long id, FillPlan p) {
            fillCalls++;
            if (failFills > 0) {
                failFills--;
                return 0;
            }
            Txn t = get(id);
            if (t == null) return 0;
            int n = 0;
            // 严格只补空白：若计划想写非空字段，不覆盖并记为违规
            if (!p.merchant.isEmpty()) {
                if (t.merchant == null || t.merchant.isEmpty()) {
                    t.merchant = p.merchant;
                    n++;
                } else overwriteAttempts++;
            }
            if (!p.category.isEmpty()) {
                boolean blank = t.category == null || t.category.isEmpty() || "其他".equals(t.category);
                if (blank) {
                    t.category = p.category;
                    n++;
                } else overwriteAttempts++;
            }
            if (!p.note.isEmpty()) {
                if (t.note == null || t.note.isEmpty()) {
                    t.note = p.note;
                    n++;
                } else overwriteAttempts++;
            }
            if (!p.srcCat.isEmpty()) {
                if (t.srcCat == null || t.srcCat.isEmpty()) {
                    t.srcCat = p.srcCat;
                    n++;
                } else overwriteAttempts++;
            }
            if (!p.tradeNo.isEmpty()) {
                if (t.tradeNo == null || t.tradeNo.isEmpty()) {
                    t.tradeNo = p.tradeNo;
                    n++;
                } else overwriteAttempts++;
            }
            return n;
        }
    }

    // =====================================================================
    // 内存映射
    // =====================================================================

    public static final class MemLinks implements ReconLinks {
        private final Map<String, Link> map = new HashMap<String, Link>();
        public int saveCalls = 0;
        public String failRowFp = null;
        public int failRemaining = 0;

        public synchronized Map<String, Link> loadAll() {
            return new HashMap<String, Link>(map);
        }

        public synchronized void save(Link link) {
            saveCalls++;
            if (failRowFp != null && failRemaining > 0 && failRowFp.equals(link.rowFp)) {
                failRemaining--;
                throw new RuntimeException("simulated link save failure");
            }
            map.put(link.rowFp, link);
        }

        public synchronized int size() {
            return map.size();
        }

        public synchronized Link get(String rowFp) {
            return map.get(rowFp);
        }

        public synchronized Link ofRow(ReconResult.RowResult rr) {
            return rr == null ? null : map.get(rr.row.rowFp);
        }

        public synchronized Link ofMerchant(ReconResult r, String merchant) {
            ReconResult.RowResult rr = byMerchant(r, merchant);
            return rr == null ? null : map.get(rr.row.rowFp);
        }
    }

    private static Txn copy(Txn s) {
        Txn t = new Txn();
        t.id = s.id;
        t.ts = s.ts;
        t.cents = s.cents;
        t.kind = s.kind;
        t.category = s.category;
        t.merchant = s.merchant;
        t.note = s.note;
        t.source = s.source;
        t.raw = s.raw;
        t.tradeNo = s.tradeNo;
        t.srcCat = s.srcCat;
        t.ocrImage = s.ocrImage;
        t.ocrRow = s.ocrRow;
        return t;
    }
}
