package com.dsh.autoledger;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 支付通知解析规则。刻意不依赖任何 Android API，方便在桌面 JVM 上直接跑测试。
 */
public final class Rules {

    private static final Pattern AMT_YEN =
            Pattern.compile("(?:[\u00a5\uffe5]|RMB\\s*|人民币\\s*)(\\d[\\d,]*(?:\\.\\d{1,2})?)");
    private static final Pattern AMT_YUAN =
            Pattern.compile("(\\d[\\d,]*(?:\\.\\d{1,2})?)\\s*元");
    /** 兜底：没有 ¥ / 元 时，认小数金额（如「支付成功 12.00」） */
    private static final Pattern AMT_BARE =
            Pattern.compile("(?<![\\d.])(\\d{1,7}\\.\\d{2})(?![\\d])");

    /** 强支出信号：出现即判支出 */
    private static final String[] EXP_STRONG = {
            "支付成功", "付款成功", "成功付款", "成功支付", "消费", "支出", "扣款", "扣费",
            "已支付", "转出", "缴费"
    };
    /** 强收入信号：没有强支出信号时才判收入 */
    private static final String[] INC_STRONG = {
            "到账", "到帐", "收款", "退款", "入账", "转入", "收入", "红包", "返现", "报销", "工资"
    };
    /** 弱信号：词本身方向不明确，但足以说明这是一条支付类通知 */
    private static final String[] WEAK = {"支付", "付款", "转账", "汇款"};

    /** 页面上的退款操作按钮 / 失败提示：有「退款」字样，但不代表真的退款到账 */
    private static final String[] KIND_UI_NOISE = {
            "申请退款/售后", "查看退款详情", "退款详情", "退款申请", "申请退款", "申请售后", "售后申请",
            "退款说明", "退款规则", "退款政策", "退款进度", "查看退款", "退款中", "退款失败",
            "退款未成功", "退款关闭", "退款审核中", "退款处理中", "退货退款", "退款退货", "退款/售后"
    };

    /** 明显不是记账通知的内容，直接丢弃（仅在没有强支付动词时才生效） */
    private static final String[] NOISE = {
            "验证码", "登录", "版本更新", "升级提醒", "优惠券", "活动", "领券", "抽奖",
            "红包封面", "投票", "问卷", "广告", "推荐", "限时", "折扣", "降价", "账单已出", "还款提醒"
    };

    /** 失败/取消类：不是有效交易 */
    private static final String[] FAIL_WORDS = {
            "失败", "未成功", "交易关闭", "已关闭", "已取消", "已撤销"
    };

    /** 金额前面出现这些词，说明是余额/额度/优惠，不是本次交易金额 */
    private static final String[] AMT_EXCLUDE = {
            "余额", "剩余", "可用", "额度", "优惠", "立减", "积分", "红包", "累计", "原价"
    };

    private static final String[][] CATEGORY_WORDS = {
            {"餐饮", "餐", "饭", "food", "面", "粉", "粥", "小吃", "烧烤", "火锅", "奶茶", "咖啡",
                    "茶饮", "麦当劳", "肯德基", "星巴克", "瑞幸", "美团", "饿了么", "外卖",
                    "海底捞", "喜茶", "蜜雪", "奈雪", "必胜客", "汉堡王", "老乡鸡", "西贝", "沙县",
                    "汉堡", "披萨", "便当", "盒饭", "馕", "烤鱼", "酸菜鱼", "麻辣烫", "冒菜", "米粉",
                    "蛋糕", "面包", "雪糕", "冰淇淋", "煎饼", "蒸饺", "饺子", "拉面", "米线",
                    "鱼你", "沸腾鱼", "碳都", "烤肉", "食堂", "美食", "餐吧", "大排档", "食府",
                    "饮料", "饮品", "可乐", "矿泉水", "汽水", "果汁", "豆浆", "早点", "早餐"},
            {"交通", "地铁", "公交", "打车", "出租", "滴滴", "加油", "停车", "高速", "火车", "机票",
                    "航空", "12306", "铁路", "单车", "充电桩", "ETC", "油站"},
            {"购物", "淘宝", "天猫", "京东", "拼多多", "超市", "商场", "购物", "唯品会", "名创",
                    "屈臣氏", "苏宁", "盒马", "永辉", "沃尔玛", "小米", "苹果", "华为", "服饰", "鞋",
                    "便利店", "全家", "罗森", "7-11", "美宜佳", "便利蜂", "杂货", "日用", "文创",
                    "商店", "小卖部", "副食", "食品", "百货", "烟酒", "水果", "生鲜", "菜市场", "批发",
                    "旗舰店", "专营店", "官方店", "商城",
                    "士多", "小超市"},
            {"居家", "水费", "电费", "燃气", "物业", "话费", "宽带", "缴费", "房租", "家居", "宜家",
                    "维修", "家政", "中国移动", "中国联通", "中国电信", "水电", "暖气", "取暖"},
            {"医疗", "医院", "药", "诊所", "体检", "口腔", "挂号", "卫生", "医疗"},
            {"娱乐", "电影", "游戏", "KTV", "会员", "视频", "音乐", "订阅", "爱奇艺", "腾讯视频",
                    "网易云", "哔哩哔哩", "bilibili", "演出", "门票", "健身", "运动",
                    "steam", "valve", "playstation", "索尼", "任天堂", "米哈游", "网易游戏", "企鹅"},
            {"学习", "书", "课程", "培训", "教育", "考试", "学费", "文具", "知识", "得到", "极客时间",
                    "助学", "图书馆", "打印", "复印", "资料"}
    };

    /** 收入侧的分类与关键词（顺序即优先级） */
    private static final String[][] INCOME_WORDS = {
            {"工资", "工资", "薪资", "薪水", "奖金", "绩效", "补贴", "年终奖", "公积金"},
            {"退款", "退款", "退货", "退费", "退还"},
            {"红包", "红包", "压岁钱"},
            {"报销", "报销", "差旅"},
            {"理财", "利息", "收益", "分红", "理财", "基金", "余额宝", "零钱通"},
            {"转账", "转账", "收款", "入账", "收到", "已收钱", "二维码收款", "转入"}
    };

    public static final String[] EXPENSE_CATEGORIES = {
            "餐饮", "交通", "购物", "居家", "医疗", "娱乐", "学习", "其他"
    };

    public static final String[] INCOME_CATEGORIES = {
            "工资", "转账", "红包", "退款", "报销", "理财", "收入", "其他"
    };

    public static String[] categoriesFor(int kind) {
        return kind == 1 ? INCOME_CATEGORIES : EXPENSE_CATEGORIES;
    }

    /** 兼容旧引用：默认支出分类 */
    public static final String[] CATEGORIES = EXPENSE_CATEGORIES;

    public static final class Result {
        public long cents;
        public int kind;             // 0 支出 1 收入
        public String merchant = "";
        public String category = "其他";
        public String rule = "";     // 命中的规则名，写进抓取日志便于校准
        /** 可靠交易标识（交易单号/商户单号/订单号）；仅本机匹配用，不进诊断。 */
        public String tradeNo = "";
    }

    // ---------------- 金额 ----------------

    /** "12.5" -> 1250，格式不合法时抛 NumberFormatException。 */
    public static long parseCents(String raw) {
        String s = raw == null ? "" : raw.trim().replace(",", "").replace("\uFF0C", "");
        if (!s.matches("\\d{1,9}(\\.\\d{1,2})?")) throw new NumberFormatException("bad: " + raw);
        int dot = s.indexOf('.');
        String ip = dot < 0 ? s : s.substring(0, dot);
        String fp = dot < 0 ? "00" : s.substring(dot + 1);
        if (fp.length() == 1) fp = fp + "0";
        return Long.parseLong(ip) * 100L + Long.parseLong(fp);
    }

    static long toCents(String num) {
        String s = num.replace(",", "").trim();
        int dot = s.indexOf('.');
        String ip = dot < 0 ? s : s.substring(0, dot);
        String fp = dot < 0 ? "00" : s.substring(dot + 1);
        if (fp.length() == 1) fp = fp + "0";
        if (fp.length() > 2) fp = fp.substring(0, 2);
        if (ip.isEmpty()) ip = "0";
        try {
            return Long.parseLong(ip) * 100L + Long.parseLong(fp);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 从文本里找本次交易金额，返回分；找不到返回 -1。 */
    public static long findCents(String text) {
        if (text == null) return -1;
        // 优先「xx元」的写法，避免「消费17.23元，余额¥826.51」抓成余额
        long c = firstUsable(AMT_YUAN, text);
        if (c > 0) return c;
        c = firstUsable(AMT_YEN, text);
        if (c > 0) return c;
        c = firstUsable(AMT_BARE, text);
        return c > 0 ? c : -1;
    }

    /** 按出现顺序取第一个「不是余额/优惠」的金额 */
    private static long firstUsable(Pattern p, String text) {
        Matcher m = p.matcher(text);
        int guard = 0;
        while (m.find() && guard++ < 30) {
            int from = Math.max(0, m.start() - 8);
            String before = text.substring(from, m.start());
            boolean excluded = false;
            for (String w : AMT_EXCLUDE) {
                if (before.contains(w)) {
                    excluded = true;
                    break;
                }
            }
            if (excluded) continue;
            long c = toCents(m.group(1));
            if (c > 0) return c;
        }
        return -1;
    }

    // ---------------- 收支方向 ----------------

    /** 去掉商户标签和退款操作按钮，避免按钮文案被当成收支方向。 */
    static String cleanKindText(String text) {
        String t = text == null ? "" : text;
        t = t.replace("收款方", "").replace("收款人", "").replace("收款账户", "");
        for (String w : KIND_UI_NOISE) t = t.replace(w, "");
        return t;
    }

    static boolean hasIncomeSignal(String text) {
        String t = cleanKindText(text);
        for (String w : INC_STRONG) if (t.contains(w)) return true;
        return false;
    }

    static boolean hasExpenseSignal(String text) {
        String t = cleanKindText(text);
        for (String w : EXP_STRONG) if (t.contains(w)) return true;
        return false;
    }

    /**
     * 明确的退款到账/退款成功记录。只是页面上的「申请退款」「查看退款详情」等按钮不算。
     */
    static boolean hasRefundSuccess(String text) {
        String t = cleanKindText(text);
        if (t.contains("退款成功") || t.contains("退款到账") || t.contains("退款已到账")
                || t.contains("退款已完成") || t.contains("已退款") || t.contains("退款已退回")) {
            return true;
        }
        return (t.contains("退款") || t.contains("退回"))
                && (t.contains("到账") || t.contains("入账") || t.contains("已退"));
    }

    public static int guessKind(String text) {
        if (text == null) return 0;
        // 收入信号先判：退款/到账会被「消费」这类词抢走，所以放在前面。
        // 操作按钮（申请退款/查看退款详情）已在 cleanKindText 里摘掉。
        String t = cleanKindText(text);
        for (String w : INC_STRONG) if (t.contains(w)) return 1;
        for (String w : EXP_STRONG) if (t.contains(w)) return 0;
        return 0;
    }

    // ---------------- 商户 ----------------

    private static final String[] MERCHANT_PATTERNS = {
            "(?:在|向)\\s*([^\\s，,。;；:：\\n]{2,24}?)\\s*(?:消费|付款|支付|转账|购买)",
            "收款方\\s*[:：]?\\s*([^\\s，,。;；\\n]{1,24})",
            "商户\\s*[:：]?\\s*([^\\s，,。;；\\n]{1,24})",
            "付款给\\s*([^\\s，,。;；\\n]{1,24})",
            "对方\\s*[:：]?\\s*([^\\s，,。;；\\n]{1,24})",
            "交易对方\\s*[:：]?\\s*([^\\s，,。;；\\n]{1,24})",
            "给\\s*([^\\s，,。;；\\n]{2,24})",
            "来自\\s*([^\\s，,。;；\\n]{2,24})"
    };

    /** 页面按钮 / 通知标题 / 通用文案：长得像文字，但不是商户名 */
    private static final String[] UI_WORDS = {
            "最近消息", "回首页", "返回首页", "返回", "首页", "消息", "通知", "服务通知",
            "系统通知", "微信", "微信支付", "支付宝", "账单", "账单详情", "查看详情", "查看账单",
            "查看", "完成", "支付成功", "付款成功", "支付完成", "付款完成", "确定", "取消",
            "关闭", "知道了", "更多", "详情", "订单", "交易记录", "全部", "收付款", "扫一扫",
            "立即支付", "去支付", "分享", "再逛逛", "支付", "付款", "收款"
    };

    /** 这个候选是不是界面文案而不是商户 */
    static boolean isUiWord(String s) {
        if (s == null) return true;
        String t = s.trim();
        for (String w : UI_WORDS) {
            if (t.equals(w)) return true;
        }
        return false;
    }

    public static String findMerchant(String text) {
        if (text == null) return "";
        for (String p : MERCHANT_PATTERNS) {
            Matcher m = Pattern.compile(p).matcher(text);
            if (m.find()) {
                String s = m.group(1).trim();
                if (!s.isEmpty() && !s.matches("[¥￥\\d\\s.,]+") && !isUiWord(s)) return s;
            }
        }
        return "";
    }

    /** 交易单号/订单号等可靠标识：仅用于本机去重与补全，不写诊断和日志。 */
    private static final Pattern TRADE_NO = Pattern.compile(
            "(?:交易单号|商户单号|交易订单号|订单编号|订单号|交易号|支付宝交易号|微信支付单号)"
                    + "\\s*[:：]?\\s*([A-Za-z0-9]{8,40})");

    public static String findTradeNo(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = TRADE_NO.matcher(text);
        if (m.find()) {
            String s = m.group(1);
            if (s == null) return "";
            s = s.trim();
            // 防止把纯日期/时间当交易号（如 订单号 20261217）：纯数字至少 10 位，且不是 20YYMMDD 形式。
            if (s.matches("20\\d{6}")) return "";
            if (s.matches("\\d+") && s.length() < 10) return "";
            return s;
        }
        return "";
    }

    /**
     * 是否“像支付相关通知”（用于未命中规则的定位，以及避免普通通知覆盖支付结果）。
     * 只看支付/交易动词，不把普通带金额的营销、聊天、系统通知算进来。
     */
    public static boolean looksPaymentRelated(String title, String body) {
        String t = (title == null ? "" : title) + " " + (body == null ? "" : body);
        if (t.trim().isEmpty()) return false;
        String[] keys = {"支付", "付款", "消费", "扣款", "扣费", "缴费", "收款", "到账", "入账",
                "转账", "汇款", "退款", "退回", "交易成功", "已支付", "已付款", "支出", "收入"};
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    // ---------------- 分类 ----------------

    public static String guessCategory(String merchant, String note, int kind) {
        // 商户是更强的信号：超市里的「饮料」仍应归购物，医药超市里的「药」仍应归医疗。
        // 所以先用商户名判，判不出来再把备注/正文一起带上。
        String byMerchant = scan(mch(merchant), kind);
        boolean matched = kind == 1 ? !"收入".equals(byMerchant) : !"其他".equals(byMerchant);
        if (matched) return byMerchant;
        return scan(mch(merchant) + " " + (note == null ? "" : note), kind);
    }

    private static String mch(String s) {
        return s == null ? "" : s;
    }

    /** 按词表顺序扫描，命中即返回；不命中时支出为「其他」、收入为「收入」 */
    private static String scan(String hay, int kind) {
        String lower = hay.toLowerCase();
        // 「交通银行」不是出行，先把银行名摘掉，免得把卡消费记成交通
        lower = lower.replace("交通银行", "银行").replace("交通信用卡", "信用卡");
        String[][] groups = kind == 1 ? INCOME_WORDS : CATEGORY_WORDS;
        for (String[] group : groups) {
            for (int i = 1; i < group.length; i++) {
                if (lower.contains(group[i].toLowerCase())) return group[0];
            }
        }
        return kind == 1 ? "收入" : "其他";
    }

    // ---------------- 主流程 ----------------

    private static boolean isNoise(String text) {
        for (String n : NOISE) {
            if (text.contains(n)) return true;
        }
        return false;
    }

    /** 交易失败 / 已取消的单子不记账 */
    private static boolean isFailure(String text) {
        for (String w : FAIL_WORDS) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    /** 有强方向动词（支付成功/消费/退款/到账…），弱动词不算 */
    private static boolean hasStrongVerb(String text) {
        for (String w : EXP_STRONG) if (text.contains(w)) return true;
        for (String w : INC_STRONG) if (text.contains(w)) return true;
        return false;
    }

    private static boolean hasPaymentVerb(String text) {
        if (hasStrongVerb(text)) return true;
        for (String w : WEAK) if (text.contains(w)) return true;
        return false;
    }

    /**
     * 解析一条通知。不是记账通知就返回 null。
     * @param pkg 应用包名
     * @param title 通知标题
     * @param body 通知正文（含展开文本）
     */
    public static Result parse(String pkg, String title, String body) {
        if (pkg != null && pkg.startsWith("com.dsh.autoledger")) return null;
        String text = ((title == null ? "" : title) + "\n" + (body == null ? "" : body)).trim();
        if (text.isEmpty()) return null;
        // 失败/取消优先：不能被「金额 + 支付」骗过去
        if (isFailure(text)) return null;
        // 必须真的出现支付/收款动作；只有金额的消息（拼单、余额提醒）一律不算
        if (!hasPaymentVerb(text)) return null;
        // 营销类文案只有在没有强动词时才丢弃，避免「支付成功…已用优惠券」被误杀
        if (isNoise(text) && !hasStrongVerb(text)) return null;

        long cents = findCents(text);
        if (cents <= 0) return null;

        Result r = new Result();
        r.cents = cents;
        r.kind = guessKind(text);
        r.merchant = findMerchant(text);
        r.category = guessCategory(r.merchant, text, r.kind);
        r.rule = isKnownPaymentApp(pkg) ? ("app:" + shortPkg(pkg)) : "keyword";
        r.tradeNo = findTradeNo(text);
        return r;
    }

    static boolean isKnownPaymentApp(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase();
        return p.equals("com.tencent.mm")
                || p.equals("com.eg.android.alipaygphone")
                || p.equals("com.unionpay")
                || p.startsWith("com.icbc")
                || p.startsWith("com.chinamworld")
                || p.startsWith("cmb.")
                || p.startsWith("com.bankcomm")
                || p.startsWith("com.android.bankabc")
                || p.startsWith("com.cmbchina")
                || p.startsWith("com.spdb")
                || p.startsWith("cn.com.spdb")
                || p.startsWith("com.citic")
                || p.startsWith("com.ecitic")
                || p.startsWith("com.pingan")
                || p.startsWith("com.chase")
                || p.startsWith("com.tencent.mobileqq")
                || p.startsWith("com.eg.android")
                || p.startsWith("com.paypal")
                || p.startsWith("com.antgroup");
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "";
        if (pkg.equals("com.tencent.mm")) return "微信";
        if (pkg.equals("com.eg.android.AlipayGphone")) return "支付宝";
        int i = pkg.lastIndexOf('.');
        return i < 0 ? pkg : pkg.substring(i + 1);
    }

    /** 同一条通知重复投递时用于去重。用完整时间戳，避免「同一分钟内两笔同额」被误判成重复。 */
    public static String fingerprint(String pkg, long ts, long cents, int kind) {
        return (pkg == null ? "" : pkg) + "|" + ts + "|" + cents + "|" + kind;
    }
}
