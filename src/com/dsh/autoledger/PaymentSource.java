package com.dsh.autoledger;

/** Shared, conservative gate for live notifications and replay. No free-text package prefixes. */
public final class PaymentSource {
    private PaymentSource() {}
    public static boolean acceptsPackage(String pkg) {
        if (pkg == null) return false;
        switch (pkg) {
            case "com.tencent.mm":
            case "com.eg.android.AlipayGphone":
            case "com.unionpay":
            case "com.icbc":
            case "com.icbc.mobilebank":
            case "com.chinamworld.main":
            case "cmb.pb":
            case "com.bankcomm.Bankcomm":
            case "com.android.bankabc":
            case "com.chinamworld.bocmbci":
            case "com.spdbccc.app":
            case "com.pingan.paces.ccms":
            case "com.paypal.android.p2pmobile":
                return true;
            default: return false;
        }
    }
    public static boolean acceptsTitle(String pkg, String title, boolean chat) {
        if (!acceptsPackage(pkg)) return false;
        String t = title == null ? "" : title.trim();
        if ("com.tencent.mm".equals(pkg)) {
            // WeChat can classify service messages as CATEGORY_MESSAGE as well.
            return t.equals("微信支付") || t.equals("微信收款助手") || t.equals("微信支付凭证")
                    || t.equals("微信支付商家助手") || t.equals("WeChat Pay");
        }
        if (chat) return false;
        if ("com.eg.android.AlipayGphone".equals(pkg)) {
            return t.equals("支付宝") || t.equals("支付宝支付") || t.equals("Alipay")
                    || t.startsWith("支付成功") || t.startsWith("付款成功") || t.startsWith("收款成功")
                    || t.startsWith("交易提醒") || t.startsWith("账单通知") || t.startsWith("退款成功")
                    || t.startsWith("到账提醒") || t.startsWith("支付宝到账");
        }
        return true;
    }
}
