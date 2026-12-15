import com.dsh.autoledger.MerchantFix;

import java.util.Arrays;
import java.util.List;

/** 截图 OCR 商户名纠错的单测（纯 Java，全部使用编造数据）。 */
public class MerchantFixTest {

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

    static MerchantFix.Result fix(String ocr, List<String> memory, List<String> history) {
        return MerchantFix.fix(ocr, memory, history);
    }

    public static void main(String[] args) {
        List<String> history = L("示例优品超市", "示例奶茶店", "美团", "扫二维码付款-给示例小吃店",
                "转账-转给示例乙 (AA)", "示例书店", "支付宝-示例百货");
        List<String> memory = L("示例优品超市", "示例超市");

        System.out.println("== 完全一致：不改");
        MerchantFix.Result r0 = fix("示例优品超市", memory, history);
        check("不改名", r0.name, "示例优品超市");
        check("没纠正", r0.corrected, false);

        System.out.println("\n== 认错字（优→忧）");
        MerchantFix.Result r1 = fix("示例忧品超市", memory, history);
        check("纠正为标准名", r1.name, "示例优品超市");
        check("标记已纠正", r1.corrected, true);
        check("保留原识别", r1.from, "示例忧品超市");

        System.out.println("\n== 多认一个字（优优品→优品）");
        MerchantFix.Result r2 = fix("示例优优品超市", memory, history);
        check("纠正为标准名", r2.name, "示例优品超市");
        check("标记已纠正", r2.corrected, true);

        System.out.println("\n== 账单截断带省略号");
        MerchantFix.Result r3 = fix("扫二维码付款-给示例小吃……", memory, history);
        check("补全为历史全名", r3.name, "扫二维码付款-给示例小吃店");
        check("标记已纠正", r3.corrected, true);

        System.out.println("\n== OCR 丢了后缀");
        MerchantFix.Result r4 = fix("转账-转给示例乙", memory, history);
        check("补上后缀", r4.name, "转账-转给示例乙 (AA)");
        check("标记已纠正", r4.corrected, true);

        System.out.println("\n== 记忆表优先于历史");
        MerchantFix.Result r5 = fix("示例超巿", L("示例超市"), L("示例超市A"));
        check("用记忆表里的标准名", r5.name, "示例超市");
        check("标记已纠正", r5.corrected, true);

        System.out.println("\n== 拿不准不改（避免乱认）");
        check("美团原样", fix("美团", memory, history).name, "美团");
        check("美团不改", fix("美团", memory, history).corrected, false);
        check("示例奶茶店原样", fix("示例奶茶店", memory, history).name, "示例奶茶店");
        check("回首页不乱纠正", fix("回首页", memory, history).name, "回首页");
        check("无候选原样", fix("示例便利店", memory, history).name, "示例便利店");
        check("短名不做模糊匹配", fix("示例", memory, history).name, "示例");

        System.out.println("\n== 编辑距离工具");
        check("替换 1 个", MerchantFix.dist1("示例忧品超市", "示例优品超市"), 1);
        check("多 1 个字", MerchantFix.dist1("示例优优品超市", "示例优品超市"), 1);
        check("差 2 个", MerchantFix.dist1("示例优品超市", "示例超市"), 2);
        check("完全相同", MerchantFix.dist1("美团", "美团"), 0);

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
