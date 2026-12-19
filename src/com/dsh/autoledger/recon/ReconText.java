package com.dsh.autoledger.recon;

import com.dsh.autoledger.BalanceMath;
import com.dsh.autoledger.Csv;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 智能对账的文案、金额与标准化工具（纯 Java，桌面测试与 Android 共用）。
 * 不读取、不打印任何账单正文或交易号。
 */
public final class ReconText {

    private ReconText() {
    }

    // ---------------- 分组与动作 ----------------

    public static String groupLabel(int group) {
        switch (group) {
            case ReconRow.GROUP_MATCHED: return "已匹配";
            case ReconRow.GROUP_MISSING: return "疑似漏记";
            case ReconRow.GROUP_DUP: return "疑似重复";
            default: return "待核对";
        }
    }

    public static String groupHint(int group) {
        switch (group) {
            case ReconRow.GROUP_MATCHED: return "文件与账本已对应，或此前已处理";
            case ReconRow.GROUP_MISSING: return "文件有、账本没有，可补记";
            case ReconRow.GROUP_DUP: return "与文件内前面的行内容相同，默认不新增不删除";
            default: return "有候选但证据不足或存在冲突，交由你判断";
        }
    }

    public static String actionLabel(int action) {
        switch (action) {
            case ReconAction.ADD: return "补记";
            case ReconAction.LINK: return "关联已有记录";
            case ReconAction.ENRICH: return "仅补空白字段";
            case ReconAction.KEEP: return "保留为独立交易";
            case ReconAction.IGNORE: return "忽略";
            default: return "暂不处理";
        }
    }

    // ---------------- 排除/待核对原因 ----------------

    public static String reasonLabel(int code) {
        switch (code) {
            case Csv.RECON_MISSING_DATE: return "缺日期";
            case Csv.RECON_MISSING_AMOUNT: return "无金额";
            case Csv.RECON_REFUND_FULL: return "退款（整笔）";
            case Csv.RECON_REFUND_PARTIAL: return "退款（部分/不明确）";
            case Csv.RECON_CLOSED: return "关闭订单";
            case Csv.RECON_FAILED: return "交易失败";
            case Csv.RECON_CANCELLED: return "已撤销/取消";
            case Csv.RECON_UNPAID: return "未付款";
            case Csv.RECON_TRANSFER: return "转账/资金划转";
            case Csv.RECON_NON_FLOW: return "不计收支";
            case Csv.RECON_UNKNOWN_DIRECTION: return "方向不明";
            default: return "";
        }
    }

    /** 每类原因的「怎么处理」说明；预览范围里逐类展示。 */
    public static String reasonExplain(int code) {
        switch (code) {
            case Csv.RECON_MISSING_DATE:
                return "看不到交易时间，无法确认是否在账期内：不参与匹配与合计，请回原账单核对";
            case Csv.RECON_MISSING_AMOUNT:
                return "金额为空或无法解析：不参与匹配与合计，避免凭空落成支出";
            case Csv.RECON_REFUND_FULL:
                return "整笔退款，钱没有真正花出去：不参与消费对账";
            case Csv.RECON_REFUND_PARTIAL:
                return "部分退款或退款状态不明确：净额无法自动确认，单列核对，不计入合计，不直接落支出";
            case Csv.RECON_CLOSED:
                return "订单已关闭，没有实际付款：不参与对账";
            case Csv.RECON_FAILED:
                return "交易失败，没有实际付款：不参与对账";
            case Csv.RECON_CANCELLED:
                return "交易已撤销或取消，没有实际付款：不参与对账";
            case Csv.RECON_UNPAID:
                return "订单尚未付款：不参与对账";
            case Csv.RECON_TRANSFER:
                return "转账/提现/还款等资金划转不属于消费对账；如需记账请用普通导入或手动记账";
            case Csv.RECON_NON_FLOW:
                return "收/支为不计收支：不参与消费对账";
            case Csv.RECON_UNKNOWN_DIRECTION:
                return "收支方向无法判断：单列核对，不计入合计，不直接落成支出";
            default:
                return "";
        }
    }

    // ---------------- 来源 / 渠道 ----------------

    public static String sourceLabel(int source) {
        switch (source) {
            case 0: return "自动";
            case 1: return "手动";
            case 2: return "导入";
            default: return "其他";
        }
    }

    public static String channelLabel(String channel) {
        if ("wechat".equals(channel)) return "微信";
        if ("alipay".equals(channel)) return "支付宝";
        if ("generic".equals(channel)) return "通用";
        return "未知";
    }

    /** 账本记录可能来自哪个平台：csv: 前缀、recon| 前缀，或通知原文里的平台名；无法判断返回空串。 */
    public static String channelOfTxn(com.dsh.autoledger.Txn t) {
        if (t == null) return "";
        String raw = t.raw == null ? "" : t.raw;
        if (raw.startsWith("recon|")) {
            String[] parts = raw.split("\\|");
            if (parts.length > 1) {
                String c = parts[1];
                if ("wechat".equals(c) || "alipay".equals(c) || "generic".equals(c)) return c;
            }
        }
        if (raw.startsWith("csv:")) {
            if (raw.contains("微信")) return "wechat";
            if (raw.contains("支付宝")) return "alipay";
            return "generic";
        }
        if (raw.contains("微信")) return "wechat";
        if (raw.contains("支付宝")) return "alipay";
        return "";
    }

    /** 账本记录的来源说明（用于「账本独有项」标注，不当作错误）。 */
    public static String ledgerSourceNote(com.dsh.autoledger.Txn t, String fileChannel) {
        if (t == null) return "未知来源";
        String ch = channelOfTxn(t);
        String base;
        if (t.source == 0) base = "自动记账";
        else if (t.source == 1) base = "手动记账";
        else if (t.source == 2) base = "导入账单";
        else base = "其他来源";
        if ("wechat".equals(ch)) base += "（微信）";
        else if ("alipay".equals(ch)) base += "（支付宝）";
        else if ("generic".equals(ch)) base += "（通用账单）";
        if (ch.isEmpty()) {
            if (t.source == 1) base += "，可能是现金或其他平台";
            else base += "，渠道未知";
        } else if (!ch.equals(fileChannel) && !"generic".equals(ch)) {
            base += "，属其他平台";
        } else if (ch.equals(fileChannel)) {
            base += "，同来源但文件未列出";
        }
        return base;
    }

    // ---------------- 标准化 ----------------

    public static String normTradeNo(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != '\u3000') sb.append(c);
        }
        return sb.toString();
    }

    /** 商户标准化：去首尾空白、全角转半角、去空白与常见装饰符号、转小写；空返回空。 */
    public static String normMerchant(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\uFF01' && c <= '\uFF5E') c = (char) (c - 0xFEE0);
            if (c == '\u3000') c = ' ';
            if (Character.isWhitespace(c)) continue;
            if (c == '"' || c == '\'' || c == '“' || c == '”' || c == '‘' || c == '’') continue;
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    public static String normNote(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    // ---------------- 金额 / 时间 ----------------

    /** 带符号金额：支出 "-¥12.50"、收入 "+¥50.00"、零 "¥0.00"（与 BalanceMath.signedYuan 一致）。 */
    public static String signedAmount(long cents, int kind) {
        return BalanceMath.signedYuan(kind == 1 ? Math.abs(cents) : -Math.abs(cents));
    }

    /** 绝对值人民币："¥12.50"（收入/支出合计、新增金额等，不带正负号）。 */
    public static String yuan(long cents) {
        return BalanceMath.yuan(cents);
    }

    public static String time(long ts) {
        if (ts <= 0) return "时间缺失";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ts));
    }

    public static String day(long ts) {
        if (ts <= 0) return "—";
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ts));
    }

    public static String minute(long ts) {
        if (ts <= 0) return "时间缺失";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(ts));
    }

    /** 两个时间相差的简短描述，如 "0 秒" / "2 分 5 秒" / "1 小时 3 分"。 */
    public static String gap(long a, long b) {
        long d = Math.abs(a - b) / 1000L;
        if (d < 60) return d + " 秒";
        if (d < 3600) return (d / 60) + " 分 " + (d % 60) + " 秒";
        return (d / 3600) + " 小时 " + ((d % 3600) / 60) + " 分";
    }

    public static String moneySigned(long cents) {
        return BalanceMath.signedYuan(cents);
    }
}
