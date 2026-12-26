package com.dsh.autoledger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;

import java.util.Calendar;

/**
 * 预算提醒（A11）、自动记账/读屏确认通知、无障碍关闭提醒（A08）、通知渠道和
 * 运行状态所需的时间/结果记录。
 *
 * 所有通知使用新图标：small = ic_stat_book_mark，large = ic_notify_large（判空）。
 * 渠道保持不变（budget / capture / watch），不绕过用户对渠道/通知的选择。
 */
public class Notify {

    public static final String CH_BUDGET = "budget";
    public static final String CH_CAPTURE = "capture";
    public static final String CH_WATCH = "watch";
    public static final String K_CONFIRM = "confirm_notify";
    /** 无障碍被关时要不要发通知（默认开；无障碍本身是可选的，不想被提醒可以关掉） */
    public static final String K_A11Y_ALERT = "a11y_alert";
    private static final String K_A11Y_OFF = "a11y_off_notified";
    private static final String K_A11Y_WAS_ON = "a11y_was_on";
    private static final String K_A11Y_UNBIND_TS = "a11y_unbind_ts";

    // A08 v4 状态
    private static final String K_V4_PREFIX = "a11y_v4_";
    private static final String K_V4_WAS_ON = K_V4_PREFIX + "was_on";
    private static final String K_V4_OFF = K_V4_PREFIX + "off";
    private static final String K_V4_DELIVERED = K_V4_PREFIX + "delivered";
    private static final String K_V4_SUPPRESSED = K_V4_PREFIX + "suppressed";
    private static final String K_V4_ATTEMPTS = K_V4_PREFIX + "attempts";
    private static final String K_V4_OFF_TS = K_V4_PREFIX + "off_ts";
    private static final String K_V4_LAST_ATTEMPT = K_V4_PREFIX + "last_attempt";
    private static final String K_V4_LAST_BLOCK = K_V4_PREFIX + "last_block";
    private static final String K_V4_CORR = K_V4_PREFIX + "corr";
    private static final String K_V4_LAST_OPP = K_V4_PREFIX + "last_opportunity";
    private static final String K_BUDGET_OVER = "budget_over_state";
    private static final String K_BUDGET_OVER_AMT = "budget_over_amount";
    private static final String K_BUDGET_OVER_TS = "budget_over_ts";

    private static final int ID_BUDGET = 1001;
    private static final int ID_WATCH = 1002;

    /** A08 有限复核延迟（毫秒）：解绑后 0.6s / 2.5s / 6s 各确认一次，避免把暂时解绑误报为关闭。 */
    private static final long[] A11Y_RECHECK_MS = {600L, 2500L, 6000L};

    private static Handler sA11yHandler;

    static long monthStart(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.MONTH, offset);
        return c.getTimeInMillis();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(AutoStatus.PREF, Context.MODE_PRIVATE);
    }

    // ======================= 图标 / 渠道 =======================

    private static Bitmap largeIcon(Context c) {
        try {
            return BitmapFactory.decodeResource(c.getResources(), R.drawable.ic_notify_large);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 新通知图标：白色账本+对勾（ic_stat_book_mark）；大图标用新版蓝底账本位图，解码失败不设置。 */
    private static void applyIcons(Context c, Notification.Builder b) {
        b.setSmallIcon(R.drawable.ic_stat_book_mark);
        Bitmap big = largeIcon(c);
        if (big != null) {
            try {
                b.setLargeIcon(big);
            } catch (Throwable ignored) {
            }
        }
    }

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        // 始终以同一 ID 创建/更新：可更新名称与说明（旧版“按总支出比较”的说明会被替换），
        // 用户对重要性的选择由系统保留。渠道 ID 不变，不绕过用户选择。
        NotificationChannel ch = new NotificationChannel(CH_BUDGET, "预算提醒",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("按「月预算 + 月结余」计算，预算剩余为负（超限）时提醒");
        nm.createNotificationChannel(ch);
    }

    static void ensureCaptureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_CAPTURE) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_CAPTURE, "记账提示",
                NotificationManager.IMPORTANCE_LOW); // 静音，不打断，只在通知栏留一条
        ch.setDescription("自动新增一笔账后，提示它被归到哪个分类");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    static void ensureWatchChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_WATCH, "权限提醒",
                NotificationManager.IMPORTANCE_HIGH);   // 会弹横幅，关掉了必须让人当场看见
        ch.setDescription("小账的无障碍读屏被关闭时提醒；点击查看无障碍设置");
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
    }

    public static boolean canPost(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    // ======================= A11 预算提醒 =======================

    private static void cancelBudget(Context c, NotificationManager nm) {
        try {
            if (nm != null) nm.cancel(ID_BUDGET);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 记完一笔后调用：只检查当前自然月完整账本，按 BalanceMath 计算：
     *   月结余 = 收入 - 支出；预算剩余 = 月预算 + 月结余；剩余为负才超限。
     * 跨越超限边界只提醒一次；重复刷新不刷屏；恢复未超限（收入增加/预算提高）时
     * 撤销旧通知并复位，下次重新超限可再次提醒；历史月变动不影响当前月。
     * 仅在数据已提交后调用。
     */
    public static void checkBudget(Context c, Db db) {
        try {
            SharedPreferences p = prefs(c);
            long budget = p.getLong("budget_cents", 0L);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            boolean wasOver = p.getBoolean(K_BUDGET_OVER, false);
            long[] sums = db.sums(monthStart(0), monthStart(1));
            BudgetAlertLogic.Step step = BudgetAlertLogic.evaluate(budget, sums[1], sums[0], wasOver);
            if (budget <= 0 || step.action == BudgetAlertLogic.ACT_CLEAR) {
                cancelBudget(c, nm);
                if (wasOver) {
                    Db.get(c).diag(Diag.CH_BUDGET, Diag.APP_SELF, Diag.BUDGET_CLEARED, 0,
                            Diag.newCorr());
                    AutoStatusPage.notifyChanged();
                }
                p.edit().putBoolean(K_BUDGET_OVER, false)
                        .remove(K_BUDGET_OVER_AMT).remove(K_BUDGET_OVER_TS)
                        .remove("last_budget_alert").apply();
                return;
            }
            // 已处于超限状态：不再重复提醒（即使用户划掉了通知，也不在刷新时刷屏）。
            if (step.action != BudgetAlertLogic.ACT_ALERT) return;

            // 只依据已提交结果；发通知前检查权限/总开关/渠道，受阻不标记“已提醒”，
            // 下一个记账/刷新调用在权限恢复后可正常提醒一次。
            if (nm == null) return;
            ensureChannel(c);
            if (!canPost(c)) {
                Db.get(c).diag(Diag.CH_BUDGET, Diag.APP_SELF, Diag.BUDGET_BLOCKED, 0, Diag.newCorr());
                return;
            }
            if (!nm.areNotificationsEnabled()) {
                Db.get(c).diag(Diag.CH_BUDGET, Diag.APP_SELF, Diag.BUDGET_BLOCKED, 0, Diag.newCorr());
                return;
            }
            NotificationChannel ch = nm.getNotificationChannel(CH_BUDGET);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                Db.get(c).diag(Diag.CH_BUDGET, Diag.APP_SELF, Diag.BUDGET_BLOCKED, 0, Diag.newCorr());
                return;
            }

            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(c, CH_BUDGET);
            applyIcons(c, b);
            b.setContentTitle(step.title)
                    .setContentText(step.text)
                    .setStyle(new Notification.BigTextStyle().bigText(step.bigText))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(ID_BUDGET, b.build());
            p.edit().putBoolean(K_BUDGET_OVER, true)
                    .putLong(K_BUDGET_OVER_AMT, step.overAmount)
                    .putLong(K_BUDGET_OVER_TS, System.currentTimeMillis())
                    .apply();
            Db.get(c).diag(Diag.CH_BUDGET, Diag.APP_SELF, Diag.BUDGET_ALERT, 0, Diag.newCorr());
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
            // 提醒失败不影响记账
        }
    }

    // ======================= 记账提示 =======================

    /** 用户是否要「记账后提示」。 */
    public static boolean confirmEnabled(Context c) {
        try {
            return prefs(c).getBoolean(K_CONFIRM, true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 自动新增成功后发一条提示：这笔被分到了哪个分类。只在已提交的新增后调用。 */
    public static void confirmCapture(Context c, long ts, long cents, int kind,
                                      String merchant, String category) {
        try {
            if (!confirmEnabled(c) || !canPost(c)) return;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (!nm.areNotificationsEnabled()) return;
            ensureCaptureChannel(c);
            NotificationChannel ch = nm.getNotificationChannel(CH_CAPTURE);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return;

            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 1, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            String sign = kind == 0 ? "-" : "+";
            String title = "已将该笔支付记为「" + category + "」";
            String text = sign + "¥" + Ui.money(cents)
                    + (merchant == null || merchant.isEmpty() ? "" : " · " + merchant);

            Notification.Builder b = new Notification.Builder(c, CH_CAPTURE);
            applyIcons(c, b);
            b.setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setShowWhen(true)
                    .setWhen(ts)
                    .setContentIntent(pi);
            nm.notify((int) ((ts / 1000L) & 0x7fffffff), b.build());
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "confirmCapture failed: " + t, t);
        }
    }

    // ======================= A08 无障碍关闭提醒 =======================

    /** 用户是否要「无障碍被关时提醒」（默认开）。 */
    public static boolean a11yAlertEnabled(Context c) {
        try {
            return prefs(c).getBoolean(K_A11Y_ALERT, true);
        } catch (Throwable t) {
            return true;
        }
    }

    static boolean hasUsedReader(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean(K_V4_WAS_ON, false) || p.getBoolean(K_A11Y_WAS_ON, false)
                || p.getLong(K_V4_OFF_TS, 0L) > 0;
    }

    /** 读取系统无障碍设置里本应用是否勾选；读取失败返回 OBS_UNKNOWN（不当作关闭）。 */
    public static int a11yState(Context c) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (flat == null) return A11yAlertLogic.OBS_OFF;
            String a = c.getPackageName() + "/" + ScreenReaderService.class.getName();
            String b = c.getPackageName() + "/.ScreenReaderService";
            return (flat.contains(a) || flat.contains(b))
                    ? A11yAlertLogic.OBS_ON : A11yAlertLogic.OBS_OFF;
        } catch (Throwable t) {
            return A11yAlertLogic.OBS_UNKNOWN;
        }
    }

    /** A08 一次核对/投递的结果，供运行状态页和应用内兜底使用。 */
    public static final class A11ySync {
        public int observation = A11yAlertLogic.OBS_UNKNOWN;
        public int event = A11yAlertLogic.EV_NONE;
        public String block = "";
        public boolean delivered = false;
        public boolean pending = false;
        public boolean justDetected = false;
        public boolean restored = false;
        public boolean alertEnabled = true;
        public boolean episode = false;
        public boolean suppressed = false;
        public boolean attemptsExhausted = false;
        public int attempts = 0;
        public String corr = "";
        public String text = "";

        public boolean blocked() {
            return block != null && !block.isEmpty();
        }
    }

    private static Handler a11yHandler() {
        if (sA11yHandler == null) sA11yHandler = new Handler(Looper.getMainLooper());
        return sA11yHandler;
    }

    private static A11yAlertLogic.State loadA11y(Context c, SharedPreferences p) {
        A11yAlertLogic.State st = new A11yAlertLogic.State();
        st.alertEnabled = p.getBoolean(K_A11Y_ALERT, true);
        if (p.contains(K_V4_WAS_ON)) {
            st.wasOn = p.getBoolean(K_V4_WAS_ON, false);
            st.off = p.getBoolean(K_V4_OFF, false);
            st.delivered = p.getBoolean(K_V4_DELIVERED, false);
            st.suppressed = p.getBoolean(K_V4_SUPPRESSED, false);
            st.attempts = p.getInt(K_V4_ATTEMPTS, 0);
            st.offTs = p.getLong(K_V4_OFF_TS, 0);
            st.lastAttemptAt = p.getLong(K_V4_LAST_ATTEMPT, 0);
            st.lastBlock = p.getString(K_V4_LAST_BLOCK, "");
            st.corr = p.getString(K_V4_CORR, "");
            if (st.corr == null) st.corr = "";
        } else {
            // 从 v3 升级：继承“曾开启”；旧 a11y_off_notified 只有在旧通知仍在活动通知里时
            // 才算已送达，否则视为本次关闭尚未投递（首次核对会补发一次新文案）。
            st.wasOn = p.getBoolean(K_A11Y_WAS_ON, false);
            boolean legacy = p.getBoolean(K_A11Y_OFF, false);
            if (legacy) {
                boolean active = hasActiveWatch(c);
                st.delivered = active;
                st.off = active;
                if (active) st.wasOn = true;
            }
        }
        return st;
    }

    private static void saveA11y(Context c, SharedPreferences p, A11yAlertLogic.State st) {
        SharedPreferences.Editor ed = p.edit();
        ed.putBoolean(K_V4_WAS_ON, st.wasOn);
        ed.putBoolean(K_V4_OFF, st.off);
        ed.putBoolean(K_V4_DELIVERED, st.delivered);
        ed.putBoolean(K_V4_SUPPRESSED, st.suppressed);
        ed.putInt(K_V4_ATTEMPTS, st.attempts);
        ed.putLong(K_V4_OFF_TS, st.offTs);
        ed.putLong(K_V4_LAST_ATTEMPT, st.lastAttemptAt);
        ed.putString(K_V4_LAST_BLOCK, st.lastBlock == null ? "" : st.lastBlock);
        ed.putString(K_V4_CORR, st.corr == null ? "" : st.corr);
        // 兼容旧设置页的“上次发现被关闭”展示和旧逻辑读取
        ed.putBoolean(K_A11Y_WAS_ON, st.wasOn);
        ed.putBoolean(K_A11Y_OFF, st.off && st.delivered);
        ed.apply();
    }

    private static String corrOrNew(A11yAlertLogic.State st) {
        if (st != null && st.corr != null && !st.corr.isEmpty()) return st.corr;
        return Diag.newCorr();
    }

    private static boolean hasActiveWatch(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            StatusBarNotification[] active = nm.getActiveNotifications();
            if (active == null) return false;
            for (StatusBarNotification sbn : active) {
                if (sbn == null) continue;
                if (sbn.getId() == ID_WATCH && c.getPackageName().equals(sbn.getPackageName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void cancelWatch(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID_WATCH);
        } catch (Throwable ignored) {
        }
    }

    /** 只读检查当前阻断原因（不创建渠道、不写任何状态）。 */
    private static String blockReadOnly(Context c) {
        if (!canPost(c)) return A11yAlertLogic.BLOCK_NO_PERM;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return A11yAlertLogic.BLOCK_APP_OFF;
            NotificationChannel ch = nm.getNotificationChannel(CH_WATCH);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                return A11yAlertLogic.BLOCK_CHANNEL_OFF;
            }
        } catch (Throwable t) {
            return A11yAlertLogic.BLOCK_APP_OFF;
        }
        return "";
    }

    /** 检查阻断并确保渠道存在；返回 null 表示可以发。 */
    private static String a11yBlock(Context c) {
        if (!canPost(c)) return A11yAlertLogic.BLOCK_NO_PERM;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return A11yAlertLogic.BLOCK_APP_OFF;
        if (!nm.areNotificationsEnabled()) return A11yAlertLogic.BLOCK_APP_OFF;
        ensureWatchChannel(c);
        NotificationChannel ch = nm.getNotificationChannel(CH_WATCH);
        if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            return A11yAlertLogic.BLOCK_CHANNEL_OFF;
        }
        return null;
    }

    /**
     * 投递 A08 通知：先检查发通知权限 / 应用通知总开关 / 权限提醒渠道；受阻只记录原因，
     * 不标记送达。调用 notify() 后必须用 getActiveNotifications() 核对，不能仅凭
     * notify() 宣称送达；未核对到不标记 delivered，下次机会按退避重试（同一 ID 覆盖，不产生第二条）。
     */
    private static String tryDeliverA11y(Context c, SharedPreferences p, A11yAlertLogic.State st,
                                        long now, boolean forceGap) {
        boolean allow = A11yAlertLogic.canAttempt(st, now);
        // 用户从设置返回/重新检测/重试按钮属于明确机会：若上次是“被权限/渠道阻断”，
        // 不因 3 秒退避错过补发；未确认送达（NOT_VERIFIED）仍按退避与上限重试。
        if (!allow && forceGap && st.pending() && st.attempts < A11yAlertLogic.MAX_ATTEMPTS
                && st.lastBlock != null && !st.lastBlock.isEmpty()
                && !A11yAlertLogic.BLOCK_NOT_VERIFIED.equals(st.lastBlock)) {
            allow = true;
        }
        if (!allow) {
            return st.lastBlock == null ? "" : st.lastBlock;
        }
        String block = a11yBlock(c);
        if (block != null) {
            String prev = st.lastBlock == null ? "" : st.lastBlock;
            A11yAlertLogic.onBlocked(st, block, now);
            if (!block.equals(prev)) {
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SELF, A11yAlertLogic.blockDiagCode(block),
                        st.attempts, corrOrNew(st));
            }
            saveA11y(c, p, st);
            return block;
        }
        Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SELF, Diag.A11Y_NOTIFY_REQUEST,
                st.attempts + 1, corrOrNew(st));
        boolean posted = false;
        try {
            posted = postWatchNotification(c);
        } catch (Throwable t) {
            posted = false;
        }
        boolean active = posted && hasActiveWatch(c);
        A11yAlertLogic.onAttempted(st, active, now);
        Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SELF,
                active ? Diag.A11Y_NOTIFY_DELIVERED : Diag.A11Y_NOTIFY_UNVERIFIED,
                st.attempts, corrOrNew(st));
        saveA11y(c, p, st);
        return active ? null : A11yAlertLogic.BLOCK_NOT_VERIFIED;
    }

    /** 返回 true 表示调用了 notify()（不代表已送达；调用方必须核对活动通知）。 */
    private static boolean postWatchNotification(Context c) {
        ensureWatchChannel(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        Intent open = new Intent(c, MainActivity.class);
        open.setAction(AutoStatusPage.ACTION_A11Y_OFF_CLICK);
        open.putExtra(AutoStatusPage.EXTRA_A11Y_OFF_CLICK, true);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(c, CH_WATCH);
        applyIcons(c, b);
        b.setContentTitle("小账 · 无障碍被关闭")
                .setContentText("无障碍被关闭，点击此处查看")
                .setStyle(new Notification.BigTextStyle().bigText(
                        "自动读屏已暂停，部分支付可能漏记。点击查看无障碍设置。"))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setContentIntent(pi)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_HIGH);
        nm.notify(ID_WATCH, b.build());
        return true;
    }

    private static A11ySync a11ySync(Context c, String source, boolean force) {
        A11ySync r = new A11ySync();
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        if (!force) {
            long last = p.getLong(K_V4_LAST_OPP, 0);
            if (last > 0 && now - last < 1500) {
                return peekA11y(c);
            }
            p.edit().putLong(K_V4_LAST_OPP, now).apply();
        } else {
            p.edit().putLong(K_V4_LAST_OPP, now).apply();
        }

        r.alertEnabled = p.getBoolean(K_A11Y_ALERT, true);
        A11yAlertLogic.State st = loadA11y(c, p);
        st.alertEnabled = r.alertEnabled;
        int obs = a11yState(c);
        r.observation = obs;

        if (obs == A11yAlertLogic.OBS_ON) {
            String oldCorr = st.corr;
            boolean had = st.off || st.delivered || st.suppressed;
            int ev = A11yAlertLogic.onObserved(st, A11yAlertLogic.OBS_ON, now);
            r.event = ev;
            if (had) {
                cancelWatch(c);
                a11yHandler().removeCallbacksAndMessages(null);
                r.restored = true;
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_ON_RESTORED, 0,
                        oldCorr == null || oldCorr.isEmpty() ? Diag.newCorr() : oldCorr);
            }
            saveA11y(c, p, st);
            r.episode = false;
            r.pending = false;
            r.delivered = false;
            r.block = "";
            return r;
        }

        if (obs == A11yAlertLogic.OBS_OFF) {
            String oldCorr = st.corr;
            int ev = A11yAlertLogic.onObserved(st, A11yAlertLogic.OBS_OFF, now);
            r.event = ev;
            r.episode = st.off;
            r.alertEnabled = st.alertEnabled;
            if (ev == A11yAlertLogic.EV_DETECTED) {
                r.justDetected = true;
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_OFF_DETECTED, 0, st.corr);
            }
            saveA11y(c, p, st);
            if (st.pending()) {
                String block = tryDeliverA11y(c, p, st, now, force);
                saveA11y(c, p, st);
                r.pending = st.pending();
                r.delivered = st.delivered;
                r.suppressed = st.suppressed;
                r.attempts = st.attempts;
                r.attemptsExhausted = A11yAlertLogic.attemptsExhausted(st);
                r.corr = st.corr;
                if (r.pending) {
                    String b = st.lastBlock == null ? "" : st.lastBlock;
                    if (b.isEmpty() && block != null) b = block;
                    if (b.isEmpty()) b = blockReadOnly(c);
                    r.block = b;
                } else {
                    r.block = "";
                }
                return r;
            }
            r.pending = false;
            r.delivered = st.delivered;
            r.suppressed = st.suppressed;
            r.corr = st.corr;
            r.attempts = st.attempts;
            if (st.off && st.delivered) {
                r.block = "";
            }
            return r;
        }

        // 读取不到系统状态：不误报、不建立关闭 episode；保留已有状态等待下次机会。
        A11yAlertLogic.onObserved(st, A11yAlertLogic.OBS_UNKNOWN, now);
        saveA11y(c, p, st);
        r.pending = st.pending();
        r.delivered = st.delivered;
        r.episode = st.off;
        r.suppressed = st.suppressed;
        r.attempts = st.attempts;
        r.attemptsExhausted = A11yAlertLogic.attemptsExhausted(st);
        r.corr = st.corr;
        if (r.pending) {
            String b = st.lastBlock == null ? "" : st.lastBlock;
            if (b.isEmpty()) b = blockReadOnly(c);
            r.block = b;
        }
        return r;
    }

    /** 只读快照：给运行状态页用，不写状态、不投递、不记诊断。 */
    public static A11ySync peekA11y(Context c) {
        A11ySync r = new A11ySync();
        try {
            SharedPreferences p = prefs(c);
            r.alertEnabled = p.getBoolean(K_A11Y_ALERT, true);
            A11yAlertLogic.State st = loadA11y(c, p);
            st.alertEnabled = r.alertEnabled;
            r.observation = a11yState(c);
            r.episode = st.off;
            r.pending = st.pending();
            r.delivered = st.delivered;
            r.suppressed = st.suppressed;
            r.attempts = st.attempts;
            r.attemptsExhausted = A11yAlertLogic.attemptsExhausted(st);
            r.corr = st.corr == null ? "" : st.corr;
            if (!r.alertEnabled) {
                r.text = "已关闭（不提醒、不补发）";
            } else if (st.off && st.delivered) {
                r.text = hasActiveWatch(c) ? "已送达（系统通知栏可见）"
                        : "已送达（当前不在通知栏，可能已被划掉）";
            } else if (st.off && st.suppressed) {
                r.text = "已撤销（本次关闭不再补发）";
            } else if (r.pending) {
                String b = st.lastBlock == null ? "" : st.lastBlock;
                if (b.isEmpty()) b = blockReadOnly(c);
                if (b.isEmpty()) {
                    r.text = "待发送";
                } else if (A11yAlertLogic.BLOCK_NOT_VERIFIED.equals(b)) {
                    r.text = "未确认送达：" + A11yAlertLogic.blockText(b);
                } else {
                    r.text = "受阻：" + A11yAlertLogic.blockText(b);
                }
                r.block = b;
            } else if (r.observation == A11yAlertLogic.OBS_UNKNOWN) {
                r.text = "状态读取不到，待复核";
            } else if (r.observation == A11yAlertLogic.OBS_OFF && !st.wasOn) {
                r.text = "未开启过，不提醒";
            } else {
                r.text = "无需提醒";
            }
        } catch (Throwable t) {
            r.text = "状态读取失败";
        }
        return r;
    }

    /** 通知回调/服务连接等合法机会：节流后核对一次（用于进程被杀后下次获得执行机会时补核对）。 */
    public static A11ySync onA11yOpportunity(Context c, String source) {
        A11ySync r = null;
        try {
            r = a11ySync(c, source, false);
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
        }
        return r;
    }

    /** 不等节流立即核对（从系统设置返回/点击重新检测后的核对；不用于只读“重新检测”按钮）。 */
    public static A11ySync onA11yOpportunityNow(Context c, String source) {
        A11ySync r = null;
        try {
            r = a11ySync(c, source, true);
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
        }
        return r;
    }

    /**
     * 用户明确点击“重试发送”：清除退避（必要时重置已用尽的尝试次数），立即再核对/投递一次。
     * 只由应用内按钮调用，不用于后台自动轮询；同一关闭仍使用同一通知 ID，不会出现第二条。
     */
    public static A11ySync retryA11yNow(Context c) {
        try {
            SharedPreferences p = prefs(c);
            A11yAlertLogic.State st = loadA11y(c, p);
            if (st.pending()) {
                if (st.attempts >= A11yAlertLogic.MAX_ATTEMPTS
                        && A11yAlertLogic.BLOCK_NOT_VERIFIED.equals(st.lastBlock)) {
                    st.attempts = 0;
                }
                st.lastAttemptAt = 0;
                saveA11y(c, p, st);
            }
        } catch (Throwable ignored) {
        }
        return onA11yOpportunityNow(c, "user-retry");
    }

    /** 读屏服务已连接：无障碍当前肯定开启；撤销/复位旧的关闭提醒。不自动开启权限。 */
    public static void onA11yServiceConnected(Context c) {
        try {
            markA11yRestored(c, "service-connected");
        } catch (Throwable ignored) {
        }
    }

    private static void markA11yRestored(Context c, String source) {
        SharedPreferences p = prefs(c);
        A11yAlertLogic.State st = loadA11y(c, p);
        st.alertEnabled = p.getBoolean(K_A11Y_ALERT, true);
        String oldCorr = st.corr;
        long now = System.currentTimeMillis();
        int ev = A11yAlertLogic.onConnected(st, now);
        saveA11y(c, p, st);
        a11yHandler().removeCallbacksAndMessages(null);
        if (ev == A11yAlertLogic.EV_RESTORED || (oldCorr != null && !oldCorr.isEmpty())) {
            cancelWatch(c);
            Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_ON_RESTORED, 0,
                    oldCorr == null || oldCorr.isEmpty() ? Diag.newCorr() : oldCorr);
        }
        AutoStatusPage.notifyChanged();
    }

    /**
     * 旧接口：无障碍重新开启后调用。等价于“无障碍已恢复”，撤销旧提醒并复位。
     */
    public static void a11yBack(Context c) {
        try {
            markA11yRestored(c, "a11yBack");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读屏服务 onUnbind 时调用：不立刻断言“被关闭”，先做有限复核
     * （0.6s / 2.5s / 6s）。暂时解绑（设置里仍开启）、更新重连、读取不到状态都不误报。
     */
    public static void onA11yUnbind(Context c) {
        try {
            final Context app = c.getApplicationContext();
            long now = System.currentTimeMillis();
            SharedPreferences p = prefs(app);
            p.edit().putLong(K_A11Y_UNBIND_TS, now).apply();
            // 解绑时刻先记一条诊断并预生成本次关联号：之后 0.6s 复核确认关闭/投递/送达共用它，
            // 便于核对“从解绑（接近用户关闭）到通知可见”的实际耗时。只是记录，不据此直接发通知。
            A11yAlertLogic.State st = loadA11y(app, p);
            if (st.corr == null || st.corr.isEmpty()) st.corr = Diag.newCorr();
            saveA11y(app, p, st);
            Db.get(app).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_UNBIND, 0, st.corr);
            a11yHandler().removeCallbacksAndMessages(null);
            for (int i = 0; i < A11Y_RECHECK_MS.length; i++) {
                final int idx = i;
                final boolean last = (i == A11Y_RECHECK_MS.length - 1);
                a11yHandler().postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            a11yRecheck(app, idx, last);
                        } catch (Throwable ignored) {
                        }
                    }
                }, A11Y_RECHECK_MS[i]);
            }
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
        }
    }

    private static void a11yRecheck(Context c, int idx, boolean last) {
        A11ySync r = a11ySync(c, "unbind-recheck-" + idx, true);
        try {
            if (idx == 0 && r.observation == A11yAlertLogic.OBS_ON && !r.restored) {
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_UNBIND_STILL_ON, 0,
                        r.corr == null || r.corr.isEmpty() ? Diag.newCorr() : r.corr);
            }
            if (last && r.observation == A11yAlertLogic.OBS_UNKNOWN) {
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SYSTEM, Diag.A11Y_OFF_UNCONFIRMED, 0,
                        r.corr == null || r.corr.isEmpty() ? Diag.newCorr() : r.corr);
            }
        } catch (Throwable ignored) {
        }
        AutoStatusPage.notifyChanged();
    }

    /**
     * 旧接口：兼容旧 MainActivity/第三方调用。等价于立即获得一次核对机会
     * （是否提醒仍由状态机决定：仅曾开启且确认关闭才提醒）。
     */
    public static void a11yOff(Context c) {
        try {
            onA11yOpportunityNow(c, "legacy-a11yOff");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 用户关闭“无障碍关闭提醒”开关时调用：撤销已挂通知，并抑制当前关闭 episode，
     * 之后不补发；重新开启无障碍后复位。只改提醒，不自动开/关无障碍。
     */
    public static void cancelA11yOff(Context c) {
        try {
            SharedPreferences p = prefs(c);
            A11yAlertLogic.State st = loadA11y(c, p);
            String corr = corrOrNew(st);
            boolean had = st.off || st.delivered;
            long now = System.currentTimeMillis();
            int ev = A11yAlertLogic.onAlertSwitch(st, false, now);
            saveA11y(c, p, st);
            cancelWatch(c);
            a11yHandler().removeCallbacksAndMessages(null);
            if (ev == A11yAlertLogic.EV_SUPPRESSED || had) {
                Db.get(c).diag(Diag.CH_A11Y, Diag.APP_SELF, Diag.A11Y_NOTIFY_CANCELLED_SWITCH, 0, corr);
            }
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
        }
    }

    // ======================= 运行状态记录（A01/A02） =======================

    private static void putLong(Context c, String key, long ts) {
        try {
            prefs(c).edit().putLong(key, ts).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void putString(Context c, String key, String value) {
        try {
            prefs(c).edit().putString(key, value == null ? "" : value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static long statusLong(Context c, String key) {
        try {
            return prefs(c).getLong(key, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static String statusString(Context c, String key, String def) {
        try {
            String v = prefs(c).getString(key, def);
            return v == null ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    /** 外部通知回调到达（先更新时间，再过滤）。 */
    public static void recordNotifyCallback(Context c, long ts) {
        putLong(c, AutoStatus.K_NOTIFY_CB_TS, ts > 0 ? ts : System.currentTimeMillis());
        AutoStatusPage.notifyChanged();
    }

    /** 最近一条支付候选通知（普通通知不调用）。 */
    public static void recordPayCandidate(Context c, long ts) {
        putLong(c, AutoStatus.K_PAY_CAND_TS, ts > 0 ? ts : System.currentTimeMillis());
    }

    /** 最近通知处理结果：只给支付候选或“像支付但未命中”的通知调用，普通通知不覆盖。 */
    public static void recordNotifyResult(Context c, String code, long ts) {
        long at = ts > 0 ? ts : System.currentTimeMillis();
        prefs(c).edit().putString(AutoStatus.K_NOTIFY_RESULT, code == null ? "" : code)
                .putLong(AutoStatus.K_NOTIFY_RESULT_TS, at).apply();
        AutoStatusPage.notifyChanged();
    }

    /** 读屏：目标应用任意事件（含普通浏览）都更新时间；普通事件不记失败。 */
    public static void recordScreenTarget(Context c, long ts) {
        putLong(c, AutoStatus.K_SCREEN_TARGET_TS, ts > 0 ? ts : System.currentTimeMillis());
    }

    /** 读屏：确认的支付成功结果页（金额未加载也记）。 */
    public static void recordScreenSuccess(Context c, long ts) {
        putLong(c, AutoStatus.K_SCREEN_SUCCESS_TS, ts > 0 ? ts : System.currentTimeMillis());
        AutoStatusPage.notifyChanged();
    }

    /** 读屏：最近读屏结果（金额未识别/新增/补全/重复/待确认/失败等）。 */
    public static void recordScreenResult(Context c, String code, long ts) {
        long at = ts > 0 ? ts : System.currentTimeMillis();
        prefs(c).edit().putString(AutoStatus.K_SCREEN_RESULT, code == null ? "" : code)
                .putLong(AutoStatus.K_SCREEN_RESULT_TS, at).apply();
        AutoStatusPage.notifyChanged();
    }

    /** 最近自动新增：只在自动新增事务成功后调用（补全/跳过/失败/手动/导入不调用）。 */
    public static void recordAutoAdd(Context c, long ts, String channel) {
        long at = ts > 0 ? ts : System.currentTimeMillis();
        prefs(c).edit().putLong(AutoStatus.K_AUTO_ADD_TS, at)
                .putString(AutoStatus.K_AUTO_ADD_CH, channel == null ? "" : channel).apply();
        AutoStatusPage.notifyChanged();
    }

    /** 最近连接变化：通知已连接/通知断开/读屏已连接/读屏断开。 */
    public static void recordConnChange(Context c, String text, long ts) {
        long at = ts > 0 ? ts : System.currentTimeMillis();
        prefs(c).edit().putLong(AutoStatus.K_CONN_CHANGE_TS, at)
                .putString(AutoStatus.K_CONN_CHANGE_TEXT, text == null ? "" : text).apply();
        AutoStatusPage.notifyChanged();
    }

    // ======================= 权限读取 =======================

    /** 用户是否已授权「通知使用权」。 */
    public static boolean listenerEnabled(Context c) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_notification_listeners");
            return flat != null && flat.contains(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }
}
