import com.dsh.autoledger.ScreenParser;

import java.util.Arrays;
import java.util.List;

/** 用「支付成功」页面的文案样本验证读屏解析（纯 Java，不需要设备）。 */
public class ScreenParserTest {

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

    static List<String> L(String... s) {
        return Arrays.asList(s);
    }

    public static void main(String[] args) {
        System.out.println("== 微信：扫码付款成功页（带「收款方」标签）");
        ScreenParser.Hit h1 = ScreenParser.parse(L(
                "支付成功", "¥13.40", "收款方", "示例超市", "支付方式", "零钱", "完成"));
        check("金额", h1.cents, 1340L);
        check("商户", h1.merchant, "示例超市");

        System.out.println("\n== 微信：商户在金额上方、没有标签");
        ScreenParser.Hit h2 = ScreenParser.parse(L(
                "支付成功", "示例超市", "¥26.60", "完成"));
        check("金额", h2.cents, 2660L);
        check("商户", h2.merchant, "示例超市");

        System.out.println("\n== 支付宝：付款成功页");
        ScreenParser.Hit h3 = ScreenParser.parse(L(
                "付款成功", "¥5.00", "示例超市", "付款方式", "余额宝", "完成"));
        check("金额", h3.cents, 500L);
        check("商户", h3.merchant, "示例超市");

        System.out.println("\n== 支付宝：转账给个人");
        ScreenParser.Hit h4 = ScreenParser.parse(L(
                "付款成功", "¥200.00", "收款人", "甲某", "完成"));
        check("金额", h4.cents, 20000L);
        check("商户", h4.merchant, "甲某");

        System.out.println("\n== 只有金额、没有商户名");
        ScreenParser.Hit h5 = ScreenParser.parse(L("支付成功", "¥9.90", "完成"));
        check("金额", h5.cents, 990L);
        check("商户为空", h5.merchant, "");

        System.out.println("\n== 标签与名字写在同一行");
        ScreenParser.Hit h6 = ScreenParser.parse(L("支付成功", "¥18.00", "商户：星砂咖啡", "完成"));
        check("商户", h6.merchant, "星砂咖啡");

        System.out.println("\n== 千分位金额");
        ScreenParser.Hit h7 = ScreenParser.parse(L("支付成功", "¥1,234.56", "商户", "某店"));
        check("金额", h7.cents, 123456L);
        check("商户", h7.merchant, "某店");

        System.out.println("\n== 不是支付页");
        check("聊天页返回 null", ScreenParser.parse(L("微信", "聊天", "文件传输助手")), null);
        check("空页面返回 null", ScreenParser.parse(L()), null);

        System.out.println("\n== 按钮/通知标题不能当商户（对账实测：最近消息 / 回首页）");
        ScreenParser.Hit h8 = ScreenParser.parse(L("支付成功", "¥14.00", "最近消息", "回首页"));
        check("金额", h8.cents, 1400L);
        check("商户不是「最近消息」", h8.merchant, "");
        ScreenParser.Hit h9 = ScreenParser.parse(L("支付成功", "¥3.00", "回首页"));
        check("金额", h9.cents, 300L);
        check("商户不是「回首页」", h9.merchant, "");
        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
