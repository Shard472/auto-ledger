package com.dsh.autoledger;

/** 一条账目。金额一律用「分」存，避免浮点误差。 */
public class Txn {
    public long id;
    public long ts;          // 发生时间，epoch 毫秒
    public long cents;       // 金额（分）
    public int kind;         // 0 = 支出, 1 = 收入
    public String category = "其他";
    public String merchant = "";
    public String note = "";
    public int source;       // 0 = 自动监听, 1 = 手动, 2 = 导入
    public String raw = "";
    /** 账单里的稳定交易号（微信「交易单号」/ 支付宝「交易订单号」）；用于导入优先匹配 */
    public String tradeNo = "";
    /** 账单原件里自带的分类（支付宝「交易分类」），重算分类时要用它 */
    public String srcCat = "";

    public static String sourceName(int s) {
        if (s == 0) return "自动";
        if (s == 1) return "手动";
        if (s == 2) return "导入";
        return "其他";
    }
}
