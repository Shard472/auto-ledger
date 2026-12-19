package com.dsh.autoledger;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 本地脱敏诊断（纯 Java，方便桌面单测）。
 *
 * 只保存固定字段：时间、通道、来源应用类别、原因码、重试次数、随机短关联号。
 * Entry 的构造入口会做白名单规范化，通知正文、界面文本、金额、商户、账号、
 * 密码、验证码、订单号等都无法进入；调用方只能传固定常量或已知类别。
 * 环形缓冲只保留最近 100 条，清空只影响诊断，不影响账本。
 */
public final class Diag {

    public static final int CAPACITY = 100;

    // ---------- 通道 ----------
    public static final String CH_NOTIFY = "通知";
    public static final String CH_SCREEN = "读屏";
    public static final String CH_RETRY = "重试";
    public static final String CH_BACKFILL = "补查";
    public static final String CH_SERVICE = "服务";
    public static final String CH_A11Y = "无障碍";
    public static final String CH_BUDGET = "预算";
    public static final String CH_USER = "用户";

    private static final String[] CHANNELS = {
            CH_NOTIFY, CH_SCREEN, CH_RETRY, CH_BACKFILL, CH_SERVICE, CH_A11Y, CH_BUDGET, CH_USER
    };

    // ---------- 来源应用类别（不记包名/账号） ----------
    public static final String APP_WECHAT = "微信";
    public static final String APP_ALIPAY = "支付宝";
    public static final String APP_SHOPPING = "购物";
    public static final String APP_BANK = "银行";
    public static final String APP_SYSTEM = "系统";
    public static final String APP_SELF = "本应用";
    public static final String APP_OTHER = "其他";

    private static final String[] APP_CATS = {
            APP_WECHAT, APP_ALIPAY, APP_SHOPPING, APP_BANK, APP_SYSTEM, APP_SELF, APP_OTHER
    };

    // ---------- 原因码（固定白名单；未知一律记为 UNDETERMINED） ----------
    public static final String UNDETERMINED = "UNDETERMINED";
    public static final String REPEAT_REVIEW="REPEAT_REVIEW", WEAK_REVIEW="WEAK_REVIEW",
        EVENT_MATCH="EVENT_MATCH", ORDER_MATCH="ORDER_MATCH", NEAR_MATCH="NEAR_MATCH";
    public static final String ADDED = "ADDED";
    public static final String ENRICHED = "ENRICHED";
    public static final String SUSPECT_DUPLICATE = "SUSPECT_DUPLICATE";
    public static final String PENDING = "PENDING";
    public static final String PENDING_DEFERRED = "PENDING_DEFERRED";
    public static final String PENDING_RESOLVED_NEW = "PENDING_RESOLVED_NEW";
    public static final String PENDING_RESOLVED_LINK = "PENDING_RESOLVED_LINK";
    public static final String WRITE_FAILED = "WRITE_FAILED";
    public static final String RULE_MISS = "RULE_MISS";
    public static final String UNREADABLE_CONTENT = "UNREADABLE_CONTENT";
    public static final String CANDIDATE = "CANDIDATE";
    public static final String SUCCESS_PAGE = "SUCCESS_PAGE";

    public static final String SERVICE_CONNECTED = "SERVICE_CONNECTED";
    public static final String SERVICE_DISCONNECTED = "SERVICE_DISCONNECTED";
    public static final String REBIND_REQUEST = "REBIND_REQUEST";
    public static final String REBIND_SUCCESS = "REBIND_SUCCESS";
    public static final String REBIND_CANCELLED = "REBIND_CANCELLED";
    public static final String REBIND_EXHAUSTED = "REBIND_EXHAUSTED";
    public static final String REBIND_SKIPPED_UNAUTHORIZED = "REBIND_SKIPPED_UNAUTHORIZED";
    public static final String REBIND_SKIPPED_NO_WINDOW = "REBIND_SKIPPED_NO_WINDOW";
    public static final String REBIND_UNSUPPORTED = "REBIND_UNSUPPORTED";

    public static final String BACKFILL_START = "BACKFILL_START";
    public static final String BACKFILL_DONE = "BACKFILL_DONE";
    public static final String BACKFILL_EMPTY = "BACKFILL_EMPTY";
    public static final String BACKFILL_FAILED = "BACKFILL_FAILED";
    public static final String BACKFILL_UNREADABLE = "BACKFILL_UNREADABLE";
    public static final String BACKFILL_AMBIGUOUS_TIME = "BACKFILL_AMBIGUOUS_TIME";

    public static final String WINDOW_UNREADABLE = "WINDOW_UNREADABLE";
    public static final String SUCCESS_SIGNAL_INSUFFICIENT = "SUCCESS_SIGNAL_INSUFFICIENT";
    public static final String AMOUNT_UNRECOGNIZED = "AMOUNT_UNRECOGNIZED";
    public static final String RETRY_SCHEDULED = "RETRY_SCHEDULED";
    public static final String RETRY_ATTEMPT = "RETRY_ATTEMPT";
    public static final String RETRY_CANCELLED = "RETRY_CANCELLED";
    public static final String RETRY_EXHAUSTED = "RETRY_EXHAUSTED";

    public static final String A11Y_OFF_DETECTED = "A11Y_OFF_DETECTED";
    public static final String A11Y_UNBIND = "A11Y_UNBIND";
    public static final String A11Y_ON_RESTORED = "A11Y_ON_RESTORED";
    public static final String A11Y_OFF_UNCONFIRMED = "A11Y_OFF_UNCONFIRMED";
    public static final String A11Y_UNBIND_STILL_ON = "A11Y_UNBIND_STILL_ON";
    public static final String A11Y_NOTIFY_REQUEST = "A11Y_NOTIFY_REQUEST";
    public static final String A11Y_NOTIFY_DELIVERED = "A11Y_NOTIFY_DELIVERED";
    public static final String A11Y_NOTIFY_UNVERIFIED = "A11Y_NOTIFY_UNVERIFIED";
    public static final String A11Y_NOTIFY_BLOCKED_NO_PERM = "A11Y_NOTIFY_BLOCKED_NO_PERM";
    public static final String A11Y_NOTIFY_BLOCKED_APP_OFF = "A11Y_NOTIFY_BLOCKED_APP_OFF";
    public static final String A11Y_NOTIFY_BLOCKED_CHANNEL_OFF = "A11Y_NOTIFY_BLOCKED_CHANNEL_OFF";
    public static final String A11Y_NOTIFY_CANCELLED_SWITCH = "A11Y_NOTIFY_CANCELLED_SWITCH";
    public static final String A11Y_NOTIFY_CANCELLED_RESTORED = "A11Y_NOTIFY_CANCELLED_RESTORED";

    public static final String BUDGET_ALERT = "BUDGET_ALERT";
    public static final String BUDGET_CLEARED = "BUDGET_CLEARED";
    public static final String BUDGET_BLOCKED = "BUDGET_BLOCKED";

    private static final String[][] CODE_LABELS = {
            {UNDETERMINED, "原因未定"},
            {REPEAT_REVIEW,"同渠道重复候选，需核对"},
            {WEAK_REVIEW,"跨渠道证据不足，需核对"},
            {EVENT_MATCH,"已匹配原事件"},
            {ORDER_MATCH,"已匹配交易号"},
            {NEAR_MATCH,"已匹配跨渠道唯一候选"},
            {ADDED, "新增成功"},
            {ENRICHED, "已补全"},
            {SUSPECT_DUPLICATE, "疑似重复"},
            {PENDING, "待确认"},
            {PENDING_DEFERRED, "暂不处理"},
            {PENDING_RESOLVED_NEW, "待确认保留为新账"},
            {PENDING_RESOLVED_LINK, "待确认关联已有账"},
            {WRITE_FAILED, "写入失败"},
            {RULE_MISS, "未命中规则"},
            {UNREADABLE_CONTENT, "内容不可读"},
            {CANDIDATE, "支付候选通知"},
            {SUCCESS_PAGE, "已确认支付成功页"},
            {SERVICE_CONNECTED, "服务已连接"},
            {SERVICE_DISCONNECTED, "服务已断开"},
            {REBIND_REQUEST, "请求重连"},
            {REBIND_SUCCESS, "重连成功"},
            {REBIND_CANCELLED, "重连已取消"},
            {REBIND_EXHAUSTED, "重连次数已用尽"},
            {REBIND_SKIPPED_UNAUTHORIZED, "未授权，不重连"},
            {REBIND_SKIPPED_NO_WINDOW, "无可信断线窗口，不补查"},
            {REBIND_UNSUPPORTED, "系统不支持或请求重连失败"},
            {BACKFILL_START, "开始补查"},
            {BACKFILL_DONE, "补查完成"},
            {BACKFILL_EMPTY, "补查无可补记录"},
            {BACKFILL_FAILED, "补查失败"},
            {BACKFILL_UNREADABLE, "补查遇到不可读通知"},
            {BACKFILL_AMBIGUOUS_TIME, "补查通知时间不可靠"},
            {WINDOW_UNREADABLE, "窗口不可读"},
            {SUCCESS_SIGNAL_INSUFFICIENT, "成功页信号不足"},
            {AMOUNT_UNRECOGNIZED, "金额未识别"},
            {RETRY_SCHEDULED, "已安排重试"},
            {RETRY_ATTEMPT, "重试一次"},
            {RETRY_CANCELLED, "重试已取消"},
            {RETRY_EXHAUSTED, "重试次数已用尽"},
            {A11Y_OFF_DETECTED, "检测到无障碍被关闭"},
            {A11Y_UNBIND, "读屏服务解绑（等待复核）"},
            {A11Y_ON_RESTORED, "无障碍已恢复"},
            {A11Y_OFF_UNCONFIRMED, "无障碍状态读取不到/待复核"},
            {A11Y_UNBIND_STILL_ON, "暂时解绑但无障碍仍开启"},
            {A11Y_NOTIFY_REQUEST, "请求发送关闭提醒"},
            {A11Y_NOTIFY_DELIVERED, "已确认提醒在活动通知中"},
            {A11Y_NOTIFY_UNVERIFIED, "已请求但未确认送达"},
            {A11Y_NOTIFY_BLOCKED_NO_PERM, "发通知权限未授予"},
            {A11Y_NOTIFY_BLOCKED_APP_OFF, "应用通知总开关已关闭"},
            {A11Y_NOTIFY_BLOCKED_CHANNEL_OFF, "权限提醒渠道已关闭"},
            {A11Y_NOTIFY_CANCELLED_SWITCH, "提醒开关关闭，撤销提醒"},
            {A11Y_NOTIFY_CANCELLED_RESTORED, "无障碍恢复，撤销提醒"},
            {BUDGET_ALERT, "预算超限提醒"},
            {BUDGET_CLEARED, "预算恢复未超限，撤销提醒"},
            {BUDGET_BLOCKED, "预算提醒受阻"}
    };

    private Diag() {
    }

    /** 一条脱敏诊断。字段固定；code 会按白名单归一化。 */
    public static final class Entry {
        public final long ts;
        public final String channel;
        public final String appCat;
        public final String code;
        public final int retry;
        public final String corr;

        private Entry(long ts, String channel, String appCat, String code, int retry, String corr) {
            this.ts = ts;
            this.channel = channel;
            this.appCat = appCat;
            this.code = code;
            this.retry = retry;
            this.corr = corr;
        }

        public String label() {
            return Diag.label(code);
        }

        public String timeText() {
            return Diag.time(ts);
        }
    }

    /** 构造一条诊断；任何未知内容都会被替换成固定值（不会落原文）。 */
    public static Entry entry(long ts, String channel, String appCat, String code, int retry, String corr) {
        String ch = safeChannel(channel);
        String app = safeCategory(appCat);
        String c = safeCode(code);
        int r = retry < 0 ? 0 : Math.min(retry, 99);
        String id = safeCorr(corr) ? corr : newCorr();
        return new Entry(ts, ch, app, c, r, id);
    }

    /** 固定通道白名单。 */
    public static String safeChannel(String channel) {
        if (channel != null) {
            for (String c : CHANNELS) if (c.equals(channel)) return c;
        }
        return CH_SERVICE;
    }

    /** 固定来源应用类别白名单。 */
    public static String safeCategory(String appCat) {
        if (appCat != null) {
            for (String c : APP_CATS) if (c.equals(appCat)) return c;
        }
        return APP_OTHER;
    }

    /** 固定原因码白名单；不是已知码就记为“原因未定”，避免把任意文本写进诊断。 */
    public static String safeCode(String code) {
        if (code != null) {
            for (String[] pair : CODE_LABELS) if (pair[0].equals(code)) return code;
        }
        return UNDETERMINED;
    }

    public static String label(String code) {
        String c = safeCode(code);
        for (String[] pair : CODE_LABELS) if (pair[0].equals(c)) return pair[1];
        return "原因未定";
    }

    /** 包名 -> 来源应用类别（固定映射；未识别的归“其他”）。 */
    public static String appCategory(String pkg) {
        if (pkg == null || pkg.isEmpty()) return APP_OTHER;
        if (pkg.startsWith("com.dsh.autoledger")) return APP_SELF;
        if (pkg.equals("com.tencent.mm")) return APP_WECHAT;
        if (pkg.equals("com.eg.android.AlipayGphone")) return APP_ALIPAY;
        if (pkg.equals("com.android.systemui") || pkg.startsWith("com.android.settings")
                || pkg.equals("android")) return APP_SYSTEM;
        if (pkg.equals("com.taobao.taobao") || pkg.equals("com.tmall.wireless")
                || pkg.equals("com.jingdong.app.mall") || pkg.equals("com.xunmeng.pinduoduo")
                || pkg.equals("com.taobao.idlefish") || pkg.equals("com.sankuai.meituan")
                || pkg.equals("com.ss.android.ugc.aweme") || pkg.equals("com.achievo.vipshop")
                || pkg.equals("com.suning.mobile.ebuy") || pkg.equals("com.taobao.trip")) {
            return APP_SHOPPING;
        }
        if (Rules.isKnownPaymentApp(pkg)) return APP_BANK;
        return APP_OTHER;
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] CORR_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();

    /** 随机短关联号：8 位大写字母/数字，用于把同一事件链路串起来；不含任何业务数据。 */
    public static String newCorr() {
        char[] buf = new char[8];
        for (int i = 0; i < buf.length; i++) {
            buf[i] = CORR_ALPHABET[RANDOM.nextInt(CORR_ALPHABET.length)];
        }
        return new String(buf);
    }

    public static boolean safeCorr(String corr) {
        if (corr == null || corr.length() < 6 || corr.length() > 12) return false;
        for (int i = 0; i < corr.length(); i++) {
            char ch = corr.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
            if (!ok) return false;
        }
        return true;
    }

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);

    /** 历史时间带年月日时分秒；0 表示暂无记录。 */
    public static String time(long ts) {
        if (ts <= 0) return "";
        return TIME_FMT.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()));
    }

    /** 最近 100 条环形缓冲（纯 Java，最新在前）。 */
    public static final class Ring {
        private final ArrayList<Entry> items = new ArrayList<Entry>(CAPACITY);

        /** 追加一条；超出 100 条时丢掉最旧的一条。 */
        public synchronized void add(Entry e) {
            if (e == null) return;
            if (items.size() >= CAPACITY) {
                items.remove(0);
            }
            items.add(e);
        }

        /** 最新在前，最多 limit 条。 */
        public synchronized List<Entry> newestFirst(int limit) {
            int n = Math.min(limit <= 0 ? CAPACITY : limit, items.size());
            List<Entry> out = new ArrayList<Entry>(n);
            for (int i = items.size() - 1; i >= items.size() - n; i--) {
                out.add(items.get(i));
            }
            return out;
        }

        public synchronized int size() {
            return items.size();
        }

        public synchronized void clear() {
            items.clear();
        }
    }
}
