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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * A09 智能对账引擎测试（纯 Java，桌面 JVM）：
 * T20 固定样例、T21 重导/重叠/同额不同订单/跨平台/多候选/人工关联/KEEP/IGNORE/补全、T22 提交复核/双击/部分失败重试。
 * 全部数据虚构；不依赖 Android、账本 Db 或模拟器。
 */
public class ReconcileEngineTest {

    static void check(String n, Object a, Object e) {
        ReconcileTestKit.check(n, a, e);
    }

    static void truth(String n, boolean c) {
        ReconcileTestKit.truth(n, c);
    }

    static void section(String t) {
        ReconcileTestKit.section(t);
    }

    public static void main(String[] args) {
        t20();
        t21ReimportAndOverlap();
        t21SameAmountDifferentOrdersAndConflict();
        t21CrossChannel();
        t21MultipleCandidatesAndManualLink();
        t21KeepIndependent();
        t21KeepOnMatched();
        t21Ignore();
        t21EnrichBlankOnly();
        t21ScopeAndLedgerOnly();
        t22AutoAddAfterPreview();
        t22EditAndDeleteAfterPreview();
        t22DoubleSubmit();
        t22PartialFailureAndRetry();
        previewCancelNoWrite();
        ReconcileTestKit.summary("ReconcileEngineTest");

        System.out.println("\n---- T20 证据输出 ----");
        ReconcileTestKit.MemLedger ledger = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks links = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t20-fixed-demo.csv");
        ReconResult r = ReconEngine.analyze(f, ledger.snapshot(), links);
        System.out.println(ReconcileTestKit.dumpPreview(r));
        RowResult c = ReconcileTestKit.bySeq(r, 3);
        ReconCommit.Request req = request(f, r, ReconcileTestKit.decisions(c, Decision.of(ReconAction.ADD)));
        ReconCommit.Result res = ReconEngine.commit(req, ledger, links);
        System.out.println(ReconcileTestKit.dumpCommit(res));
        System.out.println(ReconcileTestKit.ledgerLine(ledger));
        ReconResult r2 = ReconEngine.analyze(f, ledger.snapshot(), links);
        System.out.println("\n重跑四组=" + ReconcileTestKit.groups(r2) + "；" + ReconcileTestKit.ledgerLine(ledger));
        ReconCommit.Result res2 = ReconEngine.commit(request(f, r2, new HashMap<String, Decision>()), ledger, links);
        System.out.println("重跑默认提交：" + res2.countsLine() + "；" + ReconcileTestKit.ledgerLine(ledger));
    }

    static ReconCommit.Request request(ReconFile f, ReconResult r, Map<String, Decision> d) {
        ReconCommit.Request q = new ReconCommit.Request();
        q.file = f;
        q.preview = r;
        q.decisions = d;
        return q;
    }

    static ReconCommit.Result commit(ReconFile f, ReconResult r, Map<String, Decision> d,
                                     ReconcileTestKit.MemLedger l, ReconcileTestKit.MemLinks k) {
        return ReconEngine.commit(request(f, r, d), l, k);
    }

    static Map<String, Decision> none() {
        return new HashMap<String, Decision>();
    }

    // =====================================================================
    // T20 固定样例
    // =====================================================================

    static void t20() {
        section("T20 固定样例（全部虚构）");
        String csv = ReconcileTestKit.t20Csv();
        ReconFile f = ReconcileTestKit.parse(csv, "t20-fixed-demo.csv");
        check("解析无错误", f.error, "");
        check("来源=微信", f.format, "微信账单");
        check("渠道=wechat", f.channel, "wechat");
        check("账期被识别", f.periodExplicit, true);
        check("账期文本", f.periodText, "2026-11-01 至 2026-11-30");
        check("有效记录数", f.validCount, 5);
        check("排除行数", f.excludedCount, 0);
        check("不确定行数", f.uncertainCount, 0);
        check("文件支出合计(含重复行)", f.expenseCents, 10300L);
        check("文件收入合计", f.incomeCents, 0L);
        check("有效行序号 1..5", f.valid.get(0).seq + "/" + f.valid.get(4).seq, "1/5");
        check("C 两行 dupIndex=1/2", f.valid.get(2).dupIndex + "/" + f.valid.get(3).dupIndex, "1/2");
        truth("重复两行行指纹不同（稳定行号/出现序号）", !f.valid.get(2).rowFp.equals(f.valid.get(3).rowFp));

        ReconcileTestKit.MemLedger ledger = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks links = new ReconcileTestKit.MemLinks();
        check("初始账本 4 笔", ledger.count(), 4);
        check("初始账本支出 86", ledger.expense(), 8600L);
        long aId = ledger.all().get(0).id;
        long bId = ledger.all().get(1).id;

        ReconResult r = ReconEngine.analyze(f, ledger.snapshot(), links);
        check("初始四组=2/1/1/1", ReconcileTestKit.groups(r), "2/1/1/1");
        check("四组之和=参与对账行数 5", r.groupSum(), r.validCount());
        check("范围可比较（整月、无缺日期）", r.comparable, true);
        check("范围说明含整月", r.scopeText.contains("整月"), true);
        check("无范围警告", r.scopeWarning, "");
        check("账本独有项 0", r.ledgerOnly.size(), 0);
        check("预览不写账本", ledger.count(), 4);
        check("预览不写映射", links.size(), 0);

        RowResult a = ReconcileTestKit.byMerchant(r, "甲店");
        RowResult b = ReconcileTestKit.byMerchant(r, "乙店");
        RowResult c1 = ReconcileTestKit.bySeq(r, 3);
        RowResult c2 = ReconcileTestKit.bySeq(r, 4);
        RowResult ding = ReconcileTestKit.byMerchant(r, "丁店");
        check("甲店=已匹配", a.group, ReconRow.GROUP_MATCHED);
        check("甲店依据=交易单号一致", a.basis.contains("交易单号一致"), true);
        check("甲店匹配到 DEMO-A 记录", a.ledger == null ? -1L : a.ledger.id, aId);
        check("乙店=已匹配", b.group, ReconRow.GROUP_MATCHED);
        check("乙店匹配到 DEMO-B 记录", b.ledger == null ? -1L : b.ledger.id, bId);
        check("首条丙店=疑似漏记", c1.group, ReconRow.GROUP_MISSING);
        check("首条丙店默认暂不处理", c1.defaultAction, ReconAction.SKIP);
        check("第二条丙店=疑似重复", c2.group, ReconRow.GROUP_DUP);
        check("疑似重复依据含文件第 9 行", c2.basis.contains("文件第 9 行"), true);
        check("丁店=待核对", ding.group, ReconRow.GROUP_REVIEW);
        check("丁店候选 2 条", ding.candidates.size(), 2);
        truth("丁店依据含候选/人工判断", ding.basis.contains("候选") && ding.basis.contains("人工判断"));
        truth("丁店默认不勾选（暂不处理）", ding.defaultAction == ReconAction.SKIP);
        truth("甲/乙无空白可补（不改变原备注）", !a.enrichable && !b.enrichable);
        check("甲店账本备注原值", ledger.get(aId).note, "原备注甲");

        // 二次确认：只补记 C 23
        Map<String, Decision> d = ReconcileTestKit.decisions(c1, Decision.of(ReconAction.ADD));
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗 新增 1 笔", pc.newCount, 1);
        check("确认弹窗 新增支出 23.00", pc.addExpenseCents, 2300L);
        check("确认弹窗 新增收入 0.00", pc.addIncomeCents, 0L);
        check("确认弹窗 跳过 4 笔", pc.skipCount, 4);
        check("确认弹窗 合计=5", pc.total(), 5);
        check("确认弹窗不写账本", ledger.count(), 4);

        ReconCommit.Result res = commit(f, r, d, ledger, links);
        check("提交 新增 1", res.added, 1);
        check("提交 补全 0", res.enriched, 0);
        check("提交 关联 0", res.linked, 0);
        check("提交 跳过 4", res.skipped, 4);
        check("提交 待处理 0", res.pending, 0);
        check("提交 失败 0", res.failed, 0);
        check("提交合计=5", res.total(), 5);
        check("提交新增支出 23.00", res.addedExpenseCents, 2300L);
        check("提交新增收入 0.00", res.addedIncomeCents, 0L);
        check("提交后账本支出 109", ledger.expense(), 10900L);
        check("提交后账本 5 笔", ledger.count(), 5);
        check("甲店原备注不变", ledger.get(aId).note, "原备注甲");
        check("乙店原备注不变", ledger.get(bId).note, "原备注乙");
        check("丁店两笔未动（仍 2 笔 29）", ledger.countMerchant("丁店"), 2);
        check("新增丙店记录 1 笔", ledger.countMerchant("丙店"), 1);
        check("新增丙店记录交易单号 DEMO-C", ledger.countTradeNo("DEMO-C"), 1);
        Txn addedC = null;
        for (Txn t : ledger.all()) if ("丙店".equals(t.merchant)) addedC = t;
        truth("新增记录：23.00 支出 丙商品（备注列=商品列，沿用 Csv 语义）", addedC != null && addedC.cents == 2300L
                && addedC.kind == 0 && "丙商品".equals(addedC.note));
        truth("新增记录：2026-11-18 19:00:00", addedC != null && addedC.ts == ReconcileTestKit.ms("2026-11-18 19:00:00"));
        truth("新增记录来源=导入，raw=recon|wechat", addedC != null && addedC.source == 2
                && addedC.raw.startsWith("recon|wechat|"));
        check("提交后映射 1 条", links.size(), 1);
        check("映射动作=ADD 且指向新增记录", links.ofRow(c1) == null ? "null" : (links.ofRow(c1).action + ":" + (links.ofRow(c1).ledgerId == addedC.id)), "1:true");

        // 重跑：新增 0，丁店仍待核对
        ReconResult r2 = ReconEngine.analyze(f, ledger.snapshot(), links);
        check("重跑四组=3/0/1/1", ReconcileTestKit.groups(r2), "3/0/1/1");
        check("重跑四组之和=5", r2.groupSum(), 5);
        check("重跑首条丙店=已匹配（映射）", ReconcileTestKit.bySeq(r2, 3).group, ReconRow.GROUP_MATCHED);
        check("重跑首条丙店依据含此前处理", ReconcileTestKit.bySeq(r2, 3).basis.contains("上次已处理"), true);
        check("重跑第二条丙店仍=疑似重复", ReconcileTestKit.bySeq(r2, 4).group, ReconRow.GROUP_DUP);
        RowResult ding2 = ReconcileTestKit.byMerchant(r2, "丁店");
        check("重跑丁店仍=待核对", ding2.group, ReconRow.GROUP_REVIEW);
        check("重跑丁店仍 2 候选", ding2.candidates.size(), 2);
        check("重跑账本独有项 0", r2.ledgerOnly.size(), 0);
        ReconCommit.Result res2 = commit(f, r2, none(), ledger, links);
        check("重跑默认提交新增 0", res2.added, 0);
        check("重跑默认提交跳过 5", res2.skipped, 5);
        check("重跑后账本仍 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");
        check("重跑后映射仍 1 条", links.size(), 1);

        // 旧决定（误把已处理行再补记）→ 待处理，不重复新增
        Map<String, Decision> stale = ReconcileTestKit.decisions(ReconcileTestKit.bySeq(r2, 3), Decision.of(ReconAction.ADD));
        ReconCommit.Result res3 = commit(f, r2, stale, ledger, links);
        check("已处理行再次补记 → 新增 0", res3.added, 0);
        check("已处理行再次补记 → 待处理 1", res3.pending, 1);
        truth("待处理依据含此前已处理", res3.pendingRows.get(0).detail.contains("此前已处理"));
        check("账本仍 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");

        // 丁店由用户核对：人工确认关联到其中一条丁店记录 → 重导不重复
        RowResult ding3 = ReconcileTestKit.byMerchant(r2, "丁店");
        long pick = ding3.candidates.get(0).id;
        ReconCommit.Result res4 = commit(f, r2, ReconcileTestKit.decisions(ding3, Decision.link(pick)), ledger, links);
        check("丁店人工关联：关联 1、新增 0", res4.linked + "/" + res4.added, "1/0");
        check("关联后账本仍 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");
        ReconResult r3 = ReconEngine.analyze(f, ledger.snapshot(), links);
        check("丁店关联后重导四组=4/0/1/0", ReconcileTestKit.groups(r3), "4/0/1/0");
        check("丁店已匹配（人工确认关联）", ReconcileTestKit.byMerchant(r3, "丁店").group, ReconRow.GROUP_MATCHED);
        check("另一条丁店记录成为账本独有项 1 笔", r3.ledgerOnly.size(), 1);
        check("丁店关联重导新增 0", commit(f, r3, none(), ledger, links).added, 0);
        check("账本仍 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");
    }

    // =====================================================================
    // T21 重新导入 / 部分重叠
    // =====================================================================

    static void t21ReimportAndOverlap() {
        section("T21 重新导入、部分重叠（不重复入账）");
        ReconcileTestKit.MemLedger ledger = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks links = new ReconcileTestKit.MemLinks();
        String f1 = ReconcileTestKit.wechatCsv(
                "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注",
                "2026-11-11 10:00:00,商户消费,乙店,乙商品,支出,¥17.00,零钱,支付成功,DEMO-B,M-B,乙备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注");
        ReconFile fileA = ReconcileTestKit.parse(f1, "recon-a.csv");
        ReconResult ra = ReconEngine.analyze(fileA, ledger.snapshot(), links);
        check("A 文件四组=2/1/0/0", ReconcileTestKit.groups(ra), "2/1/0/0");
        check("A 文件账本独有项=丁店 2 笔（未覆盖/其他来源）", ra.ledgerOnly.size(), 2);
        ReconCommit.Result resA = commit(fileA, ra, ReconcileTestKit.decisions(
                ReconcileTestKit.bySeq(ra, 3), Decision.of(ReconAction.ADD)), ledger, links);
        check("A 文件补记 C：新增 1", resA.added, 1);
        check("账本 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");

        // 同一文件重新导入
        ReconResult ra2 = ReconEngine.analyze(fileA, ledger.snapshot(), links);
        check("A 文件重导四组=3/0/0/0", ReconcileTestKit.groups(ra2), "3/0/0/0");
        ReconCommit.Result resA2 = commit(fileA, ra2, none(), ledger, links);
        check("A 文件重导新增 0", resA2.added, 0);
        check("A 文件重导跳过 3", resA2.skipped, 3);
        check("重导后账本仍 5 笔/支出 109", ledger.count() + "/" + ledger.expense(), "5/10900");

        // 部分重叠的新文件 B：A、C、丁店（待核对）+ 新漏记 戊店 42
        String fB = ReconcileTestKit.wechatCsv(
                "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注",
                "2026-11-15 12:30:20,商户消费,丁店,丁商品,支出,¥29.00,零钱,支付成功,,M-D,丁备注",
                "2026-11-19 10:00:00,商户消费,戊店,戊商品,支出,¥42.00,零钱,支付成功,DEMO-E,M-E,戊备注");
        ReconFile fileB = ReconcileTestKit.parse(fB, "recon-b.csv");
        ReconResult rb = ReconEngine.analyze(fileB, ledger.snapshot(), links);
        check("B 文件四组=2/1/0/1", ReconcileTestKit.groups(rb), "2/1/0/1");
        check("B 文件 甲店=已匹配", ReconcileTestKit.byMerchant(rb, "甲店").group, ReconRow.GROUP_MATCHED);
        check("B 文件 丙店=已匹配（重叠行不重复）", ReconcileTestKit.byMerchant(rb, "丙店").group, ReconRow.GROUP_MATCHED);
        check("B 文件 丁店=待核对 2 候选", ReconcileTestKit.byMerchant(rb, "丁店").candidates.size(), 2);
        check("B 文件 戊店=疑似漏记", ReconcileTestKit.byMerchant(rb, "戊店").group, ReconRow.GROUP_MISSING);
        check("B 文件账本独有项=乙店 1 笔（文件未覆盖）", rb.ledgerOnly.size(), 1);
        check("B 文件账本独有项为乙店", rb.ledgerOnly.get(0).merchant, "乙店");
        ReconCommit.Result resB = commit(fileB, rb, ReconcileTestKit.decisions(
                ReconcileTestKit.byMerchant(rb, "戊店"), Decision.of(ReconAction.ADD)), ledger, links);
        check("B 文件补记 戊店：新增 1", resB.added, 1);
        check("账本 6 笔/支出 151", ledger.count() + "/" + ledger.expense(), "6/15100");
        check("乙店仍 1 笔、丙店仍 1 笔", ledger.countMerchant("乙店") + "/" + ledger.countMerchant("丙店"), "1/1");
        ReconResult rb2 = ReconEngine.analyze(fileB, ledger.snapshot(), links);
        check("B 文件重跑四组=3/0/0/1", ReconcileTestKit.groups(rb2), "3/0/0/1");
        check("B 文件重跑默认新增 0", commit(fileB, rb2, none(), ledger, links).added, 0);
    }

    // =====================================================================
    // T21 同额不同订单 / 冲突不硬配
    // =====================================================================

    static void t21SameAmountDifferentOrdersAndConflict() {
        section("T21 同额不同订单保留、冲突不硬配");
        // 1) 同店同额同秒但交易单号不同 → 两笔独立订单，不硬配
        ReconcileTestKit.MemLedger l1 = new ReconcileTestKit.MemLedger();
        l1.addRaw(ReconcileTestKit.txn(0, "2026-11-20 12:00:00", 1500, 0, "其他", "己店", "订单1", 2,
                "csv:微信账单", "ORDER-1", "微信"));
        String csv1 = ReconcileTestKit.wechatCsv(
                "2026-11-20 12:00:00,商户消费,己店,商品,支出,¥15.00,零钱,支付成功,ORDER-2,M-2,订单2");
        ReconFile f1 = ReconcileTestKit.parse(csv1, "same-amount-diff-order.csv");
        ReconcileTestKit.MemLinks k1 = new ReconcileTestKit.MemLinks();
        ReconResult r1 = ReconEngine.analyze(f1, l1.snapshot(), k1);
        RowResult rr1 = ReconcileTestKit.bySeq(r1, 1);
        check("交易单号不同 → 不硬配（疑似漏记）", r1.matchedCount + "/" + r1.missingCount, "0/1");
        check("依据不含候选（单号冲突不算候选）", rr1.candidates.size(), 0);
        ReconCommit.Result c1 = commit(f1, r1, ReconcileTestKit.decisions(rr1, Decision.of(ReconAction.ADD)), l1, k1);
        check("补记第二笔订单：新增 1", c1.added, 1);
        check("两笔独立订单都保留", l1.count(), 2);
        check("ORDER-1 / ORDER-2 各 1 笔", l1.countTradeNo("ORDER-1") + "/" + l1.countTradeNo("ORDER-2"), "1/1");

        // 2) 两个独立订单（不同单号）都在账本 → 各匹配各的，只保留 2 笔
        ReconcileTestKit.MemLedger l2 = new ReconcileTestKit.MemLedger();
        l2.addRaw(ReconcileTestKit.txn(0, "2026-11-21 13:00:10", 900, 0, "其他", "庚店", "", 2,
                "csv:微信账单", "G-1", "微信"));
        l2.addRaw(ReconcileTestKit.txn(0, "2026-11-21 13:00:40", 900, 0, "其他", "庚店", "", 2,
                "csv:微信账单", "G-2", "微信"));
        String csv2 = ReconcileTestKit.wechatCsv(
                "2026-11-21 13:00:10,商户消费,庚店,商品,支出,¥9.00,零钱,支付成功,G-1,M-G1,",
                "2026-11-21 13:00:40,商户消费,庚店,商品,支出,¥9.00,零钱,支付成功,G-2,M-G2,");
        ReconFile f2 = ReconcileTestKit.parse(csv2, "two-independent-orders.csv");
        ReconcileTestKit.MemLinks k2 = new ReconcileTestKit.MemLinks();
        ReconResult r2 = ReconEngine.analyze(f2, l2.snapshot(), k2);
        check("两个独立订单：四组=2/0/0/0（不合并）", ReconcileTestKit.groups(r2), "2/0/0/0");
        check("第一单匹配 G-1", ReconcileTestKit.bySeq(r2, 1).ledger.tradeNo, "G-1");
        check("第二单匹配 G-2", ReconcileTestKit.bySeq(r2, 2).ledger.tradeNo, "G-2");
        check("默认提交不新增", commit(f2, r2, none(), l2, k2).added, 0);
        check("账本仍 2 笔", l2.count(), 2);

        // 3) 同秒同额但商户不同 → 待核对（不硬配）
        ReconcileTestKit.MemLedger l3 = new ReconcileTestKit.MemLedger();
        long other = l3.addRaw(ReconcileTestKit.txn(0, "2026-11-16 10:00:00", 600, 0, "餐饮", "示例咖啡", "", 1,
                "", "", ""));
        String csv3 = ReconcileTestKit.wechatCsv(
                "2026-11-16 10:00:00,商户消费,示例便利店,饮料,支出,¥6.00,零钱,支付成功,WX-DEMO-0015,M-15,饮料");
        ReconFile f3 = ReconcileTestKit.parse(csv3, "merchant-conflict.csv");
        ReconcileTestKit.MemLinks k3 = new ReconcileTestKit.MemLinks();
        ReconResult r3 = ReconEngine.analyze(f3, l3.snapshot(), k3);
        RowResult rr3 = ReconcileTestKit.bySeq(r3, 1);
        check("同秒同额商户不同 → 待核对", r3.reviewCount, 1);
        truth("依据含商户不一致", rr3.basis.contains("商户不一致"));
        check("候选=咖啡那 1 条", rr3.candidates.size() + "/" + (rr3.candidates.get(0).id == other ? "1" : "0"), "1/1");
        check("默认提交不新增、不硬配", commit(f3, r3, none(), l3, k3).added, 0);
        check("账本仍 1 笔/支出 6.00", l3.count() + "/" + l3.expense(), "1/600");
        // 用户选择「补记/保留为独立交易」→ 允许用户判断后新增
        ReconCommit.Result c3 = commit(f3, r3, ReconcileTestKit.decisions(rr3, Decision.of(ReconAction.ADD)), l3, k3);
        check("用户确认后补记：新增 1", c3.added, 1);
        check("两笔都保留（咖啡 6 + 便利店 6）", l3.count() + "/" + l3.expense(), "2/1200");

        // 4) 对照：同秒同额同商户+同单号 → 已匹配
        ReconcileTestKit.MemLedger l4 = new ReconcileTestKit.MemLedger();
        l4.addRaw(ReconcileTestKit.txn(0, "2026-11-16 10:00:00", 600, 0, "购物", "示例便利店", "", 2,
                "csv:微信账单", "WX-DEMO-0015", "微信"));
        ReconFile f4 = ReconcileTestKit.parse(csv3, "merchant-match.csv");
        ReconResult r4 = ReconEngine.analyze(f4, l4.snapshot(), new ReconcileTestKit.MemLinks());
        check("同单号 → 已匹配（对照）", ReconcileTestKit.groups(r4), "1/0/0/0");
    }

    // =====================================================================
    // T21 跨平台付款：跨渠道同笔只记一次，证据不足交用户
    // =====================================================================

    static void t21CrossChannel() {
        section("T21 跨平台付款（跨渠道同笔只作候选，人工确认后重导不重复）");
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        long auto = l.addRaw(ReconcileTestKit.txn(0, "2026-11-21 18:00:00", 2300, 0, "餐饮", "丙店", "", 0,
                "微信支付 | 支付成功 ¥23.00 丙店", "", ""));
        String csv = ReconcileTestKit.alipayCsv(
                "2026-11-21 18:00:00,餐饮美食,丙店,abc@example.invalid,晚餐,支出,23.00,余额宝,交易成功,ALI-CROSS-1,A-1,");
        ReconFile f = ReconcileTestKit.parse(csv, "alipay-cross-channel.csv");
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        check("文件来源=支付宝", f.format, "支付宝账单");
        check("文件渠道=alipay", f.channel, "alipay");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult rr = ReconcileTestKit.bySeq(r, 1);
        check("跨渠道同秒同额同商户 → 待核对", ReconcileTestKit.groups(r), "0/0/0/1");
        truth("依据含来源渠道不同", rr.basis.contains("来源渠道不同"));
        truth("依据含微信/支付宝渠道说明", rr.basis.contains("微信") && rr.basis.contains("支付宝"));
        check("候选 1 条（微信自动记账）", rr.candidates.size() + "/" + (rr.candidates.get(0).id == auto ? "1" : "0"), "1/1");
        check("默认不自动落账", commit(f, r, none(), l, k).added, 0);
        check("账本仍 1 笔/支出 23.00", l.count() + "/" + l.expense(), "1/2300");
        check("映射仍 0", k.size(), 0);

        // 用户人工确认关联到已有（微信自动记的那笔）
        ReconCommit.Result res = commit(f, r, ReconcileTestKit.decisions(rr, Decision.link(auto)), l, k);
        check("人工确认关联：关联 1、新增 0", res.linked + "/" + res.added, "1/0");
        check("账本仍只记一次（1 笔 23）", l.count() + "/" + l.expense(), "1/2300");
        check("映射动作=LINK 指向自动记录", k.ofRow(rr) == null ? "null" : (k.ofRow(rr).action + ":" + (k.ofRow(rr).ledgerId == auto)), "2:true");

        // 重导同一文件：新增 0，已匹配
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=1/0/0/0（已匹配）", ReconcileTestKit.groups(r2), "1/0/0/0");
        truth("重导依据含上次已处理", ReconcileTestKit.bySeq(r2, 1).basis.contains("上次已处理"));
        check("重导默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("重导后账本仍 1 笔/支出 23.00", l.count() + "/" + l.expense(), "1/2300");
    }

    // =====================================================================
    // T21 多候选 + 人工确认关联 + 1:1 约束
    // =====================================================================

    static void t21MultipleCandidatesAndManualLink() {
        section("T21 多个候选、人工确认关联、每条账本记录最多分配一条文件行");
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        long c1 = l.addRaw(ReconcileTestKit.txn(0, "2026-11-22 13:58:00", 2000, 0, "餐饮", "辛店", "候选1", 1,
                "", "", ""));
        long c2 = l.addRaw(ReconcileTestKit.txn(0, "2026-11-22 14:00:00", 2000, 0, "餐饮", "辛店", "候选2", 1,
                "", "", ""));
        String csv = ReconcileTestKit.wechatCsv(
                "2026-11-22 13:59:00,商户消费,辛店,午餐,支出,¥20.00,零钱,支付成功,,M-X1,午餐",
                "2026-11-22 13:59:30,商户消费,辛店,午餐,支出,¥20.00,零钱,支付成功,,M-X2,午餐");
        ReconFile f = ReconcileTestKit.parse(csv, "multi-candidate.csv");
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult x1 = ReconcileTestKit.bySeq(r, 1);
        RowResult x2 = ReconcileTestKit.bySeq(r, 2);
        check("两个独立订单（无单号同店同额同分钟）→ 各自待核对", ReconcileTestKit.groups(r), "0/0/0/2");
        check("第一行候选 2 条", x1.candidates.size(), 2);
        check("第二行候选 2 条", x2.candidates.size(), 2);
        truth("依据含 2 条候选", x1.basis.contains("2 条候选"));
        truth("依据含仅候选", x1.basis.contains("仅候选"));
        check("默认不勾选/不新增", commit(f, r, none(), l, k).added, 0);
        check("账本仍 2 笔", l.count(), 2);

        // 先试图把两行都关联到同一条账本记录 → 第二行必须被拒（1:1）
        Map<String, Decision> clash = ReconcileTestKit.decisions(
                x1, Decision.link(c1), x2, Decision.link(c1));
        ReconCommit.Result rc = commit(f, r, clash, l, k);
        check("两行关联同一账本记录：仅成功 1 条", rc.linked, 1);
        check("第二行回到待核对", rc.pending, 1);
        truth("待处理依据含已关联到其他文件行", rc.pendingRows.get(0).detail.contains("已关联到其他文件行"));
        check("账本仍 2 笔/支出 40.00", l.count() + "/" + l.expense(), "2/4000");

        // 重新对账后各自关联到不同记录
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult y1 = ReconcileTestKit.bySeq(r2, 1);
        RowResult y2 = ReconcileTestKit.bySeq(r2, 2);
        check("第一次关联已生效：第一行已匹配", y1.group, ReconRow.GROUP_MATCHED);
        check("第二行仍待核对", y2.group, ReconRow.GROUP_REVIEW);
        Map<String, Decision> d2 = ReconcileTestKit.decisions(y2, Decision.link(c2));
        ReconCommit.Result rd = commit(f, r2, d2, l, k);
        check("第二行关联到另一条记录：关联 1", rd.linked, 1);
        check("账本仍 2 笔（不合并、不新增）", l.count() + "/" + l.expense(), "2/4000");
        check("两条映射分别指向不同账本记录",
                (k.ofRow(y1).ledgerId == c1 && k.ofRow(y2).ledgerId == c2) ? "ok" : "bad", "ok");

        // 重导：两行都匹配，新增 0
        ReconResult r3 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=2/0/0/0", ReconcileTestKit.groups(r3), "2/0/0/0");
        check("重导默认新增 0", commit(f, r3, none(), l, k).added, 0);
        check("账本仍 2 笔/支出 40.00", l.count() + "/" + l.expense(), "2/4000");
    }

    // =====================================================================
    // T21 疑似重复：保留为独立交易
    // =====================================================================

    static void t21KeepIndependent() {
        section("T21 疑似重复「保留为独立交易」：保留两笔、重导不重复");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t20-keep.csv");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c1 = ReconcileTestKit.bySeq(r, 3);
        RowResult c2 = ReconcileTestKit.bySeq(r, 4);
        check("初始第二条丙店=疑似重复", c2.group, ReconRow.GROUP_DUP);
        check("疑似重复默认暂不处理", c2.defaultAction, ReconAction.SKIP);
        Map<String, Decision> d = ReconcileTestKit.decisions(
                c1, Decision.of(ReconAction.ADD), c2, Decision.of(ReconAction.KEEP));
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗：将新增 2 笔（含保留独立交易）", pc.newCount, 2);
        check("确认弹窗：新增支出 46.00", pc.addExpenseCents, 4600L);
        ReconCommit.Result res = commit(f, r, d, l, k);
        check("提交：新增 2（补记 C + 保留第二条）", res.added, 2);
        check("账本 6 笔/支出 132.00", l.count() + "/" + l.expense(), "6/13200");
        check("两笔丙店都保留", l.countMerchant("丙店"), 2);
        check("两笔丙店交易单号都是 DEMO-C", l.countTradeNo("DEMO-C"), 2);

        // 重导：两条丙店都通过各自映射匹配，不重复
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=4/0/0/1", ReconcileTestKit.groups(r2), "4/0/0/1");
        check("重导两条丙店都=已匹配", ReconcileTestKit.bySeq(r2, 3).group + "/" + ReconcileTestKit.bySeq(r2, 4).group, "0/0");
        check("重导默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("重导后账本仍 6 笔/支出 132.00", l.count() + "/" + l.expense(), "6/13200");
    }

    // =====================================================================
    // T21 忽略
    // =====================================================================

    static void t21Ignore() {
        section("T21 忽略疑似重复：不新增不删除、重导不再提示");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t20-ignore.csv");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c2 = ReconcileTestKit.bySeq(r, 4);
        ReconCommit.Result res = commit(f, r, ReconcileTestKit.decisions(c2, Decision.of(ReconAction.IGNORE)), l, k);
        check("忽略：新增 0、跳过 5、忽略 1", res.added + "/" + res.skipped + "/" + res.ignored, "0/5/1");
        check("账本仍 4 笔/支出 86.00（不删不改）", l.count() + "/" + l.expense(), "4/8600");
        check("映射 1 条（IGNORE）", k.ofRow(c2) == null ? "null" : k.ofRow(c2).action + ":" + k.ofRow(c2).ledgerId, "5:0");

        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导四组=3/1/0/1（忽略行归入已处理）", ReconcileTestKit.groups(r2), "3/1/0/1");
        RowResult c2b = ReconcileTestKit.bySeq(r2, 4);
        truth("忽略行依据含上次已忽略", c2b.basis.contains("上次已忽略"));
        check("重导默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("账本仍 4 笔/支出 86.00", l.count() + "/" + l.expense(), "4/8600");
    }

    // =====================================================================
    // T21 自动匹配有误：保留为独立交易（两笔都保留）
    // =====================================================================

    static void t21KeepOnMatched() {
        section("T21 自动匹配有误 → 保留为独立交易（原账本记录不改，两笔都保留）");
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        long manual = l.addRaw(ReconcileTestKit.txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "手工记的", 1,
                "", "", ""));
        String csv = ReconcileTestKit.wechatCsv(
                "2026-11-22 08:00:00,商户消费,壬店,早餐,支出,¥8.00,零钱,支付成功,DEMO-R,M-R,早餐");
        ReconFile f = ReconcileTestKit.parse(csv, "keep-on-matched.csv");
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult rr = ReconcileTestKit.bySeq(r, 1);
        check("预览：同秒同额同商户唯一 → 已匹配", ReconcileTestKit.groups(r), "1/0/0/0");
        check("已匹配行默认暂不处理", rr.defaultAction, ReconAction.SKIP);

        // 已匹配行不能直接「补记」，否则会重复
        ReconCommit.Result blocked = commit(f, r, ReconcileTestKit.decisions(rr, Decision.of(ReconAction.ADD)), l, k);
        check("已匹配行直接补记被拒：新增 0、待处理 1", blocked.added + "/" + blocked.pending, "0/1");
        check("账本仍 1 笔", l.count(), 1);

        // 用户明确选择「保留为独立交易」→ 新增一笔，原记录保留
        PlanCounts pc = ReconEngine.planCounts(r, ReconcileTestKit.decisions(rr, Decision.of(ReconAction.KEEP)));
        check("确认弹窗：保留独立交易=新增 1、支出 8.00", pc.newCount + "/" + pc.addExpenseCents, "1/800");
        ReconCommit.Result res = commit(f, r, ReconcileTestKit.decisions(rr, Decision.of(ReconAction.KEEP)), l, k);
        check("保留为独立交易：新增 1、跳过 0、待处理 0", res.added + "/" + res.skipped + "/" + res.pending, "1/0/0");
        check("账本 2 笔 / 支出 16.00（原记录 + 新记录）", l.count() + "/" + l.expense(), "2/1600");
        check("原手工记录未改", l.get(manual).note + "/" + l.get(manual).cents, "手工记的/800");
        check("新记录交易单号 DEMO-R", l.countTradeNo("DEMO-R"), 1);
        long newId = -1;
        for (Txn t : l.all()) if ("DEMO-R".equals(t.tradeNo)) newId = t.id;
        check("映射 KEEP 指向新记录（不是原手工记录）", k.ofRow(rr) == null ? -2L : (k.ofRow(rr).ledgerId == newId && newId != manual ? 1L : -1L), 1L);
        check("映射动作=KEEP", k.ofRow(rr) == null ? -1 : k.ofRow(rr).action, ReconAction.KEEP);

        // 重导：文件行已通过映射匹配到新记录；原手工记录成为账本独有项，不删除
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重导：已匹配 1、账本独有 1", ReconcileTestKit.groups(r2) + "/" + r2.ledgerOnly.size(), "1/0/0/0/1");
        check("重导账本独有=原手工记录", r2.ledgerOnly.get(0).id, manual);
        check("重导默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("账本仍 2 笔 / 支出 16.00", l.count() + "/" + l.expense(), "2/1600");
    }

    // =====================================================================
    // T21 仅补空白字段：不覆盖人工分类/备注/金额，补全不重复计数
    // =====================================================================

    static void t21EnrichBlankOnly() {
        section("T21 仅补空白字段：只补空、不覆盖人工内容、补全不重复计数");
        // 1) 账本记录缺分类/备注/单号 → 补全
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        long rid = l.addRaw(ReconcileTestKit.txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "", 1,
                "", "", ""));
        String csv = ReconcileTestKit.wechatCsv(
                "2026-11-22 08:00:00,商户消费,壬店,早餐,支出,¥8.00,零钱,支付成功,DEMO-R,M-R,早餐");
        ReconFile f = ReconcileTestKit.parse(csv, "enrich-blank.csv");
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult rr = ReconcileTestKit.bySeq(r, 1);
        check("同秒同额同商户唯一 → 已匹配", ReconcileTestKit.groups(r), "1/0/0/0");
        check("可补空白字段", rr.enrichable, true);
        check("可补字段=分类/备注/交易单号", rr.fillFields.toString(), "[分类, 备注, 交易单号]");
        check("默认动作=暂不处理（补全为可选标记）", rr.defaultAction, ReconAction.SKIP);
        PlanCounts pc = ReconEngine.planCounts(r, ReconcileTestKit.decisions(rr, Decision.of(ReconAction.ENRICH)));
        check("确认弹窗：补全 1、新增 0、跳过 0", pc.enrichCount + "/" + pc.newCount + "/" + pc.skipCount, "1/0/0");
        check("预览不改账本", l.get(rid).note + "|" + l.get(rid).category + "|" + l.get(rid).tradeNo, "|其他|");

        ReconCommit.Result res = commit(f, r, ReconcileTestKit.decisions(rr, Decision.of(ReconAction.ENRICH)), l, k);
        check("提交：补全 1、新增 0", res.enriched + "/" + res.added, "1/0");
        Txn t = l.get(rid);
        check("补了备注", t.note, "早餐");
        check("补了分类", t.category, "餐饮");
        check("补了交易单号", t.tradeNo, "DEMO-R");
        check("金额/时间/方向/商户未变", t.cents + "/" + t.ts + "/" + t.kind + "/" + t.merchant,
                "800/" + ReconcileTestKit.ms("2026-11-22 08:00:00") + "/0/壬店");
        check("未发生覆盖尝试", l.overwriteAttempts, 0);
        check("映射=ENRICH 指向该记录", k.ofRow(rr) == null ? "null" : k.ofRow(rr).action + ":" + (k.ofRow(rr).ledgerId == rid), "3:true");

        // 重跑：补全不重复计数（仍归已匹配，1 笔），不再可补
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重跑四组仍=1/0/0/0（补全不额外计数）", ReconcileTestKit.groups(r2), "1/0/0/0");
        check("重跑可补字段为空", ReconcileTestKit.bySeq(r2, 1).enrichable, false);
        ReconCommit.Result res2 = commit(f, r2, ReconcileTestKit.decisions(
                ReconcileTestKit.bySeq(r2, 1), Decision.of(ReconAction.ENRICH)), l, k);
        check("重跑不再补全（跳过 1）", res2.enriched + "/" + res2.skipped, "0/1");

        // 2) 人工已填分类/备注 → 不覆盖
        ReconcileTestKit.MemLedger l2 = new ReconcileTestKit.MemLedger();
        long tid = l2.addRaw(ReconcileTestKit.txn(0, "2026-11-23 09:00:00", 1200, 0, "购物", "癸店", "人工备注", 1,
                "", "DEMO-K", ""));
        String csv2 = ReconcileTestKit.wechatCsv(
                "2026-11-23 09:00:00,商户消费,癸店,午餐,支出,¥12.00,零钱,支付成功,DEMO-K,M-K,账单备注");
        ReconFile f2 = ReconcileTestKit.parse(csv2, "enrich-no-overwrite.csv");
        ReconcileTestKit.MemLinks k2 = new ReconcileTestKit.MemLinks();
        ReconResult r3 = ReconEngine.analyze(f2, l2.snapshot(), k2);
        RowResult rr3 = ReconcileTestKit.bySeq(r3, 1);
        check("交易单号一致 → 已匹配", ReconcileTestKit.groups(r3), "1/0/0/0");
        check("人工内容齐全 → 不可补", rr3.enrichable, false);
        check("可补字段为空", rr3.fillFields.toString(), "[]");
        ReconCommit.Result res3 = commit(f2, r3, ReconcileTestKit.decisions(rr3, Decision.of(ReconAction.ENRICH)), l2, k2);
        check("无空白可补 → 跳过 1、补全 0", res3.skipped + "/" + res3.enriched, "1/0");
        check("人工备注/分类/金额不变", l2.get(tid).note + "|" + l2.get(tid).category + "|" + l2.get(tid).cents,
                "人工备注|购物|1200");
        check("未发生覆盖尝试", l2.overwriteAttempts, 0);
    }

    // =====================================================================
    // 范围：账期不明 / 非整月 / 账本独有项
    // =====================================================================

    static void t21ScopeAndLedgerOnly() {
        section("范围与账本独有项：范围不明确标注「无法充分比较」；其他平台/现金账不算错误");
        // 没有账期说明行的文件
        String noPeriod = "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n"
                + "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注\n";
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        l.addRaw(ReconcileTestKit.txn(0, "2026-11-10 09:00:00", 1100, 0, "其他", "甲店", "原备注甲", 2,
                "csv:微信账单", "DEMO-A", "微信"));
        long cash = l.addRaw(ReconcileTestKit.txn(0, "2026-11-10 12:00:00", 2000, 0, "餐饮", "现金买菜", "", 1,
                "", "", ""));
        long alipayRow = l.addRaw(ReconcileTestKit.txn(0, "2026-11-10 13:00:00", 3000, 0, "购物", "其他平台店", "", 2,
                "csv:支付宝账单", "", ""));
        long autoRow = l.addRaw(ReconcileTestKit.txn(0, "2026-11-10 14:00:00", 1200, 0, "餐饮", "自动记的店", "", 0,
                "微信支付 | 支付成功 ¥12.00 自动记的店", "", ""));
        ReconFile f = ReconcileTestKit.parse(noPeriod, "no-period.csv");
        check("未注明账期", f.periodExplicit, false);
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), new ReconcileTestKit.MemLinks());
        check("未注明账期 → 无法充分比较", r.comparable, false);
        truth("范围警告含「无法充分比较」与「未注明账期」", r.scopeWarning.contains("无法充分比较") && r.scopeWarning.contains("未注明账期"));
        truth("范围说明按记录范围参考", r.scopeText.contains("记录范围"));
        check("账本独有项 3 笔（现金/其他平台/自动）", r.ledgerOnly.size(), 3);
        boolean hasCash = false, hasOtherPlatform = false, hasAuto = false;
        for (Txn t : r.ledgerOnly) {
            if (t.id == cash) {
                hasCash = true;
                truth("现金账标注为手动/可能是现金", ReconText.ledgerSourceNote(t, r.file.channel).contains("手动记账")
                        && ReconText.ledgerSourceNote(t, r.file.channel).contains("现金"));
            }
            if (t.id == alipayRow) {
                hasOtherPlatform = true;
                truth("其他平台标注为支付宝/其他平台", ReconText.ledgerSourceNote(t, r.file.channel).contains("其他平台"));
            }
            if (t.id == autoRow) {
                hasAuto = true;
                truth("自动记账标注为同来源但文件未列出", ReconText.ledgerSourceNote(t, r.file.channel).contains("同来源但文件未列出"));
            }
        }
        truth("账本独有项含现金/其他平台/自动三类", hasCash && hasOtherPlatform && hasAuto);
        truth("说明：其他平台和现金账不算错误", r.ledgerOnlyNote.contains("不视为错误") && r.ledgerOnlyNote.contains("现金"));
        check("账本独有项不计入文件合计（文件支出仍 11.00）", f.expenseCents, 1100L);
        check("四组仍=1/0/0/0", ReconcileTestKit.groups(r), "1/0/0/0");

        // 非整月账期（11-10 ~ 11-20）→ 无法充分比较
        String partial = ReconcileTestKit.wechatCsv(
                "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注")
                .replace("起始时间：[2026-11-01 00:00:00] 终止时间：[2026-11-30 23:59:59]",
                        "起始时间：[2026-11-10 00:00:00] 终止时间：[2026-11-20 23:59:59]");
        ReconFile f2 = ReconcileTestKit.parse(partial, "partial-period.csv");
        check("部分账期被识别", f2.periodExplicit, true);
        ReconResult r2 = ReconEngine.analyze(f2, l.snapshot(), new ReconcileTestKit.MemLinks());
        check("非整月 → fullMonth=false", r2.fullMonth, false);
        check("非整月 → 无法充分比较", r2.comparable, false);
        truth("范围警告含「不是完整自然月」", r2.scopeWarning.contains("不是完整自然月"));
        check("范围内账本独有项=现金+其他平台+自动 3 笔（均在 11-10~11-20）", r2.ledgerOnly.size(), 3);
        check("范围内账本数=4", r2.scopeLedgerCount, 4);
    }

    // =====================================================================
    // T22 预览后自动入账
    // =====================================================================

    static void t22AutoAddAfterPreview() {
        section("T22 预览后自动入账：提交复核，不重复新增，冲突回到待核对");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t22-auto-add.csv");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c = ReconcileTestKit.bySeq(r, 3);
        check("预览：C=疑似漏记", c.group, ReconRow.GROUP_MISSING);
        Map<String, Decision> d = ReconcileTestKit.decisions(c, Decision.of(ReconAction.ADD));

        // 预览后自动记账入了一笔同秒同额同商户的丙店（无交易单号）
        long auto = l.addRaw(ReconcileTestKit.txn(0, "2026-11-18 19:00:00", 2300, 0, "餐饮", "丙店", "", 0,
                "微信支付 | 支付成功 ¥23.00 丙店", "", ""));
        check("预览后账本 5 笔", l.count(), 5);

        ReconCommit.Result res = commit(f, r, d, l, k);
        check("提交复核：新增 0", res.added, 0);
        check("提交复核：待处理 1", res.pending, 1);
        check("提交复核：跳过 4", res.skipped, 4);
        check("提交复核合计=5", res.total(), 5);
        truth("待处理依据含匹配记录/重新核对", res.pendingRows.get(0).detail.contains("匹配记录")
                && res.pendingRows.get(0).detail.contains("重新核对"));
        check("账本仍 5 笔/支出 109.00（只有自动那笔）", l.count() + "/" + l.expense(), "5/10900");
        check("丙店只有 1 笔", l.countMerchant("丙店"), 1);
        check("未写映射（无虚假成功标记）", k.size(), 0);
        check("新增金额 0", res.addedExpenseCents, 0L);

        // 重新对账：C 与自动入账那笔按同秒同额同商户自动匹配
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c2 = ReconcileTestKit.bySeq(r2, 3);
        check("重跑四组=3/0/1/1", ReconcileTestKit.groups(r2), "3/0/1/1");
        check("C 匹配到自动入账记录", c2.group, ReconRow.GROUP_MATCHED);
        check("C 匹配依据=同秒同额同向同商户", c2.basis.contains("同秒、同额、同向、同商户"), true);
        check("C 匹配的是自动入账那条", c2.ledger == null ? -1L : c2.ledger.id, auto);
        check("重跑默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("账本仍 5 笔/支出 109.00", l.count() + "/" + l.expense(), "5/10900");
    }

    // =====================================================================
    // T22 旧记录被编辑 / 删除
    // =====================================================================

    static void t22EditAndDeleteAfterPreview() {
        section("T22 预览后旧记录被编辑/删除：不覆盖用户修改，冲突回待核对");
        // 1) 被编辑
        ReconcileTestKit.MemLedger l = new ReconcileTestKit.MemLedger();
        long rid = l.addRaw(ReconcileTestKit.txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "", 1,
                "", "", ""));
        String csv = ReconcileTestKit.wechatCsv(
                "2026-11-22 08:00:00,商户消费,壬店,早餐,支出,¥8.00,零钱,支付成功,DEMO-R,M-R,早餐");
        ReconFile f = ReconcileTestKit.parse(csv, "t22-edit.csv");
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult rr = ReconcileTestKit.bySeq(r, 1);
        check("预览：壬店=已匹配且可补", rr.group + "/" + rr.enrichable, "0/true");
        Map<String, Decision> d = ReconcileTestKit.decisions(rr, Decision.of(ReconAction.ENRICH));

        // 预览后用户自己改了备注（人工内容不能被覆盖）
        l.editNote(rid, "我自己改的备注");
        ReconCommit.Result res = commit(f, r, d, l, k);
        check("提交复核：补全 0", res.enriched, 0);
        check("提交复核：待处理 1、失败 0", res.pending + "/" + res.failed, "1/0");
        truth("待处理依据含预览后被修改", res.pendingRows.get(0).detail.contains("预览后被修改"));
        check("用户备注保留", l.get(rid).note, "我自己改的备注");
        check("分类/单号未被越权补写", l.get(rid).category + "|" + l.get(rid).tradeNo, "其他|");
        check("未写映射", k.size(), 0);
        check("未发生覆盖尝试", l.overwriteAttempts, 0);

        // 重新对账后再补全：只补仍为空的分类/单号，保留用户备注
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult rr2 = ReconcileTestKit.bySeq(r2, 1);
        check("重跑仍=已匹配", rr2.group, ReconRow.GROUP_MATCHED);
        check("可补字段=分类/交易单号（备注已有人工内容）", rr2.fillFields.toString(), "[分类, 交易单号]");
        ReconCommit.Result res2 = commit(f, r2, ReconcileTestKit.decisions(rr2, Decision.of(ReconAction.ENRICH)), l, k);
        check("重跑补全 1", res2.enriched, 1);
        check("用户备注仍保留", l.get(rid).note, "我自己改的备注");
        check("空白分类/单号已补", l.get(rid).category + "|" + l.get(rid).tradeNo, "餐饮|DEMO-R");
        check("未发生覆盖尝试", l.overwriteAttempts, 0);

        // 2) 被删除
        ReconcileTestKit.MemLedger l2 = new ReconcileTestKit.MemLedger();
        long rid2 = l2.addRaw(ReconcileTestKit.txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "", 1,
                "", "", ""));
        ReconcileTestKit.MemLinks k2 = new ReconcileTestKit.MemLinks();
        ReconResult r3 = ReconEngine.analyze(f, l2.snapshot(), k2);
        RowResult rr3 = ReconcileTestKit.bySeq(r3, 1);
        l2.delete(rid2);
        ReconCommit.Result res3 = commit(f, r3, ReconcileTestKit.decisions(rr3, Decision.of(ReconAction.ENRICH)), l2, k2);
        check("目标被删除：补全 0、待处理 1", res3.enriched + "/" + res3.pending, "0/1");
        truth("待处理依据含已被删除", res3.pendingRows.get(0).detail.contains("已被删除"));
        check("账本仍 0 笔（不自动补记）", l2.count(), 0);
        check("未写映射", k2.size(), 0);

        // 3) 预览后用户改了金额（已匹配行）→ 提交补全回待核对
        ReconcileTestKit.MemLedger l3 = new ReconcileTestKit.MemLedger();
        long rid3 = l3.addRaw(ReconcileTestKit.txn(0, "2026-11-22 08:00:00", 800, 0, "其他", "壬店", "", 1,
                "", "", ""));
        ReconcileTestKit.MemLinks k3 = new ReconcileTestKit.MemLinks();
        ReconResult r4 = ReconEngine.analyze(f, l3.snapshot(), k3);
        RowResult rr4 = ReconcileTestKit.bySeq(r4, 1);
        l3.editAmount(rid3, 900);
        ReconCommit.Result res4 = commit(f, r4, ReconcileTestKit.decisions(rr4, Decision.of(ReconAction.ENRICH)), l3, k3);
        check("金额被改：补全 0、待处理 1", res4.enriched + "/" + res4.pending, "0/1");
        check("用户改的金额保留（900）", l3.get(rid3).cents, 900L);
        check("未写映射", k3.size(), 0);

        // 4) 预览后候选被编辑 → 用户点关联也要回待核对（不硬配）
        ReconcileTestKit.MemLedger l4 = new ReconcileTestKit.MemLedger();
        long cand1 = l4.addRaw(ReconcileTestKit.txn(0, "2026-11-22 13:59:00", 2000, 0, "餐饮", "辛店", "候选1", 1,
                "", "", ""));
        l4.addRaw(ReconcileTestKit.txn(0, "2026-11-22 14:02:00", 2000, 0, "餐饮", "辛店", "候选2", 1,
                "", "", ""));
        String csv4 = ReconcileTestKit.wechatCsv(
                "2026-11-22 13:59:30,商户消费,辛店,午餐,支出,¥20.00,零钱,支付成功,,M-X1,午餐");
        ReconFile f4 = ReconcileTestKit.parse(csv4, "t22-candidate-edit.csv");
        ReconcileTestKit.MemLinks k4 = new ReconcileTestKit.MemLinks();
        ReconResult r5 = ReconEngine.analyze(f4, l4.snapshot(), k4);
        RowResult rr5 = ReconcileTestKit.bySeq(r5, 1);
        check("多候选 → 待核对", rr5.group, ReconRow.GROUP_REVIEW);
        l4.editNote(cand1, "用户改过候选");
        ReconCommit.Result res5 = commit(f4, r5, ReconcileTestKit.decisions(rr5, Decision.link(cand1)), l4, k4);
        check("候选被编辑：关联 0、待处理 1", res5.linked + "/" + res5.pending, "0/1");
        truth("待处理依据含预览后被修改", res5.pendingRows.get(0).detail.contains("预览后被修改"));
        check("未写映射", k4.size(), 0);
        check("账本仍 2 笔", l4.count(), 2);
    }

    // =====================================================================
    // T22 双击 / 并发提交
    // =====================================================================

    static void t22DoubleSubmit() {
        section("T22 双击/并发提交：只新增一次");
        // 顺序双击
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t22-double.csv");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c = ReconcileTestKit.bySeq(r, 3);
        Map<String, Decision> d = ReconcileTestKit.decisions(c, Decision.of(ReconAction.ADD));
        ReconCommit.Result first = commit(f, r, d, l, k);
        ReconCommit.Result second = commit(f, r, d, l, k);
        check("第一次提交新增 1", first.added, 1);
        check("第二次（同预览同决定）新增 0", second.added, 0);
        check("第二次回到待处理（此前已处理）", second.pending, 1);
        check("账本仍 5 笔/支出 109.00", l.count() + "/" + l.expense(), "5/10900");
        check("映射仍 1 条", k.size(), 1);

        // 并发提交：两个线程同时点提交
        ReconcileTestKit.MemLedger l2 = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k2 = new ReconcileTestKit.MemLinks();
        ReconResult r2 = ReconEngine.analyze(f, l2.snapshot(), k2);
        RowResult c2 = ReconcileTestKit.bySeq(r2, 3);
        final ReconCommit.Request req = request(f, r2, ReconcileTestKit.decisions(c2, Decision.of(ReconAction.ADD)));
        final ReconcileTestKit.MemLedger fl = l2;
        final ReconcileTestKit.MemLinks fk = k2;
        final ReconCommit.Result[] rs = new ReconCommit.Result[2];
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                        rs[idx] = ReconEngine.commit(req, fl, fk);
                    } catch (Throwable ignored) {
                    } finally {
                        done.countDown();
                    }
                }
            });
            t.start();
        }
        start.countDown();
        try {
            done.await();
        } catch (InterruptedException ignored) {
        }
        int totalAdded = (rs[0] == null ? 0 : rs[0].added) + (rs[1] == null ? 0 : rs[1].added);
        int totalPending = (rs[0] == null ? 0 : rs[0].pending) + (rs[1] == null ? 0 : rs[1].pending);
        check("并发提交：合计新增 1", totalAdded, 1);
        check("并发提交：另一次待处理", totalPending, 1);
        check("并发后账本 5 笔/支出 109.00", l2.count() + "/" + l2.expense(), "5/10900");
        check("并发后映射 1 条", k2.size(), 1);
        check("并发后丙店仅 1 笔", l2.countMerchant("丙店"), 1);
    }

    // =====================================================================
    // T22 部分写入失败并仅重试失败项
    // =====================================================================

    static void t22PartialFailureAndRetry() {
        section("T22 部分写入失败：失败数准确、失败可定位、仅重试失败项");
        String csv = ReconcileTestKit.wechatCsv(
                "2026-11-10 09:00:00,商户消费,甲店,甲商品,支出,¥11.00,零钱,支付成功,DEMO-A,M-A,甲备注",
                "2026-11-11 10:00:00,商户消费,乙店,乙商品,支出,¥17.00,零钱,支付成功,DEMO-B,M-B,乙备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注",
                "2026-11-18 19:00:00,商户消费,丙店,丙商品,支出,¥23.00,零钱,支付成功,DEMO-C,M-C,丙备注",
                "2026-11-15 12:30:20,商户消费,丁店,丁商品,支出,¥29.00,零钱,支付成功,,M-D,丁备注",
                "2026-11-19 10:00:00,商户消费,戊店,戊商品,支出,¥42.00,零钱,支付成功,DEMO-E,M-E,戊备注");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        // 模拟写入戊店时底层失败一次
        l.failTradeNo = "DEMO-E";
        l.failTradeNoRemaining = 1;
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(csv, "t22-partial-fail.csv");
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        RowResult c = ReconcileTestKit.bySeq(r, 3);
        RowResult e = ReconcileTestKit.byMerchant(r, "戊店");
        check("预览四组=2/2/1/1", ReconcileTestKit.groups(r), "2/2/1/1");
        check("四组之和=6", r.groupSum(), 6);
        check("戊店=疑似漏记", e.group, ReconRow.GROUP_MISSING);
        check("戊店在第 12 行", e.row.lineNo, 12);
        Map<String, Decision> d = ReconcileTestKit.decisions(
                c, Decision.of(ReconAction.ADD), e, Decision.of(ReconAction.ADD));
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗：新增 2、新增支出 65.00（23+42）", pc.newCount + "/" + pc.addExpenseCents, "2/6500");
        check("确认弹窗：跳过 4", pc.skipCount, 4);

        ReconCommit.Result res = commit(f, r, d, l, k);
        check("首次提交：新增 1（丙店）", res.added, 1);
        check("首次提交：失败 1（戊店）", res.failed, 1);
        check("首次提交：跳过 4", res.skipped, 4);
        check("首次提交：待处理 0", res.pending, 0);
        check("首次提交合计=6", res.total(), 6);
        check("新增支出仅 23.00", res.addedExpenseCents, 2300L);
        check("失败行可定位：第 12 行 戊店", res.failedRows.size() + "/" + res.failedRows.get(0).row.lineNo + "/"
                + res.failedRows.get(0).row.txn.merchant, "1/12/戊店");
        truth("失败明细含「仅重试失败项」提示", res.failedRows.get(0).detail.contains("重试"));
        check("账本 5 笔/支出 109.00（戊店未写入）", l.count() + "/" + l.expense(), "5/10900");
        check("戊店未写入", l.countMerchant("戊店"), 0);
        check("映射仅 1 条（失败的戊店无成功标记）", k.size(), 1);
        int addCallsAfterFirst = l.addCalls;
        check("首次提交共尝试 2 次新增", addCallsAfterFirst, 2);

        // 仅重试失败项
        ReconCommit.Request retryReq = request(f, r, d);
        retryReq.retryRowFps = new HashSet<String>();
        retryReq.retryRowFps.add(res.failedRows.get(0).row.rowFp);
        ReconCommit.Result retry = ReconEngine.commit(retryReq, l, k);
        check("重试：仅处理失败项 1 行", retry.total(), 1);
        check("重试：新增 1", retry.added, 1);
        check("重试：失败 0", retry.failed, 0);
        check("重试：其他项未重复处理（补全/关联/跳过/待处理均为 0）",
                retry.enriched + "/" + retry.linked + "/" + retry.skipped + "/" + retry.pending, "0/0/0/0");
        check("重试只调用了 1 次新增（未重试丙店）", l.addCalls - addCallsAfterFirst, 1);
        check("账本 6 笔/支出 151.00（86+23+42）", l.count() + "/" + l.expense(), "6/15100");
        check("丙店 / 戊店各 1 笔", l.countMerchant("丙店") + "/" + l.countMerchant("戊店"), "1/1");
        check("映射 2 条", k.size(), 2);

        // 累计结果：新增 2、跳过 4、失败 0，合计 6
        res.accumulateRetry(retry);
        check("累计：新增 2、跳过 4、待处理 0、失败 0", res.added + "/" + res.skipped + "/" + res.pending + "/" + res.failed, "2/4/0/0");
        check("累计合计=6", res.total(), 6);
        check("累计新增支出 65.00", res.addedExpenseCents, 6500L);
        check("累计失败明细清空", res.failedRows.size(), 0);

        // 全部处理完重导：新增 0，丙店不再重复
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        check("重跑四组=4/0/1/1", ReconcileTestKit.groups(r2), "4/0/1/1");
        check("重跑默认新增 0", commit(f, r2, none(), l, k).added, 0);
        check("重跑后账本仍 6 笔/支出 151.00", l.count() + "/" + l.expense(), "6/15100");
    }

    // =====================================================================
    // 预览/返回/取消不写账
    // =====================================================================

    static void previewCancelNoWrite() {
        section("预览/返回/取消不写账（取消新增 0）");
        ReconcileTestKit.MemLedger l = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        ReconFile f = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "t23-cancel.csv");
        int before = l.count();
        long expenseBefore = l.expense();
        ReconResult r = ReconEngine.analyze(f, l.snapshot(), k);
        ReconEngine.planCounts(r, ReconcileTestKit.decisions(
                ReconcileTestKit.bySeq(r, 3), Decision.of(ReconAction.ADD)));
        // 用户看预览后点返回/取消：不调用 commit
        check("预览后取消：账本条数不变", l.count(), before);
        check("预览后取消：支出不变", l.expense(), expenseBefore);
        check("预览后取消：映射为空", k.size(), 0);
        check("预览后取消：账本无 recon 记录", countRecon(l), 0);
    }

    static int countRecon(ReconcileTestKit.MemLedger l) {
        int n = 0;
        for (Txn t : l.all()) if (t.raw != null && t.raw.startsWith("recon|")) n++;
        return n;
    }
}
