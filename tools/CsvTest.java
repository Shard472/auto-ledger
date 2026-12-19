import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Txn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** 桌面 JVM 上验证 CSV 导入/导出，不依赖 Android。 */
public class CsvTest {

    static int pass = 0;
    static int fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = (actual == null ? expected == null : actual.equals(expected));
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static String wechatCsv() {
        return "\ufeff微信支付账单明细,,,,,,,,,,,\n"
                + "微信昵称：[测试],,,,,,,,,,,\n"
                + "起始时间：[2026-11-01 00:00:00] 终止时间：[2026-11-30 23:59:59],,,,,,,,,,,\n"
                + ",,,,,,,,,,,\n"
                + "----------------------微信支付账单明细列表--------------------,,,,,,,,,,,\n"
                + "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n"
                + "2026-11-03 12:30:15,商户消费,星砂咖啡,生椰拿铁,支出,¥19.90,零钱,支付成功,1001,2001,\n"
                + "2026-11-04 08:05:00,商户消费,云帆打车,快车,支出,¥23.50,零钱,支付成功,1002,2002,\n"
                + "2026-11-05 20:00:00,转账,甲某,转账,收入,¥200.00,零钱,已收钱,1003,2003,\n"
                + "2026-11-06 09:00:00,商户消费,某餐厅,午餐,支出,¥58.00,零钱,已全额退款,1004,2004,\n"
                + "2026-11-07 10:00:00,商户消费,某超市,日用品,支出,¥88.80,零钱,支付成功,1005,2005,\n";
    }

    static byte[] alipayCsvGbk() {
        String s = "支付宝账单明细\n"
                + "交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注\n"
                + "2026-11-08 19:20:00,餐饮美食,星砂火锅,hl@example.invalid,火锅,支出,366.00,余额宝,交易成功,3001,4001,\n"
                + "2026-11-09 07:45:30,交通出行,地铁,metro@example.invalid,地铁票,支出,6.00,花呗,交易成功,3002,4002,\n"
                + "2026-11-10 12:00:00,转账,乙某,lisi@example.invalid,转账,收入,500.00,余额,交易成功,3003,4003,\n"
                + "2026-11-11 12:00:00,日用百货,某商店,x@example.invalid,鞋子,不计收支,120.00,余额,交易成功,3004,4004,\n";
        return s.getBytes(Charset.forName("GBK"));
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 微信账单导入");
        Csv.Parsed w = Csv.parse(new ByteArrayInputStream(wechatCsv().getBytes(Charset.forName("UTF-8"))));
        check("格式识别", w.format, "微信账单");
        check("无错误", w.error, "");
        check("有效条数(排除退款)", w.items.size(), 4);
        check("跳过行数", w.skippedRows, 1);
        Txn t0 = w.items.get(0);
        check("金额", t0.cents, 1990L);
        check("分类=餐饮", t0.category, "餐饮");
        check("商户", t0.merchant, "星砂咖啡");
        check("方向", t0.kind, 0);
        check("时间", t0.ts > 0, true);
        check("来源=导入", t0.source, 2);
        check("微信交易单号", t0.tradeNo, "1001");
        Txn t2 = w.items.get(2);
        check("收入方向", t2.kind, 1);
        check("收入分类=转账", t2.category, "转账");

        System.out.println("\n== 支付宝账单导入（GBK 编码）");
        Csv.Parsed a = Csv.parse(new ByteArrayInputStream(alipayCsvGbk()));
        check("格式识别", a.format, "支付宝账单");
        check("有效条数(排除不计收支)", a.items.size(), 3);
        check("火锅=餐饮", a.items.get(0).category, "餐饮");
        check("火锅金额", a.items.get(0).cents, 36600L);
        check("地铁=交通", a.items.get(1).category, "交通");
        check("地铁金额", a.items.get(1).cents, 600L);
        check("转账=收入", a.items.get(2).kind, 1);
        check("支付宝交易订单号", a.items.get(0).tradeNo, "3001");

        System.out.println("\n== 部分退款：两条都要留下，净额才对");
        String partial = "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n"
                + "2026-09-07 11:54:11,商户消费,示例饭店,餐费,支出,¥100.00,零钱,已退款(¥80.00),9001,9001,\n"
                + "2026-09-07 12:17:02,退款,示例饭店,餐费退款,收入,¥80.00,零钱,已退款¥80.00,9002,9002,\n"
                + "2026-09-30 18:06:33,商户消费,哈哈碳都,聚餐,支出,¥40.00,零钱,已全额退款,9003,9003,\n";
        Csv.Parsed pr = Csv.parse(new ByteArrayInputStream(partial.getBytes(Charset.forName("UTF-8"))));
        check("部分退款保留两条", pr.items.size(), 2);
        long pe = 0;
        long pi = 0;
        for (Txn t : pr.items) {
            if (t.kind == 0) pe += t.cents;
            else pi += t.cents;
        }
        check("部分退款净支出 20.00", pe - pi, 2000L);
        check("全额退款仍丢弃", pr.skippedRows, 1);

        System.out.println("\n== 导出 → 再导入 往返");
        List<Txn> src = new ArrayList<Txn>();
        for (Txn t : w.items) src.add(t);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Csv.export(src, bos);
        String out = new String(bos.toByteArray(), Charset.forName("UTF-8"));
        check("导出含表头", out.contains("日期,时间,类型,分类,商户,备注,金额(元),来源,时间戳(ms)"), true);
        check("导出数据行数", dataRows(out), 4);
        Csv.Parsed back = Csv.parse(new ByteArrayInputStream(bos.toByteArray()));
        check("回读条数", back.items.size(), 4);
        check("回读金额一致", back.items.get(0).cents, src.get(0).cents);
        check("回读时间一致(日期+时间两列)", back.items.get(0).ts, src.get(0).ts);
        // 导出的毫秒时间戳必须原样回来，否则导回本应用会因秒级截断变成两笔
        long oldTs = src.get(0).ts;
        src.get(0).ts = 1700000000123L;
        ByteArrayOutputStream bos2 = new ByteArrayOutputStream();
        Csv.export(src, bos2);
        Csv.Parsed back2 = Csv.parse(new ByteArrayInputStream(bos2.toByteArray()));
        check("毫秒时间戳往返一致", back2.items.get(0).ts, 1700000000123L);
        src.get(0).ts = oldTs;

        System.out.println("\n== 异常输入");
        Csv.Parsed bad = Csv.parse(new ByteArrayInputStream("hello,world\n1,2\n".getBytes(Charset.forName("UTF-8"))));
        check("无表头报错", bad.error.isEmpty(), false);
        check("无有效记录", bad.items.size(), 0);

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    /** 非空行数，再减去表头 */
    static int dataRows(String s) {
        int n = 0;
        for (String line : s.split("\n")) {
            if (!line.trim().isEmpty()) n++;
        }
        return n - 1;
    }
}
