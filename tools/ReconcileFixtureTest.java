import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Txn;
import com.dsh.autoledger.recon.ReconAction;
import com.dsh.autoledger.recon.ReconAction.Decision;
import com.dsh.autoledger.recon.ReconCommit;
import com.dsh.autoledger.recon.ReconEngine;
import com.dsh.autoledger.recon.ReconEngine.PlanCounts;
import com.dsh.autoledger.recon.ReconFile;
import com.dsh.autoledger.recon.ReconResult;
import com.dsh.autoledger.recon.ReconResult.RowResult;
import com.dsh.autoledger.recon.ReconRow;
import com.dsh.autoledger.recon.ReconText;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * T19 两份虚构样例（微信、支付宝）+ T20/T21/T22 设备复现用样例文件的端到端引擎测试。
 * 全部虚构；样例在 sessions/小账/ui-review-v4/recon/fixtures/，种子 SQL 见同目录 seed/。
 */
public class ReconcileFixtureTest {

    static void check(String n, Object a, Object e) {
        ReconcileTestKit.check(n, a, e);
    }

    static void truth(String n, boolean c) {
        ReconcileTestKit.truth(n, c);
    }

    static void section(String t) {
        ReconcileTestKit.section(t);
    }

    static String fixtures = "..\\ui-review-v4\\recon\\fixtures";

    static long idOf(ReconcileTestKit.MemLedger l, String merchant, String note) {
        for (Txn t : l.all()) {
            if (merchant.equals(t.merchant) && (note == null || note.equals(t.note))) return t.id;
        }
        return -1;
    }

    static Map<String, Decision> decisions(Object... pairs) {
        return ReconcileTestKit.decisions(pairs);
    }

    static ReconCommit.Result commit(ReconFile f, ReconResult r, Map<String, Decision> d,
                                     ReconcileTestKit.MemLedger l, ReconcileTestKit.MemLinks k) {
        ReconCommit.Request q = new ReconCommit.Request();
        q.file = f;
        q.preview = r;
        q.decisions = d;
        return ReconEngine.commit(q, l, k);
    }

    static Map<String, Decision> none() {
        return new HashMap<String, Decision>();
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) fixtures = args[0];
        section("T19 微信虚构样例");
        t19Wechat();
        section("T19 微信 XLSX 同源样例");
        t19WechatXlsx();
        section("T19 支付宝虚构样例");
        t19Alipay();
        section("T20 固定样例文件与内联定义一致");
        t20Fixture();
        section("T21 设备复现样例：重叠导入 / 同额不同订单 / 跨平台 / 多候选 / 补全");
        t21Fixtures();
        section("T22 设备复现样例：预览后自动入账 / 逐项提交");
        t22Fixture();
        ReconcileTestKit.summary("ReconcileFixtureTest");
    }

    // =====================================================================
    // T19 微信
    // =====================================================================

    static void t19Wechat() throws Exception {
        ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\wechat-demo-2026-11.csv", "wechat-demo-2026-11.csv");
        check("解析无错误", f.error, "");
        check("来源=微信账单", f.format, "微信账单");
        check("账期=2026-11-01 至 2026-11-30", f.periodExplicit + "/" + f.periodText, "true/2026-11-01 至 2026-11-30");
        check("数据行 17（有效 10 / 排除 5 / 待核对 2 / 忽略 0）",
                f.totalRows + "/" + f.validCount + "/" + f.excludedCount + "/" + f.uncertainCount + "/" + f.ignoredRows,
                "17/10/5/2/0");
        check("有效合计：支出 301.40", f.expenseCents, 30140L);
        check("有效合计：收入 0.00", f.incomeCents, 0L);
        check("排除：转账 1", ReconcileTestKit.countExcluded(f, Csv.RECON_TRANSFER), 1);
        check("排除：整笔退款 1", ReconcileTestKit.countExcluded(f, Csv.RECON_REFUND_FULL), 1);
        check("排除：关闭订单 1", ReconcileTestKit.countExcluded(f, Csv.RECON_CLOSED), 1);
        check("排除：无金额 1", ReconcileTestKit.countExcluded(f, Csv.RECON_MISSING_AMOUNT), 1);
        check("排除：缺日期 1", ReconcileTestKit.countExcluded(f, Csv.RECON_MISSING_DATE), 1);
        check("待核对（不确定）：部分退款 2", ReconcileTestKit.countUncertain(f, Csv.RECON_REFUND_PARTIAL), 2);
        check("排除行附原因说明", f.excluded.get(0).reasonExplain().isEmpty(), false);

        ReconcileTestKit.MemLedger l = ReconcileTestKit.t19WechatLedger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        check("账本初始 9 笔 / 支出 265.40", l.count() + "/" + l.expense(), "9/26540");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        check("四组=4/3/1/2", ReconcileTestKit.groups(r), "4/3/1/2");
        check("四组之和=10", r.groupSum() + "/" + r.validCount(), "10/10");
        check("含缺日期行 → 无法充分比较", r.comparable, false);
        truth("范围警告含「存在缺日期行」", r.scopeWarning.contains("存在缺日期行") && r.scopeWarning.contains("无法充分比较"));
        check("范围说明=整月", r.scopeText, "2026-11-01 至 2026-11-30（整月）");
        check("账本独有项 3 笔（现金/其他平台/自动未列出）", r.ledgerOnly.size(), 3);
        check("范围内账本 9 笔", r.scopeLedgerCount, 9);

        RowResult shop = ReconcileTestKit.byMerchant(r, "示例包子铺");
        RowResult cin = ReconcileTestKit.byMerchant(r, "示例电影院");
        RowResult tea = ReconcileTestKit.byMerchant(r, "示例茶饮");
        RowResult store1 = ReconcileTestKit.bySeq(r, 3);
        RowResult store2 = ReconcileTestKit.bySeq(r, 9);
        RowResult conv = ReconcileTestKit.byMerchant(r, "示例便利店");
        RowResult bread = ReconcileTestKit.byMerchant(r, "示例面包店");
        RowResult drug = ReconcileTestKit.byMerchant(r, "示例药店");
        RowResult flower = ReconcileTestKit.byMerchant(r, "示例花店");
        check("包子铺=已匹配（交易单号）", shop.group + "/" + shop.basis.contains("交易单号一致"), "0/true");
        check("电影院=已匹配（同秒同额同商户，账本无单号）", cin.group + "/" + cin.basis.contains("同秒、同额、同向、同商户"), "0/true");
        check("电影院可补字段=分类/备注/交易单号", cin.enrichable + "/" + cin.fillFields, "true/[分类, 备注, 交易单号]");
        check("茶饮=已匹配且可补", tea.group + "/" + tea.enrichable, "0/true");
        check("超市第 1 行=疑似漏记", store1.group, ReconRow.GROUP_MISSING);
        check("超市第 2 行=疑似重复（文件内重复）", store2.group, ReconRow.GROUP_DUP);
        check("便利店=待核对（同秒同额商户不同）", conv.group, ReconRow.GROUP_REVIEW);
        truth("便利店依据含商户不一致", conv.basis.contains("商户不一致"));
        check("便利店候选=示例咖啡 1 条", conv.candidates.size() + "/" + conv.candidates.get(0).merchant, "1/示例咖啡");
        check("面包店=待核对（时间接近同额同商户）", bread.group, ReconRow.GROUP_REVIEW);
        truth("面包店依据含 1 分 10 秒与仅候选", bread.basis.contains("1 分 10 秒") && bread.basis.contains("仅候选"));
        check("面包店候选 1 条", bread.candidates.size(), 1);
        check("药店=疑似漏记", drug.group, ReconRow.GROUP_MISSING);
        check("花店盆栽=疑似漏记", flower.group, ReconRow.GROUP_MISSING);

        boolean cash = false, other = false, auto = false;
        for (Txn t : r.ledgerOnly) {
            String note = ReconText.ledgerSourceNote(t, r.file.channel);
            if ("现金买菜".equals(t.merchant)) cash = note.contains("手动记账") && note.contains("现金");
            if ("其他平台店".equals(t.merchant)) other = note.contains("其他平台");
            if ("自动记的店".equals(t.merchant)) auto = note.contains("同来源但文件未列出");
        }
        truth("账本独有：现金/其他平台/自动未列出 分别标注", cash && other && auto);
        check("预览不写账本", l.count() + "/" + l.expense(), "9/26540");
        check("预览不写映射", k.size(), 0);

        // 逐项处理：补记超市+药店、补全电影院+茶饮、关联面包店
        long breadLedgerId = bread.candidates.get(0).id;
        Map<String, Decision> d = decisions(
                store1, Decision.of(ReconAction.ADD),
                drug, Decision.of(ReconAction.ADD),
                cin, Decision.of(ReconAction.ENRICH),
                tea, Decision.of(ReconAction.ENRICH),
                bread, Decision.link(breadLedgerId));
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗：新增 2、补全 2、关联 1、跳过 5",
                pc.newCount + "/" + pc.enrichCount + "/" + pc.linkCount + "/" + pc.skipCount, "2/2/1/5");
        check("确认弹窗：新增支出 98.30（66.80+31.50）", pc.addExpenseCents, 9830L);
        check("确认弹窗：新增收入 0", pc.addIncomeCents, 0L);

        ReconCommit.Result res = commit(f, r, d, l, k);
        check("提交：新增 2 / 补全 2 / 关联 1 / 跳过 5 / 待处理 0 / 失败 0",
                res.added + "/" + res.enriched + "/" + res.linked + "/" + res.skipped + "/" + res.pending + "/" + res.failed,
                "2/2/1/5/0/0");
        check("提交合计=10", res.total(), 10);
        check("新增支出 98.30", res.addedExpenseCents, 9830L);
        check("提交后账本 11 笔 / 支出 363.70", l.count() + "/" + l.expense(), "11/36370");
        check("包子铺原备注不变", idOf(l, "示例包子铺", "原备注") > 0, true);
        check("电影院已补：备注/分类/单号", idOf(l, "示例电影院", "电影票") > 0, true);
        check("电影院分类/单号", l.get(idOf(l, "示例电影院", "电影票")).category + "/" + l.get(idOf(l, "示例电影院", "电影票")).tradeNo, "娱乐/WX-DEMO-0004");
        check("茶饮已补：备注/分类/单号", l.get(idOf(l, "示例茶饮", "奶茶")).category + "/" + l.get(idOf(l, "示例茶饮", "奶茶")).tradeNo, "餐饮/WX-DEMO-0014");
        check("超市两笔都在（1 笔原有? 无 → 新增 1 + 文件 2 行只补 1 笔）",
                l.countMerchant("示例超市") + "/" + l.countTradeNo("WX-DEMO-0003"), "1/1");
        check("药店新增 1 笔：医疗 31.50", l.countMerchant("示例药店") + "/" + l.get(idOf(l, "示例药店", "药品")).category
                + "/" + l.get(idOf(l, "示例药店", "药品")).cents, "1/医疗/3150");
        check("面包店仅关联：账本备注未改", idOf(l, "示例面包店", "") > 0, true);
        truth("面包店映射指向原记录", k.ofRow(bread) != null && k.ofRow(bread).ledgerId == breadLedgerId);
        check("咖啡候选未被改动（备注仍空）", l.get(idOf(l, "示例咖啡", "")).note, "");
        check("映射 5 条（2 ADD + 2 ENRICH + 1 LINK）", k.size(), 5);

        // 重导
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=7/1/1/1", ReconcileTestKit.groups(r2), "7/1/1/1");
        check("重导账本独有项仍 3", r2.ledgerOnly.size(), 3);
        ReconCommit.Result res2 = commit(f, r2, none(), l, k);
        check("重导默认新增 0 / 跳过 10", res2.added + "/" + res2.skipped, "0/10");
        check("重导后账本 11 笔 / 支出 363.70", l.count() + "/" + l.expense(), "11/36370");
        System.out.println(ReconcileTestKit.dumpPreview(r));
        System.out.println(ReconcileTestKit.dumpCommit(res));
    }

    // =====================================================================
    // T19 支付宝
    // =====================================================================

    static void t19WechatXlsx() throws Exception {
        String path = fixtures + "\\wechat-demo-2026-11.xlsx";
        byte[] data = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
        ReconFile f = ReconFile.parse(data, "wechat-demo-2026-11.xlsx");
        check("XLSX 解析无错误", f.error, "");
        check("XLSX 来源=微信账单", f.format, "微信账单");
        check("XLSX 账期=2026-11-01 至 2026-11-30", f.periodExplicit + "/" + f.periodText, "true/2026-11-01 至 2026-11-30");
        check("XLSX 有效 10 / 排除 5 / 待核对 2 / 忽略 0",
                f.validCount + "/" + f.excludedCount + "/" + f.uncertainCount + "/" + f.ignoredRows, "10/5/2/0");
        check("XLSX 有效合计：支出 301.40 / 收入 0", f.expenseCents + "/" + f.incomeCents, "30140/0");
        ReconResult r = ReconEngine.analyze(f, ReconcileTestKit.t19WechatLedger().snapshot(), new ReconcileTestKit.MemLinks());
        check("XLSX 四组=4/3/1/2", ReconcileTestKit.groups(r), "4/3/1/2");
        check("XLSX 账本独有项 3", r.ledgerOnly.size(), 3);
        check("XLSX 含缺日期行 → 无法充分比较", r.comparable, false);
    }

    static void t19Alipay() throws Exception {
        ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\alipay-demo-2026-11.csv", "alipay-demo-2026-11.csv");
        check("解析无错误", f.error, "");
        check("来源=支付宝账单", f.format, "支付宝账单");
        check("渠道=alipay", f.channel, "alipay");
        check("账期=2026-11-01 至 2026-11-30", f.periodExplicit + "/" + f.periodText, "true/2026-11-01 至 2026-11-30");
        check("数据行 15（有效 9 / 排除 6 / 待核对 0 / 忽略 0）",
                f.totalRows + "/" + f.validCount + "/" + f.excludedCount + "/" + f.uncertainCount + "/" + f.ignoredRows,
                "15/9/6/0/0");
        check("有效合计：支出 269.90", f.expenseCents, 26990L);
        check("有效合计：收入 50.00", f.incomeCents, 5000L);
        check("排除：转账 1", ReconcileTestKit.countExcluded(f, Csv.RECON_TRANSFER), 1);
        check("排除：整笔退款 1", ReconcileTestKit.countExcluded(f, Csv.RECON_REFUND_FULL), 1);
        check("排除：不计收支 1", ReconcileTestKit.countExcluded(f, Csv.RECON_NON_FLOW), 1);
        check("排除：无金额 1", ReconcileTestKit.countExcluded(f, Csv.RECON_MISSING_AMOUNT), 1);
        check("排除：缺日期 1", ReconcileTestKit.countExcluded(f, Csv.RECON_MISSING_DATE), 1);
        check("排除：关闭订单 1", ReconcileTestKit.countExcluded(f, Csv.RECON_CLOSED), 1);

        ReconcileTestKit.MemLedger l = ReconcileTestKit.t19AlipayLedger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        check("账本初始 7 笔 / 支出 232.00", l.count() + "/" + l.expense(), "7/23200");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        check("四组=3/4/1/1", ReconcileTestKit.groups(r), "3/4/1/1");
        check("四组之和=9", r.groupSum() + "/" + r.validCount(), "9/9");
        check("含缺日期行 → 无法充分比较", r.comparable, false);
        check("账本独有项 3 笔", r.ledgerOnly.size(), 3);
        check("范围内账本 7 笔", r.scopeLedgerCount, 7);

        RowResult noodle = ReconcileTestKit.byMerchant(r, "示例面馆");
        RowResult metro = ReconcileTestKit.byMerchant(r, "示例地铁");
        RowResult hair = ReconcileTestKit.byMerchant(r, "示例理发店");
        RowResult bbq = ReconcileTestKit.byMerchant(r, "示例烤肉");
        RowResult store1 = ReconcileTestKit.bySeq(r, 6);
        RowResult store2 = ReconcileTestKit.bySeq(r, 7);
        RowResult work = ReconcileTestKit.byMerchant(r, "示例工作室");
        RowResult coffee = ReconcileTestKit.byMerchant(r, "示例咖啡");
        RowResult conv = ReconcileTestKit.byMerchant(r, "示例便利店");
        check("面馆=已匹配（交易单号）", noodle.group + "/" + noodle.basis.contains("交易单号一致"), "0/true");
        check("地铁=已匹配（同秒同额同商户）", metro.group, ReconRow.GROUP_MATCHED);
        check("地铁可补=分类/备注/来源分类/交易单号", metro.fillFields.toString(), "[分类, 备注, 来源分类, 交易单号]");
        check("理发店=已匹配且可补", hair.group + "/" + hair.enrichable, "0/true");
        check("理发店可补=备注/来源分类/交易单号", hair.fillFields.toString(), "[备注, 来源分类, 交易单号]");
        check("烤肉=待核对（跨渠道）", bbq.group, ReconRow.GROUP_REVIEW);
        truth("烤肉依据=跨渠道（文件支付宝/账本微信）", bbq.basis.contains("来源渠道不同") && bbq.basis.contains("文件：支付宝") && bbq.basis.contains("账本：微信"));
        check("烤肉候选 1 条（微信自动记账）", bbq.candidates.size() + "/" + bbq.candidates.get(0).merchant, "1/示例烤肉");
        check("超市第 1 行=疑似漏记", store1.group, ReconRow.GROUP_MISSING);
        check("超市第 2 行=疑似重复", store2.group, ReconRow.GROUP_DUP);
        check("工作室收入=疑似漏记", work.group + "/" + work.row.txn.kind, "1/1");
        check("咖啡=疑似漏记", coffee.group, ReconRow.GROUP_MISSING);
        check("便利店=疑似漏记", conv.group, ReconRow.GROUP_MISSING);
        check("预览不写账本", l.count() + "/" + l.expense(), "7/23200");

        long bbqId = bbq.candidates.get(0).id;
        Map<String, Decision> d = decisions(
                conv, Decision.of(ReconAction.ADD),
                coffee, Decision.of(ReconAction.ADD),
                metro, Decision.of(ReconAction.ENRICH),
                hair, Decision.of(ReconAction.ENRICH),
                bbq, Decision.link(bbqId));
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗：新增 2、补全 2、关联 1、跳过 4",
                pc.newCount + "/" + pc.enrichCount + "/" + pc.linkCount + "/" + pc.skipCount, "2/2/1/4");
        check("确认弹窗：新增支出 37.90（19.90+18.00）", pc.addExpenseCents, 3790L);
        ReconCommit.Result res = commit(f, r, d, l, k);
        check("提交：新增 2 / 补全 2 / 关联 1 / 跳过 4 / 待处理 0 / 失败 0",
                res.added + "/" + res.enriched + "/" + res.linked + "/" + res.skipped + "/" + res.pending + "/" + res.failed,
                "2/2/1/4/0/0");
        check("提交合计=9", res.total(), 9);
        check("提交后账本 9 笔 / 支出 269.90", l.count() + "/" + l.expense(), "9/26990");
        check("地铁已补：备注/分类/单号", l.get(idOf(l, "示例地铁", "地铁票")).category + "/" + l.get(idOf(l, "示例地铁", "地铁票")).tradeNo, "交通/ALI-DEMO-0002");
        check("理发店已补：备注/来源分类/单号",
                l.get(idOf(l, "示例理发店", "剪发")).srcCat + "/" + l.get(idOf(l, "示例理发店", "剪发")).tradeNo, "生活服务/ALI-DEMO-0010");
        check("理发店原分类仍为其他（不硬改）", l.get(idOf(l, "示例理发店", "剪发")).category, "其他");
        check("烤肉仅关联：备注未改", l.get(bbqId).note, "");
        truth("烤肉映射指向微信自动记账那条", k.ofRow(bbq) != null && k.ofRow(bbq).ledgerId == bbqId);
        check("便利店/咖啡已新增", l.countMerchant("示例便利店") + "/" + l.countMerchant("示例咖啡"), "1/1");
        check("映射 5 条", k.size(), 5);

        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=6/2/1/0", ReconcileTestKit.groups(r2), "6/2/1/0");
        check("重导账本独有项 3", r2.ledgerOnly.size(), 3);
        ReconCommit.Result res2 = commit(f, r2, none(), l, k);
        check("重导默认新增 0 / 跳过 9", res2.added + "/" + res2.skipped, "0/9");
        check("重导后账本 9 笔 / 支出 269.90", l.count() + "/" + l.expense(), "9/26990");
        System.out.println(ReconcileTestKit.dumpPreview(r));
        System.out.println(ReconcileTestKit.dumpCommit(res));
    }

    // =====================================================================
    // T20 固定样例文件
    // =====================================================================

    static void t20Fixture() throws Exception {
        String fixture = ReconcileTestKit.readFile(fixtures + "\\t20-fixed-demo.csv");
        check("T20 样例文件与测试内联定义一致", fixture, ReconcileTestKit.t20Csv());
        ReconFile f = ReconcileTestKit.parse(fixture, "t20-fixed-demo.csv");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        check("T20 文件初始四组=2/1/1/1", ReconcileTestKit.groups(r), "2/1/1/1");
        RowResult c = ReconcileTestKit.bySeq(r, 3);
        ReconCommit.Result res = commit(f, r, decisions(c, Decision.of(ReconAction.ADD)), l, k);
        check("T20 文件：只补记 C → 支出 86→109", res.added + "/" + l.expense(), "1/10900");
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("T20 文件重跑：新增 0、丁店仍待核对",
                commit(f, r2, none(), l, k).added + "/" + ReconcileTestKit.byMerchant(r2, "丁店").group, "0/3");
        check("T20 文件重跑四组=3/0/1/1", ReconcileTestKit.groups(r2), "3/0/1/1");
    }

    // =====================================================================
    // T21 小型设备复现样例
    // =====================================================================

    static void t21Fixtures() throws Exception {
        // 1) 同额不同订单（ORDER-1 在账本，ORDER-2 在文件）
        {
            ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\t21-same-amount-order2-demo.csv", "same-amount-order2");
            ReconcileTestKit.MemLedger l = ReconcileTestKit.t21SameAmountLedger();
            ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
            ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
            check("同额不同单号：疑似漏记（不硬配）", ReconcileTestKit.groups(r), "0/1/0/0");
            ReconCommit.Result res = commit(f, r, decisions(ReconcileTestKit.bySeq(r, 1), Decision.of(ReconAction.ADD)), l, k);
            check("补记 ORDER-2：新增 1、两单都保留", res.added + "/" + l.count(), "1/2");
            ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
            check("重导：ORDER-2 已匹配、ORDER-1 为账本独有", ReconcileTestKit.groups(r2) + "/" + r2.ledgerOnly.size(), "1/0/0/0/1");
            check("重导默认新增 0", commit(f, r2, none(), l, k).added, 0);
        }
        // 2) 跨平台付款
        {
            ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\t21-cross-channel-demo.csv", "cross-channel");
            ReconcileTestKit.MemLedger l = ReconcileTestKit.t21CrossLedger();
            ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
            ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
            RowResult rr = ReconcileTestKit.bySeq(r, 1);
            check("跨渠道：待核对 1、候选 1", ReconcileTestKit.groups(r) + "/" + rr.candidates.size(), "0/0/0/1/1");
            check("跨渠道默认不落账", commit(f, r, none(), l, k).added, 0);
            long auto = rr.candidates.get(0).id;
            check("人工确认关联：关联 1、新增 0", commit(f, r, decisions(rr, Decision.link(auto)), l, k).linked, 1);
            check("关联后账本仍 1 笔 / 支出 23.00", l.count() + "/" + l.expense(), "1/2300");
            ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
            check("重导：已匹配 1、新增 0", ReconcileTestKit.groups(r2) + "/" + commit(f, r2, none(), l, k).added, "1/0/0/0/0");
        }
        // 3) 多个候选
        {
            ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\t21-multi-candidate-demo.csv", "multi-candidate");
            ReconcileTestKit.MemLedger l = ReconcileTestKit.t21MultiLedger();
            ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
            ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
            RowResult x1 = ReconcileTestKit.bySeq(r, 1);
            RowResult x2 = ReconcileTestKit.bySeq(r, 2);
            check("多候选：两行各 2 候选 → 0/0/0/2", ReconcileTestKit.groups(r) + "/" + x1.candidates.size() + "/" + x2.candidates.size(), "0/0/0/2/2/2");
            check("多候选默认不落账", commit(f, r, none(), l, k).added, 0);
            Map<String, Decision> d = decisions(x1, Decision.link(l.all().get(0).id), x2, Decision.link(l.all().get(1).id));
            ReconCommit.Result res = commit(f, r, d, l, k);
            check("分别关联不同记录：关联 2、新增 0、账本仍 2", res.linked + "/" + res.added + "/" + l.count(), "2/0/2");
            ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
            check("重导：两行都匹配、新增 0", ReconcileTestKit.groups(r2) + "/" + commit(f, r2, none(), l, k).added, "2/0/0/0/0");
        }
        // 4) 仅补空白字段
        {
            ReconFile f = ReconcileTestKit.parseFile(fixtures + "\\t21-enrich-demo.csv", "enrich");
            ReconcileTestKit.MemLedger l = ReconcileTestKit.t21EnrichLedger();
            ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
            ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
            RowResult rr = ReconcileTestKit.bySeq(r, 1);
            check("补全样例：已匹配且可补 分类/备注/交易单号", ReconcileTestKit.groups(r) + "/" + rr.fillFields, "1/0/0/0/[分类, 备注, 交易单号]");
            check("默认暂不处理（不自动补）", commit(f, r, none(), l, k).enriched, 0);
            check("账本仍为空备注", l.get(l.all().get(0).id).note, "");
            ReconCommit.Result res = commit(f, r, decisions(rr, Decision.of(ReconAction.ENRICH)), l, k);
            check("仅补空白：补全 1、新增 0", res.enriched + "/" + res.added, "1/0");
            check("补全结果：备注/分类/单号", l.get(l.all().get(0).id).note + "/" + l.get(l.all().get(0).id).category + "/"
                    + l.get(l.all().get(0).id).tradeNo, "早餐/餐饮/DEMO-R");
            check("未覆盖尝试", l.overwriteAttempts, 0);
            ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
            check("重导：已匹配、不再可补、新增 0", ReconcileTestKit.groups(r2) + "/" + ReconcileTestKit.bySeq(r2, 1).enrichable
                    + "/" + commit(f, r2, none(), l, k).added, "1/0/0/0/false/0");
        }
    }

    // =====================================================================
    // T22 设备复现样例
    // =====================================================================

    static void t22Fixture() throws Exception {
        // 重叠导入（T20 账本 + T20 文件先只补 C，再用 T21 重叠文件）
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile t20 = ReconcileTestKit.parseFile(fixtures + "\\t20-fixed-demo.csv", "t20-fixed-demo.csv");
        ReconResult r = ReconEngine.analyze(t20, l.snapshot(), k);
        check("T21 重叠：先补 T20 的 C", commit(t20, r, decisions(ReconcileTestKit.bySeq(r, 3), Decision.of(ReconAction.ADD)), l, k).added, 1);
        ReconFile overlap = ReconcileTestKit.parseFile(fixtures + "\\t21-overlap-demo.csv", "t21-overlap-demo.csv");
        ReconResult ro = ReconEngine.analyze(overlap, l.snapshot(), k);
        check("T21 重叠文件四组=2/1/0/1", ReconcileTestKit.groups(ro), "2/1/0/1");
        check("T21 重叠文件：甲/丙已匹配、丁待核对 2 候选、戊漏记",
                ReconcileTestKit.byMerchant(ro, "甲店").group + "/" + ReconcileTestKit.byMerchant(ro, "丙店").group
                        + "/" + ReconcileTestKit.byMerchant(ro, "丁店").candidates.size()
                        + "/" + ReconcileTestKit.byMerchant(ro, "戊店").group, "0/0/2/1");
        ReconCommit.Result reso = commit(overlap, ro, decisions(ReconcileTestKit.byMerchant(ro, "戊店"), Decision.of(ReconAction.ADD)), l, k);
        check("T21 重叠：补记戊店 → 新增 1、账本 6 笔 / 支出 151.00", reso.added + "/" + l.count() + "/" + l.expense(), "1/6/15100");
        ReconResult ro2 = ReconEngine.analyze(overlap, l.snapshot(), k);
        check("T21 重叠重导：四组=3/0/0/1、新增 0", ReconcileTestKit.groups(ro2) + "/" + commit(overlap, ro2, none(), l, k).added, "3/0/0/1/0");

        // T22 样例文件（T20 + 戊店）
        ReconFile t22 = ReconcileTestKit.parseFile(fixtures + "\\t22-demo.csv", "t22-demo.csv");
        ReconcileTestKit.MemLedger l22 = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k22 = new ReconcileTestKit.MemLinks();
        ReconResult r22 = ReconEngine.analyze(t22, l22.snapshot(), k22);
        check("T22 样例文件四组=2/2/1/1", ReconcileTestKit.groups(r22), "2/2/1/1");
        RowResult c = ReconcileTestKit.bySeq(r22, 3);
        RowResult e = ReconcileTestKit.byMerchant(r22, "戊店");
        Map<String, Decision> d = decisions(c, Decision.of(ReconAction.ADD), e, Decision.of(ReconAction.ADD));
        PlanCounts pc = ReconEngine.planCounts(r22, d);
        check("T22 样例确认弹窗：新增 2、支出 65.00、跳过 4", pc.newCount + "/" + pc.addExpenseCents + "/" + pc.skipCount, "2/6500/4");
        ReconCommit.Result res = commit(t22, r22, d, l22, k22);
        check("T22 样例提交：新增 2、跳过 4、失败 0", res.added + "/" + res.skipped + "/" + res.failed, "2/4/0");
        check("T22 样例提交后账本 6 笔 / 支出 151.00", l22.count() + "/" + l22.expense(), "6/15100");
        ReconResult r22b = ReconEngine.analyze(t22, l22.snapshot(), k22);
        check("T22 样例重导：四组=4/0/1/1、新增 0", ReconcileTestKit.groups(r22b) + "/" + commit(t22, r22b, none(), l22, k22).added, "4/0/1/1/0");
    }
}
