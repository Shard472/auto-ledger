import com.dsh.autoledger.Rules;

/** 桌面 JVM 上跑解析规则测试，不依赖 Android。 */
public class RulesTest {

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

    static void expectNull(String name, Rules.Result r) {
        check(name + " (应丢弃)", r == null ? null : "parsed:" + r.cents, null);
    }

    public static void main(String[] args) {
        System.out.println("== 金额解析");
        check("¥12.00", Rules.findCents("支付成功 ¥12.00"), 1200L);
        check("￥35.5", Rules.findCents("消费 ￥35.5 元"), 3550L);
        check("人民币100.00元", Rules.findCents("您尾号1234的卡消费支出人民币100.00元"), 10000L);
        check("1,234.56", Rules.findCents("金额 ¥1,234.56"), 123456L);
        check("无金额", Rules.findCents("支付成功"), -1L);

        System.out.println("\n== 收支方向");
        check("支付成功→支出", Rules.guessKind("支付成功 ¥12.00"), 0);
        check("收款→收入", Rules.guessKind("微信支付收款 12.00元 已到账"), 1);
        check("退款→收入", Rules.guessKind("退款 ¥25.00 已到账"), 1);

        System.out.println("\n== 微信支付通知");
        Rules.Result r1 = Rules.parse("com.tencent.mm", "微信支付",
                "支付成功\n付款金额 ¥12.00\n收款方 星砂咖啡");
        check("微信金额", r1 == null ? null : r1.cents, 1200L);
        check("微信方向", r1 == null ? null : r1.kind, 0);
        check("微信商户", r1 == null ? null : r1.merchant, "星砂咖啡");
        check("微信分类", r1 == null ? null : r1.category, "餐饮");

        System.out.println("\n== 支付宝通知");
        Rules.Result r2 = Rules.parse("com.eg.android.AlipayGphone", "支付宝",
                "你已成功付款 35.00元 给 云帆打车");
        check("支付宝金额", r2 == null ? null : r2.cents, 3500L);
        check("支付宝方向", r2 == null ? null : r2.kind, 0);
        check("支付宝分类", r2 == null ? null : r2.category, "交通");

        System.out.println("\n== 银行通知");
        Rules.Result r3 = Rules.parse("com.icbc", "工商银行",
                "您尾号1234的储蓄卡于12月10日13:05消费支出人民币45.80元，余额1,234.00元");
        check("银行金额", r3 == null ? null : r3.cents, 4580L);
        check("银行方向", r3 == null ? null : r3.kind, 0);

        System.out.println("\n== 收入类");
        Rules.Result r4 = Rules.parse("com.tencent.mm", "微信支付", "微信支付收款 88.00元 已到账");
        check("收款到账金额", r4 == null ? null : r4.cents, 8800L);
        check("收款到账方向", r4 == null ? null : r4.kind, 1);
        check("收款到账分类=转账", r4 == null ? null : r4.category, "转账");

        System.out.println("\n== 弱动词/裸金额（真实通知常见写法）");
        Rules.Result r5 = Rules.parse("com.eg.android.AlipayGphone", "支付宝",
                "你已成功付款 35.50元 给 云帆打车");
        check("已成功付款 金额", r5 == null ? null : r5.cents, 3550L);
        check("已成功付款 方向", r5 == null ? null : r5.kind, 0);
        check("已成功付款 商户", r5 == null ? null : r5.merchant, "云帆打车");
        check("已成功付款 分类", r5 == null ? null : r5.category, "交通");

        Rules.Result r6 = Rules.parse("com.tencent.mm", "微信支付", "支付成功 66.60 商户 星砂火锅");
        check("裸金额", r6 == null ? null : r6.cents, 6660L);
        check("裸金额 商户", r6 == null ? null : r6.merchant, "星砂火锅");
        check("裸金额 分类", r6 == null ? null : r6.category, "餐饮");

        Rules.Result r7 = Rules.parse("com.icbc", "工商银行",
                "您尾号1234的储蓄卡消费支出人民币45.80元，余额1,234.00元");
        check("银行取第一个金额", r7 == null ? null : r7.cents, 4580L);

        System.out.println("\n== 小店/饮料类");
        check("小卖部=购物", Rules.guessCategory("楼下小卖部", "", 0), "购物");
        check("便利店=购物", Rules.guessCategory("星砂便利店", "", 0), "购物");
        check("副食店=购物", Rules.guessCategory("云帆副食店", "", 0), "购物");
        check("饮料=餐饮", Rules.guessCategory("鲜果饮料", "", 0), "餐饮");
        check("矿泉水=餐饮", Rules.guessCategory("矿泉水", "", 0), "餐饮");
        check("纯人名=其他", Rules.guessCategory("甲某", "", 0), "其他");
        check("扫码给个人=其他", Rules.guessCategory("甲某", "收款方备注:二维码收款", 0), "其他");

        System.out.println("\n== 商户优先于备注");
        check("超市买饮料=购物", Rules.guessCategory("示例超市", "饮料", 0), "购物");
        check("无商户时看备注", Rules.guessCategory("", "饮料", 0), "餐饮");
        check("小卖部+矿泉水=购物", Rules.guessCategory("楼下小卖部", "矿泉水", 0), "购物");
        check("食堂+可乐=餐饮", Rules.guessCategory("示例饭店", "可乐", 0), "餐饮");

        System.out.println("\n== 商户名没关键词时看正文");
        check("商户无关键词+食堂=餐饮", Rules.guessCategory("示例管理", "食堂 牛肉面", 0), "餐饮");
        check("商户无关键词+超市=购物", Rules.guessCategory("某某商贸", "超市 日用品", 0), "购物");
        System.out.println("\n== 银行名不误判");
        check("交通银行不归交通", Rules.guessCategory("交通银行", "信用卡消费 2.60", 0), "其他");
        check("交通银行+地铁仍归交通", Rules.guessCategory("交通银行", "地铁 6.00", 0), "交通");
        System.out.println("\n== 收入细分");
        check("工资", Rules.guessCategory("某某科技", "工资发放", 1), "工资");
        check("红包", Rules.guessCategory("甲某", "红包", 1), "红包");
        check("退款", Rules.guessCategory("某店", "退款", 1), "退款");
        check("报销", Rules.guessCategory("", "报销款", 1), "报销");
        check("理财收益", Rules.guessCategory("余额宝", "收益", 1), "理财");
        check("转账", Rules.guessCategory("乙某", "转账", 1), "转账");
        check("收入兜底", Rules.guessCategory("", "一笔款项", 1), "收入");
        check("旗舰店=购物", Rules.guessCategory("测试旗舰店", "订单", 0), "购物");
        check("饭店仍=餐饮", Rules.guessCategory("星岛饭店", "午饭", 0), "餐饮");
        System.out.println("\n== 反向用例（来自缺陷报告）");
        Rules.Result n1 = Rules.parse("com.tencent.mm", "消息", "今晚拼单每人17.23元");
        check("无支付动作不算账", n1, null);
        Rules.Result n2 = Rules.parse("com.tencent.mm", "消息", "支付失败，金额17.23元");
        check("支付失败不算账", n2, null);
        Rules.Result n3 = Rules.parse("com.tencent.mm", "消息", "消费退款17.23元已到账");
        check("退款金额", n3 == null ? null : n3.cents, 1723L);
        check("退款方向=收入", n3 == null ? null : n3.kind, 1);
        Rules.Result n4 = Rules.parse("com.tencent.mm", "消息", "消费17.23元，余额¥826.51");
        check("金额取交易额不取余额", n4 == null ? null : n4.cents, 1723L);
        Rules.Result n5 = Rules.parse("com.tencent.mm", "消息", "支付成功17.23元，已使用优惠券");
        check("优惠券不误杀支付成功", n5 == null ? null : n5.cents, 1723L);
        String fpX = Rules.fingerprint("com.tencent.mm", 1000000L, 1723L, 0);
        String fpY = Rules.fingerprint("com.tencent.mm", 1030000L, 1723L, 0);
        check("同分钟同额指纹不同", fpX.equals(fpY), false);
        System.out.println("\n== 噪声过滤");
        expectNull("验证码", Rules.parse("com.tencent.mm", "微信", "验证码 123456，请勿泄露"));
        expectNull("活动推广", Rules.parse("com.taobao", "淘宝", "限时活动 ¥9.9 包邮"));
        expectNull("无金额的支付提示", Rules.parse("com.dsh.autoledger", "小账", "支付成功"));
        expectNull("空白通知", Rules.parse("com.tencent.mm", "", ""));

        System.out.println("\n== 去重指纹");
        String fpA = Rules.fingerprint("com.tencent.mm", 1700000000000L, 1200L, 0);
        String fpB = Rules.fingerprint("com.tencent.mm", 1700000010000L, 1200L, 0);
        String fpC = Rules.fingerprint("com.tencent.mm", 1700000120000L, 1200L, 0);
        check("同一条通知重复投递指纹相同", fpA, Rules.fingerprint("com.tencent.mm", 1700000000000L, 1200L, 0));
        check("同分钟两笔同额指纹不同", fpA.equals(fpB), false);

        System.out.println("\n== 界面文案不能当商户（对账实测：最近消息 / 回首页）");
        check("来自最近消息 → 不算商户", Rules.findMerchant("支付成功 14.00元 来自最近消息"), "");
        check("给回首页 → 不算商户", Rules.findMerchant("支付成功 ¥14.00 给回首页"), "");
        Rules.Result uiR = Rules.parse("com.tencent.mm", "最近消息", "支付成功 ¥14.00 来自最近消息");
        check("通知仍能拿到金额", uiR == null ? -1L : uiR.cents, 1400L);
        check("商户为空而不是「最近消息」", uiR == null ? "NULL" : uiR.merchant, "");
        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
