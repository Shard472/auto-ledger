package com.dsh.autoledger;

import java.util.List;

/**
 * A04 结果页有限重试状态机（纯 Java，可桌面单测）。
 *
 * 只在“已确认的支付成功结果页、金额节点尚未加载”时启动；首次识别后
 * 250 / 600 / 1200 ms 各重读一次，最多追加 3 次。单个结果页只有一个任务，
 * 事件风暴不重置上限。成功、页面切换、离开目标应用、锁屏、服务断开或
 * 用户关闭时取消；耗尽只记录原因，不猜测写账。
 */
public final class RetryPolicy {

    private RetryPolicy() {
    }

    public static final long[] RETRY_DELAYS_MS = {250L, 600L, 1200L};
    public static final int MAX_RETRIES = 3;
    /** 同一结果页结束后的冷却，防止同页事件风暴重新开任务。 */
    public static final long SAME_PAGE_COOLDOWN_MS = 15000L;

    // ---------- 页面类型 ----------
    public static final int PAGE_EMPTY = 0;
    public static final int PAGE_SUCCESS = 1;
    public static final int PAGE_PASSWORD = 2;
    public static final int PAGE_CAPTCHA = 3;
    public static final int PAGE_PENDING = 4;
    public static final int PAGE_FAILED = 5;
    public static final int PAGE_CANCELLED = 6;
    public static final int PAGE_ORDER_DETAIL = 7;
    public static final int PAGE_OTHER = 8;

    // ---------- 观察结果 ----------
    public static final int STEP_NONE = 0;
    public static final int STEP_STARTED = 1;
    public static final int STEP_WAIT = 2;
    public static final int STEP_RETRY_DUE = 3;
    public static final int STEP_SUCCESS = 4;
    public static final int STEP_CANCELLED = 5;
    public static final int STEP_EXHAUSTED = 6;

    // ---------- 停止原因（写诊断的固定原因码在 Diag；这里是内部原因） ----------
    public static final String STOP_SUCCESS = "SUCCESS";
    public static final String STOP_EXHAUSTED = "EXHAUSTED";
    public static final String STOP_PAGE_SWITCH = "PAGE_SWITCH";
    public static final String STOP_LEFT_APP = "LEFT_APP";
    public static final String STOP_LOCKED = "LOCKED";
    public static final String STOP_DISCONNECTED = "DISCONNECTED";
    public static final String STOP_USER_CLOSED = "USER_CLOSED";

    private static final String[] FAIL_WORDS = {
            "支付失败", "付款失败", "交易失败", "支付未成功", "付款未成功", "交易关闭", "订单关闭",
            "扣款失败", "付款未完成"
    };
    private static final String[] CANCEL_WORDS = {
            "已取消", "支付取消", "付款取消", "已撤销", "交易撤销", "取消支付"
    };
    private static final String[] PASSWORD_WORDS = {
            "安全键盘", "支付密码", "输入密码", "请输入密码", "密码输入", "指纹支付", "面容支付", "刷脸支付"
    };
    private static final String[] CAPTCHA_WORDS = {
            "验证码", "校验码", "短信验证", "动态码"
    };
    private static final String[] PENDING_WORDS = {
            "待支付", "待付款", "等待付款", "确认付款", "立即支付", "去支付", "继续支付", "未支付", "待确认支付"
    };
    private static final String[] SUCCESS_WORDS = {
            "支付成功", "付款成功", "支付完成", "付款完成", "交易成功", "已支付", "已付款"
    };
    private static final String[] DETAIL_HEADER = {
            "账单详情", "交易详情", "订单详情", "账单明细", "交易记录详情"
    };
    private static final String[] DETAIL_FIELDS = {
            "交易单号", "商户单号", "订单编号", "支付时间", "创建时间", "付款时间", "交易时间"
    };

    private static boolean any(String hay, String[] words) {
        if (hay == null) return false;
        for (String w : words) if (hay.contains(w)) return true;
        return false;
    }

    /**
     * 判断当前页面上下文。顺序很重要：
     * 失败/取消 > 密码/验证码/安全键盘 > 待支付 > 旧订单详情 > 成功 > 其他。
     * 旧订单详情即使出现“支付成功”也归 ORDER_DETAIL，不启动重试、不自动入账。
     */
    public static int classify(List<String> texts) {
        if (texts == null || texts.isEmpty()) return PAGE_EMPTY;
        StringBuilder sb = new StringBuilder();
        boolean anyText = false;
        for (String t : texts) {
            if (t == null || t.trim().isEmpty()) continue;
            anyText = true;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t.trim());
        }
        if (!anyText) return PAGE_EMPTY;
        String all = sb.toString();
        if (any(all, FAIL_WORDS)) return PAGE_FAILED;
        if (any(all, CANCEL_WORDS)) return PAGE_CANCELLED;
        if (any(all, PASSWORD_WORDS)) return PAGE_PASSWORD;
        if (any(all, CAPTCHA_WORDS)) return PAGE_CAPTCHA;
        if (any(all, PENDING_WORDS)) return PAGE_PENDING;

        boolean detail = false;
        boolean success = false;
        for (String t : texts) {
            if (t == null) continue;
            String s = t.trim();
            if (s.isEmpty()) continue;
            if (any(s, SUCCESS_WORDS)) success = true;
            if (s.startsWith("查看")) continue; // “查看账单详情 / 查看交易详情”按钮不算详情页
            for (String h : DETAIL_HEADER) {
                if (s.equals(h) || s.startsWith(h + " ") || s.startsWith(h + "（")
                        || s.startsWith(h + "(")) {
                    detail = true;
                }
            }
            if (any(s, DETAIL_FIELDS)) detail = true;
        }
        if (detail) return PAGE_ORDER_DETAIL;
        if (success) return PAGE_SUCCESS;
        return PAGE_OTHER;
    }

    /** 只有已确认的支付成功结果页允许启动重试。 */
    public static boolean retryAllowed(int pageKind) {
        return pageKind == PAGE_SUCCESS;
    }

    /** 一次观察。 */
    public static final class Observation {
        public String pkg = "";
        public int windowId = -1;
        public long now;
        public int pageKind = PAGE_OTHER;
        /** 完整页面解析结果：金额 > 0 表示已加载（即使页面分类不是成功页，也不会重试）。 */
        public long cents;
        public String merchant = "";
        /** 事件来自目标应用、未锁屏、服务仍连接。 */
        public boolean targetApp = true;
        public boolean locked = false;
        public boolean serviceConnected = true;
        /** 是否检测到进入新的结果页/窗口（TYPE_WINDOW_STATE_CHANGED 等）。 */
        public boolean newPage = false;
        /** 页面上下文标识（用于同页冷却；为空时按 pkg|window|merchant 生成）。 */
        public String pageKey = "";
    }

    /** 单个结果页的重试任务状态。 */
    public static final class Session {
        public boolean active = false;
        public boolean done = false;
        public String pkg = "";
        public int windowId = -1;
        public long pageStartTs = 0;
        public long firstSeenAt = 0;
        public long nextRetryAt = 0;
        public int retries = 0;
        public String merchant = "";
        public String pageKey = "";
        public String stopReason = "";
        /** 上一页结束信息，防同页风暴重开。 */
        public String lastPageKey = "";
        public long lastFinishedAt = 0;
        public String lastStopReason = "";

        public String contextKey() {
            if (pageKey != null && !pageKey.isEmpty()) return pageKey;
            return (pkg == null ? "" : pkg) + "|" + windowId + "|" + AutoDedup.normMerchant(merchant);
        }
    }

    public static final class Result {
        public int step = STEP_NONE;
        public int retries = 0;
        public String reason = "";
        public long pageStartTs = 0;
    }

    private static Result result(int step, int retries, String reason, long pageStartTs) {
        Result r = new Result();
        r.step = step;
        r.retries = retries;
        r.reason = reason;
        r.pageStartTs = pageStartTs;
        return r;
    }

    private static String keyOf(Observation o) {
        if (o.pageKey != null && !o.pageKey.isEmpty()) return o.pageKey;
        return (o.pkg == null ? "" : o.pkg) + "|" + o.windowId + "|" + AutoDedup.normMerchant(o.merchant);
    }

    private static void finish(Session s, String reason, long now, boolean success) {
        s.active = false;
        s.done = success;
        s.stopReason = reason;
        s.lastPageKey = s.contextKey();
        s.lastFinishedAt = now;
        s.lastStopReason = reason;
    }

    /**
     * 推进一步：返回 started / wait / retryDue / success / cancelled / exhausted。
     * 调用方在 retryDue 时重新读取当前窗口；若仍无金额，再以同一 now 调一次 observe
     * （次数已达 3 时会返回 exhausted）。
     */
    public static Result observe(Session s, Observation o) {
        Result r;
        if (s == null || o == null) return result(STEP_NONE, 0, "", 0);
        if (!s.active) {
            // 取消/成功/耗尽后的同页冷却：事件风暴不得重新开任务。
            String key = keyOf(o);
            if (o.newPage) {
                s.lastPageKey = "";
                s.lastFinishedAt = 0;
                s.lastStopReason = "";
            }
            boolean sameKey = !s.lastPageKey.isEmpty() && key.equals(s.lastPageKey);
            // 同一结果页一旦成功或耗尽，事件风暴/停留再久也不重开任务；换页（新 key/newPage）才可再开。
            boolean permanent = sameKey && (STOP_EXHAUSTED.equals(s.lastStopReason)
                    || STOP_SUCCESS.equals(s.lastStopReason));
            boolean cooling = sameKey
                    && (permanent || o.now - s.lastFinishedAt < SAME_PAGE_COOLDOWN_MS);
            if (!cooling && o.targetApp && !o.locked && o.serviceConnected
                    && retryAllowed(o.pageKind) && o.cents <= 0) {
                s.active = true;
                s.done = false;
                s.pkg = o.pkg == null ? "" : o.pkg;
                s.windowId = o.windowId;
                s.merchant = o.merchant == null ? "" : o.merchant;
                s.pageKey = key;
                s.pageStartTs = o.now;
                s.firstSeenAt = o.now;
                s.retries = 0;
                s.nextRetryAt = o.now + RETRY_DELAYS_MS[0];
                s.stopReason = "";
                return result(STEP_STARTED, 0, "", s.pageStartTs);
            }
            return result(STEP_NONE, s.retries, "", 0);
        }

        // 已激活任务：先校验上下文，再决定成功 / 重读 / 等待。
        if (!o.serviceConnected) {
            finish(s, STOP_DISCONNECTED, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_DISCONNECTED, s.pageStartTs);
        }
        if (o.locked) {
            finish(s, STOP_LOCKED, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_LOCKED, s.pageStartTs);
        }
        if (!o.targetApp) {
            finish(s, STOP_LEFT_APP, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_LEFT_APP, s.pageStartTs);
        }
        if (o.pageKind != PAGE_SUCCESS) {
            finish(s, STOP_PAGE_SWITCH, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_PAGE_SWITCH, s.pageStartTs);
        }
        if (s.windowId >= 0 && o.windowId >= 0 && s.windowId != o.windowId) {
            finish(s, STOP_PAGE_SWITCH, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_PAGE_SWITCH, s.pageStartTs);
        }
        if (o.newPage) {
            finish(s, STOP_PAGE_SWITCH, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_PAGE_SWITCH, s.pageStartTs);
        }
        if (AutoDedup.merchantConflict(s.merchant, o.merchant)) {
            finish(s, STOP_PAGE_SWITCH, o.now, false);
            return result(STEP_CANCELLED, s.retries, STOP_PAGE_SWITCH, s.pageStartTs);
        }
        if (o.cents > 0) {
            finish(s, STOP_SUCCESS, o.now, true);
            return result(STEP_SUCCESS, s.retries, STOP_SUCCESS, s.pageStartTs);
        }
        // 仍是成功页但金额未加载。
        if (s.retries >= MAX_RETRIES) {
            finish(s, STOP_EXHAUSTED, o.now, false);
            return result(STEP_EXHAUSTED, s.retries, STOP_EXHAUSTED, s.pageStartTs);
        }
        if (o.now >= s.nextRetryAt) {
            s.retries++;
            if (s.retries < MAX_RETRIES) {
                s.nextRetryAt = s.firstSeenAt + RETRY_DELAYS_MS[s.retries];
            } else {
                s.nextRetryAt = Long.MAX_VALUE;
            }
            return result(STEP_RETRY_DUE, s.retries, "", s.pageStartTs);
        }
        return result(STEP_WAIT, s.retries, "", s.pageStartTs);
    }

    /** 外部取消：离开/锁屏/服务断开/用户关闭（由服务在对应时机调用）。 */
    public static void cancel(Session s, String reason, long now) {
        if (s == null) return;
        if (!s.active && s.pageKey != null && s.pageKey.isEmpty()) return;
        if (s.active) {
            finish(s, reason == null ? STOP_USER_CLOSED : reason, now, false);
        }
    }
}
