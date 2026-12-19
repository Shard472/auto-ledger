package com.dsh.autoledger;

/**
 * A08 无障碍关闭提醒的状态机（纯 Java，可桌面单测）。
 *
 * 把“确认状态变化”和“投递”拆开：
 *  - 只有曾开启（wasOn）且确认当前关闭（obs=OFF）才建立一次关闭 episode；
 *  - 首次未开、暂时解绑仍开启、读不到状态、密码页不可读都不建立 episode；
 *  - 同一 episode 只投递一条；投递受阻只记原因，不标记已送达；权限恢复后可补发；
 *  - 无障碍恢复（obs=ON / 服务重连）撤销并复位；再次关闭可再发；
 *  - 用户关闭提醒开关 -> 撤销并抑制当前 episode，不补发；开关重新打开也不追溯旧关闭；
 *  - 服务重连不代表关闭，反而会复位尚未送达的旧 episode。
 *
 * Android 侧（Notify）负责读写偏好、发通知、检查活动通知和具体阻断原因。
 */
public final class A11yAlertLogic {

    private A11yAlertLogic() {
    }

    // ---------- 观测结果 ----------
    public static final int OBS_UNKNOWN = 0;
    public static final int OBS_ON = 1;
    public static final int OBS_OFF = 2;

    // ---------- 事件/返回值 ----------
    public static final int EV_NONE = 0;
    public static final int EV_DETECTED = 1;
    public static final int EV_NEED_DELIVERY = 2;
    public static final int EV_ALREADY_DELIVERED = 3;
    public static final int EV_RESTORED = 4;
    public static final int EV_SUPPRESSED = 5;
    public static final int EV_FIRST_NOT_ON = 6;
    public static final int EV_UNKNOWN = 7;

    // ---------- 投递结果 ----------
    public static final int BLOCK_NONE = 0;
    public static final String BLOCK_NO_PERM = "NO_POST_PERMISSION";
    public static final String BLOCK_APP_OFF = "APP_NOTIFICATIONS_OFF";
    public static final String BLOCK_CHANNEL_OFF = "CHANNEL_OFF";
    public static final String BLOCK_NOT_VERIFIED = "NOT_VERIFIED";

    public static final int MAX_ATTEMPTS = 3;
    public static final long UNVERIFIED_RETRY_GAP_MS = 2500L;
    public static final long BLOCKED_RECHECK_GAP_MS = 3000L;

    /** 需要持久化的状态；Android 侧逐字段存入 SharedPreferences。 */
    public static final class State {
        /** 曾开启过（来自本应用服务连接或系统设置读取）。 */
        public boolean wasOn = false;
        /** 当前关闭 episode 已确认（从开转关）。 */
        public boolean off = false;
        /** 本次关闭的提醒已确认送达（系统活动通知中存在）。 */
        public boolean delivered = false;
        /** 用户关闭提醒开关/主动撤销：当前关闭 episode 不再补发。 */
        public boolean suppressed = false;
        /** 用户是否开启"无障碍关闭提醒"（默认开）。 */
        public boolean alertEnabled = true;
        public int attempts = 0;
        public long offTs = 0;
        public long lastAttemptAt = 0;
        public String lastBlock = "";
        public String corr = "";
        public String lastObserved = "";

        public boolean pending() {
            return wasOn && off && !delivered && !suppressed && alertEnabled;
        }
    }

    /** 服务连接（说明无障碍当前是开启的）。 */
    public static int onConnected(State s, long now) {
        if (s == null) return EV_NONE;
        boolean hadEpisode = s.off || s.delivered || s.suppressed;
        s.wasOn = true;
        s.lastObserved = "ON";
        resetEpisode(s);
        return hadEpisode ? EV_RESTORED : EV_NONE;
    }

    /**
     * 观察系统设置里的无障碍开关：ON / OFF / UNKNOWN（读取失败）。
     * UNKNOWN 不改状态、不建立关闭 episode。
     */
    public static int onObserved(State s, int observation, long now) {
        if (s == null) return EV_NONE;
        if (observation == OBS_UNKNOWN) {
            s.lastObserved = "UNKNOWN";
            return EV_UNKNOWN;
        }
        if (observation == OBS_ON) {
            s.lastObserved = "ON";
            boolean hadEpisode = s.off || s.delivered || s.suppressed;
            s.wasOn = true;
            resetEpisode(s);
            return hadEpisode ? EV_RESTORED : EV_NONE;
        }
        // observation == OBS_OFF
        s.lastObserved = "OFF";
        if (!s.wasOn) return EV_FIRST_NOT_ON;      // 首次未开：不误报
        if (!s.alertEnabled) {
            // 提醒开关关闭期间发生的关闭：记为已抑制，之后重新打开开关也不追溯补发。
            if (!s.off) {
                s.off = true;
                s.offTs = now;
                s.delivered = false;
                s.attempts = 0;
                s.lastAttemptAt = 0;
                s.lastBlock = "";
                s.corr = Diag.newCorr();
            }
            s.suppressed = true;
            return EV_SUPPRESSED;
        }
        if (s.suppressed) return EV_SUPPRESSED;    // 用户关闭了提醒：不补发
        if (!s.off) {
            s.off = true;
            s.offTs = now;
            s.delivered = false;
            s.attempts = 0;
            s.lastAttemptAt = 0;
            s.lastBlock = "";
            // 若 onUnbind 已为本次解绑预生成关联号，则沿用，便于串起“解绑 -> 复核 -> 关闭 -> 投递”。
            if (s.corr == null || s.corr.isEmpty()) s.corr = Diag.newCorr();
            return EV_DETECTED;
        }
        if (s.delivered) return EV_ALREADY_DELIVERED;
        return EV_NEED_DELIVERY;
    }

    private static void resetEpisode(State s) {
        s.off = false;
        s.delivered = false;
        s.suppressed = false;
        s.attempts = 0;
        s.offTs = 0;
        s.lastAttemptAt = 0;
        s.lastBlock = "";
        s.corr = "";
    }

    /**
     * 提醒开关变化。关闭时撤销当前提醒并抑制本 episode，不补发；
     * 重新打开不追溯当前仍关闭的旧 episode（需等下次重新开启再关闭）。
     */
    public static int onAlertSwitch(State s, boolean enabled, long now) {
        if (s == null) return EV_NONE;
        s.alertEnabled = enabled;
        if (!enabled) {
            boolean had = s.off || s.delivered;
            if (s.off && s.wasOn) s.suppressed = true;
            s.delivered = false;
            s.lastBlock = "";
            return had ? EV_SUPPRESSED : EV_NONE;
        }
        return EV_NONE;
    }

    /** 记录一次投递受阻（未调用/未成功调用 notify）。不标记送达、不消耗 notify 次数。 */
    public static void onBlocked(State s, String blockCode, long now) {
        if (s == null) return;
        s.lastBlock = blockCode == null ? "" : blockCode;
        s.lastAttemptAt = now;
    }

    /** 记录一次 notify 调用；必须用活动通知核对结果，不能仅凭 notify() 宣称送达。 */
    public static int onAttempted(State s, boolean verifiedActive, long now) {
        if (s == null) return EV_NONE;
        s.attempts++;
        s.lastAttemptAt = now;
        if (verifiedActive) {
            s.delivered = true;
            s.lastBlock = "";
            return EV_ALREADY_DELIVERED;
        }
        s.lastBlock = BLOCK_NOT_VERIFIED;
        return EV_NEED_DELIVERY;
    }

    /** 现在是否应尝试投递（受尝试次数与退避限制）。 */
    public static boolean canAttempt(State s, long now) {
        if (s == null || !s.pending()) return false;
        if (s.attempts >= MAX_ATTEMPTS) return false;
        if (s.lastAttemptAt <= 0) return true;
        long gap = BLOCK_NOT_VERIFIED.equals(s.lastBlock)
                ? UNVERIFIED_RETRY_GAP_MS : BLOCKED_RECHECK_GAP_MS;
        return now - s.lastAttemptAt >= gap;
    }

    /** 是否处于“仍关闭、尚未送达”的待提醒状态（用于应用内兜底与诊断）。 */
    public static boolean pending(State s) {
        return s != null && s.pending();
    }

    /** 是否尝试次数已用尽（仍关闭但永远送不出去时需要提示用户）。 */
    public static boolean attemptsExhausted(State s) {
        return s != null && s.pending() && s.attempts >= MAX_ATTEMPTS;
    }

    /** 阻断原因 -> 给用户看的具体说明。 */
    public static String blockText(String blockCode) {
        if (BLOCK_NO_PERM.equals(blockCode)) {
            return "未授予小账“发送通知”权限，无障碍关闭提醒没有发出。";
        }
        if (BLOCK_APP_OFF.equals(blockCode)) {
            return "小账的应用通知总开关已关闭，无障碍关闭提醒没有发出。";
        }
        if (BLOCK_CHANNEL_OFF.equals(blockCode)) {
            return "“权限提醒”通知渠道被关闭，无障碍关闭提醒没有发出。";
        }
        if (BLOCK_NOT_VERIFIED.equals(blockCode)) {
            return "已请求发送提醒，但系统活动通知里没有找到它，未确认送达。";
        }
        return "无障碍关闭提醒尚未送达。";
    }

    /** 阻断原因 -> 诊断码。 */
    public static String blockDiagCode(String blockCode) {
        if (BLOCK_NO_PERM.equals(blockCode)) return Diag.A11Y_NOTIFY_BLOCKED_NO_PERM;
        if (BLOCK_APP_OFF.equals(blockCode)) return Diag.A11Y_NOTIFY_BLOCKED_APP_OFF;
        if (BLOCK_CHANNEL_OFF.equals(blockCode)) return Diag.A11Y_NOTIFY_BLOCKED_CHANNEL_OFF;
        return Diag.A11Y_NOTIFY_UNVERIFIED;
    }
}
