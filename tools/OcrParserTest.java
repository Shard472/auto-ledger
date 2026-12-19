import com.dsh.autoledger.OcrParser;
import com.dsh.autoledger.Rules;

import java.util.Calendar;

/** 截图 OCR 文本解析的单测（纯 Java）。 */
public class OcrParserTest {

    static int pass = 0;
    static int fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static long daysAgoAt(int daysAgo, int hh, int mm) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hh);
        c.set(Calendar.MINUTE, mm);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_MONTH, -daysAgo);
        return c.getTimeInMillis();
    }

    static long makeTime(int y, int mo, int d, int hh, int mm) {
        Calendar c = Calendar.getInstance();
        c.set(y, mo - 1, d, hh, mm, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    public static void main(String[] args) {
        System.out.println("== 微信/支付宝支付成功页");
        String page = "支付成功\n¥199.00\n收款方\n测试旗舰店\n支付方式\n零钱\n交易时间\n2026-12-14 15:30:22\n完成";
        OcrParser.Hit h = OcrParser.parse(page);
        check("金额", h.cents, 19900L);
        check("方向=支出", h.kind, 0);
        check("商户", h.merchant, "测试旗舰店");
        check("分类=购物", h.category, "购物");
        check("时间不为空", h.ts > 0, true);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        check("时间值", f.format(new java.util.Date(h.ts)), "2026-12-14 15:30:22");

        System.out.println("\n== 标签和值在同一行");
        OcrParser.Hit h2 = OcrParser.parse("支付成功\n付款金额 ¥42.00\n收款方：星砂火锅\n支付时间 2026-12-14 19:20");
        check("金额", h2.cents, 4200L);
        check("商户", h2.merchant, "星砂火锅");
        check("分类=餐饮", h2.category, "餐饮");

        System.out.println("\n== 退款截图 → 收入");
        OcrParser.Hit h3 = OcrParser.parse("退款成功\n¥100.00\n收款方\n测试旗舰店\n到账时间\n2026-12-15 09:00:00");
        check("金额", h3.cents, 10000L);
        check("方向=收入", h3.kind, 1);

        System.out.println("\n== 退款按钮文字不能把支出翻成收入（复查报告）");
        String base = "星砂店\n-17.23\n支付成功\n交易时间 2026年12月03日 11:35:01";
        OcrParser.Hit b = OcrParser.parse(base);
        check("基础金额", b.cents, 1723L);
        check("基础方向=支出", b.kind, 0);
        check("基础无方向冲突", b.kindUncertain, false);
        String[] btns = {"申请退款", "查看退款详情", "对订单有疑惑", "支付方式 余额", "收款方 星砂店"};
        for (int i = 0; i < btns.length; i++) {
            OcrParser.Hit x = OcrParser.parse(base + "\n" + btns[i]);
            check("「" + btns[i] + "」仍为支出", x.kind, 0);
        }

        System.out.println("\n== 明确的退款到账仍为收入，符号冲突要标出");
        OcrParser.Hit r1 = OcrParser.parse("退款成功\n+17.23\n收款方\n测试旗舰店");
        check("退款成功+正号→收入", r1.kind, 1);
        check("退款成功+正号不冲突", r1.kindUncertain, false);
        OcrParser.Hit r2 = OcrParser.parse("退款成功\n-17.23");
        check("退款成功+负号：仍按退款收入", r2.kind, 1);
        check("退款成功+负号：标方向冲突", r2.kindUncertain, true);
        OcrParser.Hit r3 = OcrParser.parse("支付成功\n+17.23");
        check("支付成功+正号：按符号判收入", r3.kind, 1);
        check("支付成功+正号：标方向冲突", r3.kindUncertain, true);

        System.out.println("\n== 只有金额、没有商户和时间");
        OcrParser.Hit h4 = OcrParser.parse("支付成功\n¥9.90");
        check("金额", h4.cents, 990L);
        check("商户为空", h4.merchant, "");
        check("时间为空", h4.ts, 0L);

        System.out.println("\n== 余额不能被当成交易金额");
        OcrParser.Hit h5 = OcrParser.parse("支付成功\n付款金额 17.23元\n余额 ¥826.51\n收款方\n某超市");
        check("金额取交易额", h5.cents, 1723L);
        check("商户", h5.merchant, "某超市");

        System.out.println("\n== 空文本");
        OcrParser.Hit h6 = OcrParser.parse("   ");
        check("金额为 0", h6.cents, 0L);

        System.out.println("\n== 账单列表截图（一图多笔，按坐标配对）");
        // 复刻真实截图里 ML Kit 的输出：先出左列的名称和日期，金额块排在最后
        java.util.List<OcrParser.Line> ls = new java.util.ArrayList<OcrParser.Line>();
        ls.add(new OcrParser.Line("11:00", 0, 40, 100));
        ls.add(new OcrParser.Line("账单", 120, 160, 450));
        ls.add(new OcrParser.Line("2026年12月", 300, 340, 60));
        ls.add(new OcrParser.Line("支出¥97.80 收入¥33.00", 300, 340, 600));
        String[] names = {"示例汉堡店", "扫二维码付款-给示例甲", "转账-转给示例乙", "二维码收款-来自示例丙",
                "示例奶茶店", "扫二维码付款-给示例丁", "星砂助学", "星云超市"};
        int[] amts = {-1800, -260, -600, 3300, -200, -6600, -20, -300};
        String[] dates = {"12月13日 17:39", "12月12日 14:16", "12月12日 12:55", "12月12日 12:55",
                "12月12日 12:27", "12月12日 12:21", "12月11日 18:19", "12月10日 19:00"};
        int y = 420;
        for (int i = 0; i < names.length; i++) {
            ls.add(new OcrParser.Line(names[i], y, y + 40, 60));
            ls.add(new OcrParser.Line(dates[i], y + 45, y + 85, 60));
            y += 120;
        }
        for (int i = 0; i < amts.length; i++) {
            int ay = 420 + i * 120;
            String s = (amts[i] > 0 ? "+" : "-") + String.format("%.2f", Math.abs(amts[i]) / 100.0);
            ls.add(new OcrParser.Line(s, ay, ay + 40, 800));
        }
        OcrParser.Bill bill = OcrParser.parseBill(ls);
        check("识别为账单列表", bill.billLike, true);
        check("笔数", bill.items.size(), 8);
        check("第1笔商户", bill.items.get(0).merchant, "示例汉堡店");
        check("第1笔金额", bill.items.get(0).cents, 1800L);
        check("第1笔方向", bill.items.get(0).kind, 0);
        check("第4笔是收入", bill.items.get(3).kind, 1);
        check("第4笔金额", bill.items.get(3).cents, 3300L);
        check("第4笔商户", bill.items.get(3).merchant, "二维码收款-来自示例丙");
        check("汇总行没被当成交易", bill.items.size() == 8, true);
        java.text.SimpleDateFormat bf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm");
        check("时间带年份", bf.format(new java.util.Date(bill.items.get(0).ts)), "2026-12-13 17:39");
        check("第2笔时间", bf.format(new java.util.Date(bill.items.get(1).ts)), "2026-12-12 14:16");
        check("示例奶茶店=餐饮", bill.items.get(4).category, "餐饮");
        check("星云超市=购物", bill.items.get(7).category, "购物");

        System.out.println("\n== 支付宝账单列表：今天/昨天 + 分类行 + 状态行（编造数据）");
        java.util.List<OcrParser.Line> al = new java.util.ArrayList<OcrParser.Line>();
        al.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        al.add(new OcrParser.Line("支出 123.45 收入 0.00 省1.23 >", 160, 200, 60));
        al.add(new OcrParser.Line("全部", 210, 250, 60));
        al.add(new OcrParser.Line("支出", 210, 250, 200));
        al.add(new OcrParser.Line("收入", 210, 250, 300));
        al.add(new OcrParser.Line("筛选", 210, 250, 400));
        al.add(new OcrParser.Line("搜索交易记录", 260, 300, 60));
        al.add(new OcrParser.Line("示例甲店", 320, 360, 60));
        al.add(new OcrParser.Line("-12.34", 320, 360, 800));
        al.add(new OcrParser.Line("日用百货", 370, 410, 60));
        al.add(new OcrParser.Line("今天 09:07", 420, 460, 60));
        al.add(new OcrParser.Line("示例乙店", 500, 540, 60));
        al.add(new OcrParser.Line("-23.45", 500, 540, 800));
        al.add(new OcrParser.Line("餐饮美食", 550, 590, 60));
        al.add(new OcrParser.Line("昨天 20:15", 600, 640, 60));
        al.add(new OcrParser.Line("示例丙店", 680, 720, 60));
        al.add(new OcrParser.Line("-34.56", 680, 720, 800));
        al.add(new OcrParser.Line("文化休闲", 730, 770, 60));
        al.add(new OcrParser.Line("等待确认收货", 730, 770, 750));
        al.add(new OcrParser.Line("昨天 18:42", 780, 820, 60));
        OcrParser.Bill alipay = OcrParser.parseBill(al);
        check("支付宝列表识别", alipay.billLike, true);
        check("支付宝列表笔数", alipay.items.size(), 3);
        check("支付宝第1笔商户", alipay.items.get(0).merchant, "示例甲店");
        check("支付宝第1笔金额", alipay.items.get(0).cents, 1234L);
        check("支付宝第1笔方向", alipay.items.get(0).kind, 0);
        check("今天时间", alipay.items.get(0).ts, daysAgoAt(0, 9, 7));
        check("支付宝第2笔商户", alipay.items.get(1).merchant, "示例乙店");
        check("支付宝第2笔金额", alipay.items.get(1).cents, 2345L);
        check("昨天时间", alipay.items.get(1).ts, daysAgoAt(1, 20, 15));
        check("支付宝第3笔商户", alipay.items.get(2).merchant, "示例丙店");
        check("支付宝第3笔金额", alipay.items.get(2).cents, 3456L);
        check("第3笔时间", alipay.items.get(2).ts, daysAgoAt(1, 18, 42));
        check("分类/状态没有变成商户", alipay.items.get(2).merchant, "示例丙店");

        System.out.println("\n== 账单列表兼容 12-13 17:39 与完整日期");
        java.util.List<OcrParser.Line> ds = new java.util.ArrayList<OcrParser.Line>();
        ds.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        ds.add(new OcrParser.Line("示例戊店", 200, 240, 60));
        ds.add(new OcrParser.Line("-5.00", 200, 240, 800));
        ds.add(new OcrParser.Line("12-13 17:39", 250, 290, 60));
        ds.add(new OcrParser.Line("示例己店", 330, 370, 60));
        ds.add(new OcrParser.Line("+6.00", 330, 370, 800));
        ds.add(new OcrParser.Line("2026-12-14 09:05", 380, 420, 60));
        OcrParser.Bill dateBill = OcrParser.parseBill(ds);
        check("短横日期列表识别", dateBill.billLike, true);
        check("短横日期笔数", dateBill.items.size(), 2);
        check("短横日期时间", dateBill.items.get(0).ts, makeTime(2026, 12, 13, 17, 39));
        check("完整日期时间", dateBill.items.get(1).ts, makeTime(2026, 12, 14, 9, 5));
        check("短横日期金额", dateBill.items.get(0).cents, 500L);
        check("完整日期金额", dateBill.items.get(1).cents, 600L);

        System.out.println("\n== 商户名和金额在同一行");
        java.util.List<OcrParser.Line> ls2 = new java.util.ArrayList<OcrParser.Line>();
        ls2.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        ls2.add(new OcrParser.Line("支出¥37.62 收入¥0.00", 100, 140, 600));
        ls2.add(new OcrParser.Line("星岛 -37.62", 200, 240, 60));
        ls2.add(new OcrParser.Line("12月15日 17:03", 245, 285, 60));
        ls2.add(new OcrParser.Line("示例书店 -42.71", 320, 360, 60));
        ls2.add(new OcrParser.Line("12月14日 16:38", 365, 405, 60));
        OcrParser.Bill bill2 = OcrParser.parseBill(ls2);
        check("笔数", bill2.items.size(), 2);
        check("第1笔商户", bill2.items.get(0).merchant, "星岛");
        check("第1笔金额", bill2.items.get(0).cents, 3762L);
        check("第2笔商户", bill2.items.get(1).merchant, "示例书店");
        check("第2笔金额", bill2.items.get(1).cents, 4271L);

        System.out.println("\n== 支付成功页不应被判成账单列表");
        java.util.List<OcrParser.Line> ls3 = new java.util.ArrayList<OcrParser.Line>();
        ls3.add(new OcrParser.Line("支付成功", 100, 160, 60));
        ls3.add(new OcrParser.Line("¥199.00", 200, 280, 60));
        ls3.add(new OcrParser.Line("收款方", 320, 360, 60));
        ls3.add(new OcrParser.Line("测试旗舰店", 380, 430, 60));
        ls3.add(new OcrParser.Line("2026-12-14 15:30:22", 600, 640, 60));
        OcrParser.Bill notBill = OcrParser.parseBill(ls3);
        check("不是账单列表", notBill.billLike, false);
        System.out.println("\n== 全角/数学符号归一化（＋－／−）");
        java.util.List<OcrParser.Line> fw = new java.util.ArrayList<OcrParser.Line>();
        fw.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        fw.add(new OcrParser.Line("支出¥2,000.00 收入¥0.00", 100, 140, 600));
        fw.add(new OcrParser.Line("示例超市", 200, 240, 60));
        fw.add(new OcrParser.Line("－18.00", 200, 240, 800));
        fw.add(new OcrParser.Line("12月13日 17:39", 245, 285, 60));
        fw.add(new OcrParser.Line("示例奶茶店", 320, 360, 60));
        fw.add(new OcrParser.Line("−2.60", 320, 360, 800));
        fw.add(new OcrParser.Line("12月13日 17:59", 365, 405, 60));
        fw.add(new OcrParser.Line("示例收款", 440, 480, 60));
        fw.add(new OcrParser.Line("＋33.00", 440, 480, 800));
        fw.add(new OcrParser.Line("12月13日 18:00", 485, 525, 60));
        OcrParser.Bill fwb = OcrParser.parseBill(fw);
        check("笔数", fwb.items.size(), 3);
        check("全角减号金额", fwb.items.get(0).cents, 1800L);
        check("数学减号金额", fwb.items.get(1).cents, 260L);
        check("全角加号→收入", fwb.items.get(2).kind, 1);
        check("全角加号金额", fwb.items.get(2).cents, 3300L);

        System.out.println("\n== 金额标签优先（实付 / 支付金额 / 合计）");
        check("实付优先于原价/优惠", OcrParser.parse("支付成功\n原价 ¥999.00\n优惠 ¥100.00\n实付 ¥89.00").cents, 8900L);
        check("支付金额标签", OcrParser.parse("支付成功\n订单金额 ¥300.00\n支付金额 ¥280.00").cents, 28000L);
        check("合计标签", OcrParser.parse("支付成功\n商品金额 ¥50.00\n合计 ¥45.50").cents, 4550L);
        check("优惠合计不算实付", OcrParser.parse("支付成功\n原价 ¥100.00\n优惠合计 ¥10.00\n实付金额 ¥90.00").cents, 9000L);
        check("无标签仍按原规则", OcrParser.parse("支付成功\n¥199.00\n收款方\n测试旗舰店").cents, 19900L);

        System.out.println("\n== 金额置信度（3/5 识别错的兜底：只按行判断，不用顶部合计）");
        java.util.List<OcrParser.Line> ct = new java.util.ArrayList<OcrParser.Line>();
        ct.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        ct.add(new OcrParser.Line("支出¥97.80 收入¥33.00", 100, 140, 600));
        ct.add(new OcrParser.Line("示例超市", 200, 240, 60, 0.95f));
        ct.add(new OcrParser.Line("-18.00", 200, 240, 800, 0.95f));
        ct.add(new OcrParser.Line("12月13日 17:39", 245, 285, 60, 0.95f));
        ct.add(new OcrParser.Line("示例奶茶店", 320, 360, 60, 0.95f));
        ct.add(new OcrParser.Line("-3.00", 320, 360, 800, 0.50f));
        ct.add(new OcrParser.Line("12月13日 17:59", 365, 405, 60, 0.95f));
        OcrParser.Bill ctb = OcrParser.parseBill(ct);
        check("高置信行不标可疑", ctb.items.get(0).uncertain, false);
        check("低置信行标可疑", ctb.items.get(1).uncertain, true);
        check("单笔带行置信度（高）", OcrParser.parse("支付成功\n¥18.00\n收款方\n示例超市", ct).uncertain, false);
        check("汇总行没被当成交易（只跳过）", ctb.items.size(), 2);
        System.out.println("\n== 金额二次复核（放大右列，两次不一致就标出来）");
        java.util.List<OcrParser.Line> rc = new java.util.ArrayList<OcrParser.Line>();
        rc.add(new OcrParser.Line("2026年12月", 100, 140, 60));
        rc.add(new OcrParser.Line("示例奶茶店", 200, 240, 60));
        rc.add(new OcrParser.Line("-5.00", 200, 240, 800));      // 第一次把 3.00 认成 5.00
        rc.add(new OcrParser.Line("12月13日 17:39", 245, 285, 60));
        rc.add(new OcrParser.Line("示例超市", 320, 360, 60));
        rc.add(new OcrParser.Line("-18.00", 320, 360, 800));
        rc.add(new OcrParser.Line("12月13日 17:59", 365, 405, 60));
        OcrParser.Bill rcb = OcrParser.parseBill(rc);
        check("第一次金额", rcb.items.get(0).cents, 500L);
        java.util.List<OcrParser.Line> rc2 = new java.util.ArrayList<OcrParser.Line>();
        rc2.add(new OcrParser.Line("-3.00", 200, 240, 800));
        rc2.add(new OcrParser.Line("-18.00", 320, 360, 800));
        int mm = OcrParser.recheckAmounts(rcb, rc2);
        check("不一致行数", mm, 1);
        check("第1行标可疑", rcb.items.get(0).uncertain, true);
        check("第1行记下复核金额", rcb.items.get(0).altCents, 300L);
        check("第1行复核方向", rcb.items.get(0).altKind, 0);
        check("第2行未标可疑", rcb.items.get(1).uncertain, false);
        check("第2行无复核值", rcb.items.get(1).altCents, 0L);
        // 方向不一致也算
        java.util.List<OcrParser.Line> rc3 = new java.util.ArrayList<OcrParser.Line>();
        rc3.add(new OcrParser.Line("+3.00", 200, 240, 800));
        int mm2 = OcrParser.recheckAmounts(rcb, rc3);
        check("方向不一致也标出", mm2 >= 1, true);
        check("第一次金额方向", rcb.items.get(0).kind, 0);
        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
