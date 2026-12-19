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

import java.util.HashMap;
import java.util.Map;

/**
 * T23：1000 行虚构微信文件的桌面引擎性能与行为验证（预览、四组筛选、取消、确认、重跑）。
 * 无设备：这里只测桌面 JVM 引擎耗时；界面响应与设备耗时由 Root 在模拟器/真机实测。
 * 全部数据虚构，文件由 tools/make_recon_1000.py 生成。
 */
public class ReconcilePerfTest {

    static void check(String n, Object a, Object e) {
        ReconcileTestKit.check(n, a, e);
    }

    static void truth(String n, boolean c) {
        ReconcileTestKit.truth(n, c);
    }

    static void section(String t) {
        ReconcileTestKit.section(t);
    }

    static double msOf(long ns) {
        return Math.round(ns / 10000.0) / 100.0;
    }

    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "..\\ui-review-v4\\recon\\fixtures\\t23-1000-demo.csv";
        section("T23 1000 行虚构文件：预览 / 筛选 / 取消 / 确认 / 重跑（桌面 JVM 引擎）");
        String env = "java=" + System.getProperty("java.version") + " os=" + System.getProperty("os.name")
                + " arch=" + System.getProperty("os.arch") + " cpus=" + Runtime.getRuntime().availableProcessors();
        System.out.println("环境: " + env);

        ReconFile f = ReconcileTestKit.parseFile(path, "t23-1000-demo.csv");
        check("解析无错误", f.error, "");
        check("来源=微信账单", f.format, "微信账单");
        check("账期=2026-11-01 至 2026-11-30", f.periodExplicit + "/" + f.periodText, "true/2026-11-01 至 2026-11-30");
        check("文件行数=1000（有效 1000 / 排除 0 / 待核对 0）",
                f.totalRows + "/" + f.validCount + "/" + f.excludedCount + "/" + f.uncertainCount, "1000/1000/0/0");
        long fileExpense = f.expenseCents;
        truth("文件支出合计为正且等于逐行之和", fileExpense > 0 && fileExpense == sumExpense(f));

        ReconcileTestKit.MemLedger l = ReconcileTestKit.t23Ledger(f);
        ReconcileTestKit.MemLinks k = new ReconcileTestKit.MemLinks();
        check("账本=900 笔（800 可匹配 + 100 独有）", l.count(), 900);
        long ledgerBefore = l.expense();

        // 预热后测 3 次预览分析，取最小/平均
        ReconEngine.analyze(f, l.snapshot(), k);
        long best = Long.MAX_VALUE;
        long sum = 0;
        ReconResult r = null;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            r = ReconEngine.analyze(f, l.snapshot(), k);
            long dt = System.nanoTime() - t0;
            if (dt < best) best = dt;
            sum += dt;
        }
        double analyzeMs = msOf(best);
        double analyzeAvgMs = msOf(sum / 3);
        check("四组=800/200/0/0", ReconcileTestKit.groups(r), "800/200/0/0");
        check("四组之和=1000", r.groupSum() + "/" + r.validCount(), "1000/1000");
        check("账本独有项=100", r.ledgerOnly.size(), 100);
        check("范围内账本=900", r.scopeLedgerCount, 900);
        check("范围可比较（整月、无缺日期、无越界）", r.comparable, true);
        check("无范围警告", r.scopeWarning, "");
        check("匹配到的都是交易单号一致（前 800 行）", r.matchedCount, 800);
        boolean missOk = true;
        for (RowResult rr : r.rows) {
            if (rr.group == ReconRow.GROUP_MISSING) {
                if (rr.row.txn.merchant == null || !rr.row.txn.merchant.startsWith("示例漏记商户")) missOk = false;
            }
            if (rr.row.txn.cents % 100 != 50 && rr.group == ReconRow.GROUP_MISSING) missOk = false;
        }
        truth("200 笔疑似漏记均为账本没有的 x.50 金额", missOk);
        check("账本独有项金额均 >= 70.00（与文件不重叠）", minCents(r.ledgerOnly) >= 7000L, true);
        check("预览不写账本", l.count() + "/" + l.expense(), "900/" + ledgerBefore);

        // 筛选：按四组、按关键词（模拟界面筛选/搜索；只读遍历）
        long f0 = System.nanoTime();
        int cMatched = 0, cMissing = 0, cDup = 0, cReview = 0;
        int keyword = 0;
        for (RowResult rr : r.rows) {
            if (rr.group == ReconRow.GROUP_MATCHED) cMatched++;
            else if (rr.group == ReconRow.GROUP_MISSING) cMissing++;
            else if (rr.group == ReconRow.GROUP_DUP) cDup++;
            else cReview++;
            if (rr.row.txn.merchant.startsWith("示例漏记商户")) keyword++;
        }
        long filterNs = System.nanoTime() - f0;
        check("筛选：已匹配 800 / 疑似漏记 200 / 疑似重复 0 / 待核对 0",
                cMatched + "/" + cMissing + "/" + cDup + "/" + cReview, "800/200/0/0");
        check("关键词筛选「示例漏记商户」=200", keyword, 200);

        // 取消：只做预览不提交 → 账本不变、无新增
        check("取消预览：账本仍 900 笔", l.count(), 900);
        check("取消预览：账本支出不变", l.expense(), ledgerBefore);
        check("取消预览：映射为空", k.size(), 0);

        // 二次确认计数：只补记 200 笔疑似漏记
        Map<String, Decision> d = new HashMap<String, Decision>();
        long expectAdd = 0;
        for (RowResult rr : r.rows) {
            if (rr.group == ReconRow.GROUP_MISSING) {
                d.put(rr.row.rowFp, Decision.of(ReconAction.ADD));
                expectAdd += rr.row.txn.cents;
            }
        }
        PlanCounts pc = ReconEngine.planCounts(r, d);
        check("确认弹窗：新增 200、跳过 800", pc.newCount + "/" + pc.skipCount, "200/800");
        check("确认弹窗：新增支出=200 行之和", pc.addExpenseCents, expectAdd);
        check("确认弹窗：新增收入 0", pc.addIncomeCents, 0L);
        check("确认弹窗不写账本", l.count(), 900);

        // 确认提交（新增 200 笔）
        long c0 = System.nanoTime();
        ReconCommit.Request req = new ReconCommit.Request();
        req.file = f;
        req.preview = r;
        req.decisions = d;
        ReconCommit.Result res = ReconEngine.commit(req, l, k);
        long commitNs = System.nanoTime() - c0;
        check("提交：新增 200 / 跳过 800 / 待处理 0 / 失败 0",
                res.added + "/" + res.skipped + "/" + res.pending + "/" + res.failed, "200/800/0/0");
        check("提交合计=1000", res.total(), 1000);
        check("提交新增支出=200 行之和", res.addedExpenseCents, expectAdd);
        check("提交后账本=1100 笔", l.count(), 1100);
        check("提交后账本支出=原支出+新增", l.expense(), ledgerBefore + expectAdd);
        check("映射=200 条", k.size(), 200);
        check("新增的疑似漏记商户=200 笔", countMerchantPrefix(l, "示例漏记商户"), 200);

        // 重跑：全部已匹配，新增 0
        long r0 = System.nanoTime();
        ReconResult r2 = ReconEngine.analyze(f, l.snapshot(), k);
        long rerunNs = System.nanoTime() - r0;
        check("重跑四组=1000/0/0/0", ReconcileTestKit.groups(r2), "1000/0/0/0");
        check("重跑账本独有项=100", r2.ledgerOnly.size(), 100);
        ReconCommit.Request req2 = new ReconCommit.Request();
        req2.file = f;
        req2.preview = r2;
        req2.decisions = new HashMap<String, Decision>();
        long c20 = System.nanoTime();
        ReconCommit.Result res2 = ReconEngine.commit(req2, l, k);
        long commit2Ns = System.nanoTime() - c20;
        check("重跑默认提交新增 0、跳过 1000", res2.added + "/" + res2.skipped, "0/1000");
        check("重跑后账本仍 1100 笔", l.count(), 1100);
        check("重跑后账本支出不变", l.expense(), ledgerBefore + expectAdd);

        System.out.println("实测（桌面 JVM 引擎，非设备）:");
        System.out.println("  文件行数=1000，账本=900→1100，新增=200，跳过=800，重跑新增=0");
        System.out.println("  预览分析(analyze) 最快=" + analyzeMs + " ms，平均=" + analyzeAvgMs + " ms（3 次，含快照复制）");
        System.out.println("  四组+关键词筛选遍历=" + msOf(filterNs) + " ms");
        System.out.println("  确认提交(commit，含复核+200 次写入+映射)=" + msOf(commitNs) + " ms");
        System.out.println("  重跑分析=" + msOf(rerunNs) + " ms；重跑空提交(复核 1000 行)=" + msOf(commit2Ns) + " ms");
        System.out.println("  环境: " + env);
        System.out.println("  设备实测（冷启动、点击响应、滚动/筛选 UI）未验证：本机无模拟器，由 Root 在设备补测。");
        ReconcileTestKit.summary("ReconcilePerfTest");
    }

    static long sumExpense(ReconFile f) {
        long s = 0;
        for (ReconRow r : f.valid) if (r.txn.kind == 0) s += r.txn.cents;
        return s;
    }

    static long minCents(java.util.List<Txn> list) {
        long m = Long.MAX_VALUE;
        for (Txn t : list) if (t.cents < m) m = t.cents;
        return m == Long.MAX_VALUE ? 0 : m;
    }

    static int countMerchantPrefix(ReconcileTestKit.MemLedger l, String prefix) {
        int n = 0;
        for (Txn t : l.all()) if (t.merchant != null && t.merchant.startsWith(prefix)) n++;
        return n;
    }
}
