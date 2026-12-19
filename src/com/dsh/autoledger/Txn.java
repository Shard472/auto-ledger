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
    /** 物理来源（通知/读屏/导入/手动/截图），自动去重判断同通道/跨通道用；空表示旧记录按 source/raw 推断。 */
    public String origin = "";
    /** 来源应用类别（微信/支付宝/购物/银行/系统/本应用/其他，只用于本机匹配，不写诊断原文）。 */
    public String appCat = "";
    /** 账单里的稳定交易号（微信「交易单号」/ 支付宝「交易订单号」）；用于导入优先匹配 */
    public String tradeNo = "";
    /** 账单原件里自带的分类（支付宝「交易分类」），重算分类时要用它 */
    public String srcCat = "";
    /** 仅 OCR 临时对象使用：截图原文件摘要与稳定行号，写入 raw 供同图重导识别。 */
    public String ocrImage = "";
    public int ocrRow = -1;

    public static String sourceName(int s) {
        if (s == 0) return "自动";
        if (s == 1) return "手动";
        if (s == 2) return "导入";
        return "其他";
    }
}
