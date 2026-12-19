import com.dsh.autoledger.Txn;
import com.dsh.autoledger.recon.ReconFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.util.List;

/**
 * 为设备/模拟器复现 A09 的 T19–T23，把测试里的虚构账本导出成 SQLite 种子 SQL。
 * 与 ReconcileTestKit 的账本定义同源（避免与引擎测试漂移）；全部虚构数据。
 *
 * 用法（在 auto-ledger-v4 目录下）：
 *   java -cp <test-classes> ReconcileSeedDump [fixturesDir] [outDir]
 * 默认输出到 ../ui-review-v4/recon/seed/seed-*.sql。
 */
public class ReconcileSeedDump {

    static String fixtures = "..\\ui-review-v4\\recon\\fixtures";
    static String outDir = "..\\ui-review-v4\\recon\\seed";

    public static void main(String[] args) throws Exception {
        if (args.length > 0) fixtures = args[0];
        if (args.length > 1) outDir = args[1];
        new File(outDir).mkdirs();
        dump("seed-t20.sql", "T20 固定样例账本：甲店 11(原备注甲) / 乙店 17(原备注乙) / 丁店 29×2(无单号，同一分钟)，支出合计 86.00",
                ReconcileTestKit.t20Ledger());
        dump("seed-t19-wechat.sql", "T19 微信样例账本（9 笔，虚构）：4 可匹配（2 自动待补全） + 2 候选 + 现金/其他平台/自动各 1",
                ReconcileTestKit.t19WechatLedger());
        dump("seed-t19-alipay.sql", "T19 支付宝样例账本（7 笔，虚构）：3 可匹配（2 待补全） + 微信跨渠道候选 1 + 现金/其他平台/自动各 1",
                ReconcileTestKit.t19AlipayLedger());
        dump("seed-t21-cross.sql", "T21 跨平台付款：1 笔微信渠道自动记账（丙店 23.00，2026-11-21 18:00:00，无单号）",
                ReconcileTestKit.t21CrossLedger());
        dump("seed-t21-multi.sql", "T21 多候选：辛店 20.00 两笔（13:58:00 候选1 / 14:00:00 候选2，手动，无单号）",
                ReconcileTestKit.t21MultiLedger());
        dump("seed-t21-enrich.sql", "T21 仅补空白字段：壬店 8.00（分类=其他，备注空，无单号，手动，2026-11-22 08:00:00）",
                ReconcileTestKit.t21EnrichLedger());
        dump("seed-t21-same-amount.sql", "T21 同额不同订单：己店 15.00 订单 ORDER-1（2026-11-20 12:00:00；文件里是 ORDER-2）",
                ReconcileTestKit.t21SameAmountLedger());

        // T23：1000 行文件的账本（800 可匹配 + 100 账本独有）
        ReconFile f23 = ReconcileTestKit.parseFile(fixtures + "\\t23-1000-demo.csv", "t23-1000-demo.csv");
        dump("seed-t23.sql", "T23 1000 行样例账本（900 笔，虚构）：前 800 行可匹配 + 100 笔账本独有（70.10..80.00，手动/其他平台/自动）",
                ReconcileTestKit.t23Ledger(f23));

        // 设备复现 T22 的辅助 SQL
        write("t22-insert-auto.sql",
                "-- T22 预览后自动入账：在「预览打开、尚未提交」时执行本文件，再提交把 丙店 23 设为「补记」\n"
                        + "-- 预期：提交复核发现新匹配记录 → 新增 0、待处理 1，丙店仍只有 1 笔；随后重新对账可见已匹配。\n"
                        + "INSERT INTO txn(ts,cents,kind,category,merchant,note,source,raw,src_cat,trade_no,fp) VALUES("
                        + ReconcileTestKit.ms("2026-11-18 19:00:00") + ",2300,0,'餐饮','丙店','',0,"
                        + "'微信支付 | 支付成功 ¥23.00 丙店','','','seed|t22-auto|1');\n");
        write("t22-edit-enrich.sql",
                "-- T22 预览后旧记录被编辑：先 seed-t21-enrich.sql，打开 t21-enrich-demo.csv 预览（壬店 已匹配且可补），\n"
                        + "-- 在提交前执行本文件改备注，再提交「仅补空白字段」。预期：补全 0、待处理 1，用户备注保留、不被覆盖。\n"
                        + "UPDATE txn SET note='用户改过的备注' WHERE merchant='壬店' AND source=1 AND cents=800;\n");
        write("t22-delete-enrich.sql",
                "-- T22 预览后旧记录被删除：先 seed-t21-enrich.sql，打开 t21-enrich-demo.csv 预览，提交前执行本文件删除该记录，\n"
                        + "-- 再提交「仅补空白字段」。预期：补全 0、待处理 1，账本不自动补记、不写映射。\n"
                        + "DELETE FROM txn WHERE merchant='壬店' AND source=1 AND cents=800;\n");
        write("reset-demo-data.sql",
                "-- 仅清理本目录 seed-*.sql 写入的虚构演示行与对账映射；不影响真实账本。\n"
                        + "-- 账本（ledger.db）：\n"
                        + "DELETE FROM txn WHERE fp LIKE 'seed|%';\n"
                        + "-- 对账映射在独立库 recon.db：\n"
                        + "-- DELETE FROM recon_link;\n");
        System.out.println("seed SQL written to: " + new File(outDir).getAbsolutePath());
    }

    static void dump(String name, String desc, ReconcileTestKit.MemLedger l) throws Exception {
        List<Txn> all = l.all();
        StringBuilder sb = new StringBuilder();
        sb.append("-- ").append(desc).append('\n');
        sb.append("-- 虚构演示数据；仅用于本机账本复现 A09 测试。写入后可用 reset-demo-data.sql 清理。\n");
        sb.append("-- 可选：先清掉上次演示种子行（不影响真实账本）：DELETE FROM txn WHERE fp LIKE 'seed|%';\n");
        sb.append("BEGIN TRANSACTION;\n");
        int i = 0;
        for (Txn t : all) {
            i++;
            sb.append("INSERT INTO txn(ts,cents,kind,category,merchant,note,source,raw,src_cat,trade_no,fp) VALUES(")
                    .append(t.ts).append(',').append(t.cents).append(',').append(t.kind).append(',')
                    .append(q(t.category)).append(',').append(q(t.merchant)).append(',').append(q(t.note)).append(',')
                    .append(t.source).append(',').append(q(t.raw)).append(',').append(q(t.srcCat)).append(',')
                    .append(q(t.tradeNo)).append(',').append(q("seed|" + name.replace(".sql", "") + "|" + i)).append(");\n");
        }
        sb.append("COMMIT;\n");
        write(name, sb.toString());
    }

    static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "''")) + "'";
    }

    static void write(String name, String content) throws Exception {
        File f = new File(outDir, name);
        OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
        try {
            w.write(content);
        } finally {
            w.close();
        }
        System.out.println("  " + f.getName() + " (" + f.length() + " bytes)");
    }
}
