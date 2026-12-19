package com.dsh.autoledger;

import java.util.List;

/**
 * 从「支付成功」页面的文字里抠出金额和商户名。
 * 纯 Java，方便用真实页面文案做单测；不依赖任何 Android API。
 */
public final class ScreenParser {

    public static final class Hit {
        public long cents;
        public String merchant = "";
        public String page = "";   // 整页文字，写日志用
        /** 可靠交易标识（交易单号/商户单号/订单号）；只用于本机匹配，不落原文。 */
        public String tradeNo = "";
        /** 0 支出 1 收入；支付成功结果页默认支出。 */
        public int kind = 0;
    }

    /** 商户名的标签，命中后取后面的文本 */
    private static final String[] LABELS = {
            "收款方", "收款人", "商户名称", "商户全称", "商户", "付款给", "付款对象",
            "交易对方", "对方账户", "对方"
    };

    /** 页面上常见但与商户无关的文案 */
    private static final String[] IGNORE = {
            "支付成功", "付款成功", "支付完成", "付款完成", "已支付", "已付款",
            "完成", "返回", "知道了", "确定", "关闭", "查看账单", "查看详情", "账单详情",
            "再逛逛", "继续使用", "分享", "微信支付", "支付宝", "扫一扫", "收付款",
            "支付方式", "付款方式", "零钱", "零钱通", "余额", "余额宝", "花呗", "银行卡",
            "信用卡", "储蓄卡", "积分", "优惠", "优惠券", "备注", "商品说明", "交易单号",
            "商户单号", "创建时间", "支付时间", "订单号", "退款", "查看凭证", "电子凭证",
            "回首页", "返回首页", "首页", "最近消息", "消息", "通知", "服务通知", "更多",
            "交易记录", "账单", "全部", "确认", "立即支付", "去支付", "收付款", "扫一扫"
    };

    private static boolean ignored(String s) {
        for (String w : IGNORE) {
            if (s.equals(w)) return true;
        }
        return false;
    }

    /** 纯金额 / 纯数字 / 纯符号 的文本不是商户名 */
    private static boolean looksLikeAmount(String s) {
        String t = s.replace("¥", "").replace("￥", "").replace("元", "")
                .replace(",", "").replace(" ", "").trim();
        return t.matches("\\d+(\\.\\d{1,2})?");
    }

    private static boolean looksLikeMerchant(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < 2 || t.length() > 40) return false;
        if (ignored(t)) return false;
        if (looksLikeAmount(t)) return false;
        // 单号/时间字段不是商户名
        if (t.contains("交易单号") || t.contains("商户单号") || t.contains("订单号")
                || t.contains("订单编号") || t.contains("交易订单号")
                || t.contains("支付时间") || t.contains("创建时间") || t.contains("付款时间")) {
            return false;
        }
        // 不要时间戳、纯英文按钮
        if (t.matches(".*\\d{4}[-/年]\\d{1,2}.*")) return false;
        return true;
    }

    /**
     * @param texts 页面上的文字，按出现顺序
     * @return 没金额或看起来不是支付页就返回 null
     */
    public static Hit parse(List<String> texts) {
        Hit hit = analyze(texts);
        if (hit == null || hit.cents <= 0) return null;
        return hit;
    }

    /**
     * 分析页面：金额未加载时也返回商户/交易号（cents 为 0），供结果页有限重试与
     * “金额未识别”诊断使用。旧 parse() 保持兼容：无金额返回 null。
     */
    public static Hit analyze(List<String> texts) {
        if (texts == null || texts.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (String t : texts) {
            if (t == null || t.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t.trim());
        }
        String page = sb.toString();
        if (page.isEmpty()) return null;
        long cents = Rules.findCents(page);

        Hit hit = new Hit();
        hit.cents = cents > 0 ? cents : 0;
        hit.page = page;
        hit.tradeNo = Rules.findTradeNo(page);
        hit.kind = screenKind(page);

        // 1) 标签后面那一句
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i) == null ? "" : texts.get(i).trim();
            if (t.isEmpty()) continue;
            for (String label : LABELS) {
                if (t.equals(label) || t.equals(label + "：") || t.equals(label + ":")) {
                    String next = nextValue(texts, i + 1);
                    if (looksLikeMerchant(next)) return hit(next, hit);
                } else if (t.startsWith(label + "：") || t.startsWith(label + ":")) {
                    String rest = t.substring(label.length() + 1).trim();
                    if (looksLikeMerchant(rest)) return hit(rest, hit);
                } else if (t.startsWith(label + " ")) {
                    String rest = t.substring(label.length()).trim();
                    if (looksLikeMerchant(rest)) return hit(rest, hit);
                }
            }
        }

        // 2) 没有标签：取金额附近那一条像商户的
        int amountIdx = -1;
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i);
            if (t == null) continue;
            if (Rules.findCents(t) == cents) {
                amountIdx = i;
                break;
            }
        }
        for (int offset = 1; offset <= 3 && amountIdx >= 0; offset++) {
            int after = amountIdx + offset;
            if (after < texts.size() && looksLikeMerchant(texts.get(after))) {
                return hit(texts.get(after).trim(), hit);
            }
            int before = amountIdx - offset;
            if (before >= 0 && looksLikeMerchant(texts.get(before))) {
                return hit(texts.get(before).trim(), hit);
            }
        }

        // 3) 实在没有：全页里挑第一条像商户的
        for (String t : texts) {
            if (looksLikeMerchant(t)) return hit(t.trim(), hit);
        }
        return hit;   // 商户为空，仍然返回金额
    }

    /** 支付结果页默认是支出；只有明确退款/收款成功才判收入，避免被“收款方”标签误导。 */
    static int screenKind(String page) {
        if (page == null) return 0;
        if (page.contains("退款成功") || page.contains("退款到账") || page.contains("已退款")
                || page.contains("收款成功") || page.contains("已收钱") || page.contains("二维码收款")) {
            return 1;
        }
        return 0;
    }

    private static String nextValue(List<String> texts, int from) {
        for (int i = from; i < texts.size(); i++) {
            String t = texts.get(i);
            if (t == null) continue;
            String s = t.trim();
            if (s.isEmpty()) continue;
            if (ignored(s)) continue;
            return s;
        }
        return "";
    }

    private static Hit hit(String merchant, Hit h) {
        h.merchant = merchant;
        return h;
    }
}
