import com.dsh.autoledger.OcrParser;
import com.dsh.autoledger.Rules;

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
        OcrParser.Hit h2 = OcrParser.parse("支付成功\n付款金额 ¥42.00\n收款方：海底捞\n支付时间 2026-12-14 19:20");
        check("金额", h2.cents, 4200L);
        check("商户", h2.merchant, "海底捞");
        check("分类=餐饮", h2.category, "餐饮");

        System.out.println("\n== 退款截图 → 收入");
        OcrParser.Hit h3 = OcrParser.parse("退款成功\n¥100.00\n收款方\n测试旗舰店\n到账时间\n2026-12-15 09:00:00");
        check("金额", h3.cents, 10000L);
        check("方向=收入", h3.kind, 1);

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

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
