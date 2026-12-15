package com.dsh.autoledger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import java.util.Calendar;

/** 预算提醒 + 通知渠道。 */
public class Notify {

    public static final String CH_BUDGET = "budget";
    public static final String CH_CAPTURE = "capture";
    public static final String CH_WATCH = "watch";
    public static final String K_CONFIRM = "confirm_notify";
    /** 无障碍被关时要不要发通知（默认开；无障碍本身是可选的，不想被提醒可以关掉） */
    public static final String K_A11Y_ALERT = "a11y_alert";
    private static final String K_A11Y_OFF = "a11y_off_notified";
    private static final int ID_BUDGET = 1001;
    private static final int ID_WATCH = 1002;
    private static final long ALERT_GAP_MS = 6L * 3600L * 1000L; // 6 小时最多提醒一次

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

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_BUDGET) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_BUDGET, "预算提醒",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("当月支出超出预算时提醒");
        nm.createNotificationChannel(ch);
    }

    public static boolean canPost(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /** 记完一笔后调用：超预算就发一条本地通知。 */
    public static void checkBudget(Context c, Db db) {
        try {
            SharedPreferences p = c.getSharedPreferences("app", Context.MODE_PRIVATE);
            long budget = p.getLong("budget_cents", 0L);
            if (budget <= 0) return;
            long[] sums = db.sums(monthStart(0), monthStart(1));
            long net = sums[0] - sums[1];   // 预算看净支出：支出 − 收入
            if (net <= budget) return;
            long last = p.getLong("last_budget_alert", 0L);
            if (System.currentTimeMillis() - last < ALERT_GAP_MS) return;
            if (!canPost(c)) return;

            ensureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(c, CH_BUDGET);
            b.setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("本月净支出已超预算")
                    .setContentText("已超额 ¥" + Ui.money(net - budget)
                            + "（净支出 ¥" + Ui.money(net) + " / 预算 ¥" + Ui.money(budget) + "）")
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(ID_BUDGET, b.build());
            p.edit().putLong("last_budget_alert", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
            // 提醒失败不影响记账
        }
    }

    /** 用户是否要「记账后提示」。 */
    public static boolean confirmEnabled(Context c) {
        try {
            return c.getSharedPreferences("app", Context.MODE_PRIVATE)
                    .getBoolean(K_CONFIRM, true);
        } catch (Throwable t) {
            return true;
        }
    }

    static void ensureCaptureChannel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_CAPTURE) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_CAPTURE, "记账提示",
                NotificationManager.IMPORTANCE_LOW); // 静音，不打断，只在通知栏留一条
        ch.setDescription("自动识别到一笔支付后，提示它被归到哪个分类");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    /** 自动记账成功后发一条提示：这笔被分到了哪个分类。 */
    public static void confirmCapture(Context c, long ts, long cents, int kind,
                                      String merchant, String category) {
        try {
            if (!confirmEnabled(c) || !canPost(c)) return;
            ensureCaptureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE);

            String sign = kind == 0 ? "-" : "+";
            String title = "已将该笔支付记为「" + category + "」";
            String text = sign + "¥" + Ui.money(cents)
                    + (merchant == null || merchant.isEmpty() ? "" : " · " + merchant);

            Notification.Builder b = new Notification.Builder(c, CH_CAPTURE);
            b.setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title)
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

    static void ensureWatchChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_WATCH) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_WATCH, "权限提醒",
                NotificationManager.IMPORTANCE_HIGH);   // 会弹横幅，关掉了必须让人当场看见
        ch.setDescription("无障碍读屏被关闭时立刻提醒");
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
    }

    /** 用户是否要「无障碍被关时提醒」（默认开）。 */
    public static boolean a11yAlertEnabled(Context c) {
        try {
            return c.getSharedPreferences("app", Context.MODE_PRIVATE)
                    .getBoolean(K_A11Y_ALERT, true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 无障碍读屏被系统关闭时立刻发通知（横幅 + 声音/震动），点通知直接去无障碍设置。
     * 同一次关闭只提醒一次；重新开启后由 a11yBack() 清掉并允许下次再提醒。
     */
    public static void a11yOff(Context c) {
        try {
            if (!a11yAlertEnabled(c)) return;               // 用户关掉了这个提醒
            SharedPreferences p = c.getSharedPreferences("app", Context.MODE_PRIVATE);
            if (p.getBoolean(K_A11Y_OFF, false)) return;   // 已经提醒过，不刷屏
            if (!canPost(c)) return;                        // 没给通知权限就只能靠打开 App 时的 Toast
            ensureWatchChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent open = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = new Notification.Builder(c, CH_WATCH);
            b.setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("无障碍读屏被关闭了")
                    .setContentText("之后的支付可能漏记商户或漏账，点这里重新开启")
                    .setStyle(new Notification.BigTextStyle().bigText(
                            "无障碍读屏被系统关掉了：之后的支付可能漏记商户，甚至漏账。"
                                    + "点这里去「设置 → 无障碍」重新开启「小账」。"))
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(ID_WATCH, b.build());
            p.edit().putBoolean(K_A11Y_OFF, true).apply();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "a11yOff notify failed: " + t, t);
        }
    }

    /** 无障碍重新开启后调用：清掉提醒，并允许下次关闭时再提醒。 */
    public static void a11yBack(Context c) {
        try {
            c.getSharedPreferences("app", Context.MODE_PRIVATE).edit()
                    .putBoolean(K_A11Y_OFF, false).apply();
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID_WATCH);
        } catch (Throwable ignored) {
        }
    }

    /** 用户关掉「无障碍被关提醒」开关时调用：撤掉已经挂着的提醒并复位标志。 */
    public static void cancelA11yOff(Context c) {
        try {
            c.getSharedPreferences("app", Context.MODE_PRIVATE).edit()
                    .putBoolean(K_A11Y_OFF, false).apply();
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID_WATCH);
        } catch (Throwable ignored) {
        }
    }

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
