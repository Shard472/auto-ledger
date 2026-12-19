package com.dsh.autoledger;

/**
 * A01 运行状态的文案与纯格式化（不依赖 Android）。
 * 时间一律带年月日时分秒；未发生用“暂无记录”；连接状态只有
 * 已连接 / 未连接 / 待确认（服务尚未回调时），不沿用历史“已连接”。
 */
public final class AutoStatus {

    private AutoStatus() {
    }

    /** 进程内生命周期状态：0 待确认（尚未收到任何回调），1 已连接，2 未连接。 */
    public static final int STATE_UNKNOWN = 0;
    public static final int STATE_CONNECTED = 1;
    public static final int STATE_DISCONNECTED = 2;

    // ---------- SharedPreferences 键（app 文件；只存时间/固定结果码，不存原文） ----------
    public static final String PREF = "app";
    public static final String K_NOTIFY_CB_TS = "st_notify_cb_ts";
    public static final String K_PAY_CAND_TS = "st_pay_cand_ts";
    public static final String K_NOTIFY_RESULT = "st_notify_result";
    public static final String K_NOTIFY_RESULT_TS = "st_notify_result_ts";
    public static final String K_SCREEN_TARGET_TS = "st_screen_target_ts";
    public static final String K_SCREEN_SUCCESS_TS = "st_screen_success_ts";
    public static final String K_SCREEN_RESULT = "st_screen_result";
    public static final String K_SCREEN_RESULT_TS = "st_screen_result_ts";
    public static final String K_AUTO_ADD_TS = "st_auto_add_ts";
    public static final String K_AUTO_ADD_CH = "st_auto_add_ch";
    public static final String K_CONN_CHANGE_TS = "st_conn_change_ts";
    public static final String K_CONN_CHANGE_TEXT = "st_conn_change_text";

    public static final String NONE = "暂无记录";
    public static final String CONNECTED = "已连接";
    public static final String DISCONNECTED = "未连接";
    public static final String PENDING = "待确认";
    public static final String GRANTED = "已授权";
    public static final String NOT_GRANTED = "未授权";
    public static final String A11Y_ON = "已开启";
    public static final String A11Y_OFF = "未开启";

    public static String listenerStateText(int state) {
        if (state == STATE_CONNECTED) return CONNECTED;
        if (state == STATE_DISCONNECTED) return DISCONNECTED;
        return PENDING;
    }

    public static String a11yStateText(int state) {
        if (state == STATE_CONNECTED) return CONNECTED;
        if (state == STATE_DISCONNECTED) return DISCONNECTED;
        return PENDING;
    }

    /** 已授权但监听服务未连接时提示可能漏记；未授权时提示去设置。 */
    public static String listenerHint(boolean granted, int state) {
        if (!granted) {
            return "未授权：通知通道不可用。可点上方“通知读取权限”前往系统设置开启；拒绝通知权限不影响手动记账和账单导入。";
        }
        if (state == STATE_CONNECTED) return "";
        if (state == STATE_DISCONNECTED) {
            return "已授权但通知监听服务未连接，可能漏记。可点“重新检测”；仍不行请到系统“通知使用权”里重新开启小账。";
        }
        return "已授权，监听服务是否已连接待确认（服务尚未回调）。可点“重新检测”；若长时间仍未连接，请到系统“通知使用权”里重新开启。";
    }

    /** 无障碍权限与读屏服务分行展示；无用“读屏只能补全商户”之类不实描述。 */
    public static String a11yHint(boolean enabled, int state) {
        if (!enabled) {
            return "未开启：读屏通道不可用（通知通道仍可独立记账）。可点上方“无障碍权限”前往系统设置开启；拒绝不影响手动记账和账单导入。";
        }
        if (state == STATE_CONNECTED) return "";
        if (state == STATE_DISCONNECTED) {
            return "已开启但读屏服务未连接，读屏通道可能暂不可用。可点“重新检测”；仍不行请到系统无障碍里重新开启小账。";
        }
        return "已开启，读屏服务是否已连接待确认（服务尚未回调）。可点“重新检测”；若长时间仍未连接，请到系统无障碍里重新开启。";
    }

    /** 结果码 -> 运行状态页文案（固定白名单；未知一律“原因未定”）。 */
    public static String resultLabel(String code) {
        if (code == null) return "原因未定";
        if (Diag.ADDED.equals(code)) return "新增成功";
        if (Diag.ENRICHED.equals(code)) return "已补全";
        if (Diag.SUSPECT_DUPLICATE.equals(code)) return "疑似重复";
        if (Diag.PENDING.equals(code)) return "待确认";
        if (Diag.WRITE_FAILED.equals(code)) return "写入失败";
        if (Diag.RULE_MISS.equals(code)) return "未命中规则";
        if (Diag.AMOUNT_UNRECOGNIZED.equals(code)) return "金额未识别";
        if (Diag.RETRY_CANCELLED.equals(code)) return "重试已取消";
        if (Diag.RETRY_EXHAUSTED.equals(code)) return "重试次数已用尽";
        if (Diag.WINDOW_UNREADABLE.equals(code)) return "窗口不可读";
        if (Diag.SUCCESS_SIGNAL_INSUFFICIENT.equals(code)) return "成功页信号不足";
        if (Diag.UNREADABLE_CONTENT.equals(code)) return "内容不可读";
        if (Diag.REBIND_EXHAUSTED.equals(code)) return "重连次数已用尽";
        if (Diag.REBIND_CANCELLED.equals(code)) return "重连已取消";
        return "原因未定";
    }

    public static String timeOrNone(long ts) {
        return ts > 0 ? Diag.time(ts) : NONE;
    }

    /** 结果 + 时间；无记录返回“暂无记录”。 */
    public static String resultWithTime(String code, long ts) {
        if (ts <= 0 || code == null || code.isEmpty()) return NONE;
        return resultLabel(code) + " · " + Diag.time(ts);
    }

    /** 最近连接变化：时间 · 通知断开 / 读屏已连接。 */
    public static String connWithTime(long ts, String text) {
        if (ts <= 0 || text == null || text.isEmpty()) return NONE;
        String safe = text;
        if (safe.length() > 20) safe = safe.substring(0, 20);
        return Diag.time(ts) + " · " + safe;
    }

    /** 最近自动新增：时间 · 通道（通知/读屏/重试/补查）。 */
    public static String autoAddWithTime(long ts, String channel) {
        if (ts <= 0) return NONE;
        String ch = channel == null || channel.isEmpty() ? Diag.CH_NOTIFY : channel;
        return Diag.time(ts) + " · " + ch;
    }
}
