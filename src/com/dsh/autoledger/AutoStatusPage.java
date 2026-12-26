package com.dsh.autoledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * A01 运行状态页 + A02 诊断记录 + A05 待确认处理入口 + A08 通知点击/应用内兜底。
 *
 * 对 MainActivity 暴露的最小 API：
 *   AutoStatusPage.show(Activity)              // 打开/刷新运行状态（替代旧 showAutoStatusDialog）
 *   AutoStatusPage.onHostResume(Activity)      // onResume 调用：核对无障碍状态/处理通知点击/刷新弹窗
 *   AutoStatusPage.refreshIfShowing(Activity)  // 弹窗显示时刷新（从设置返回/重新检测后）
 *   AutoStatusPage.handleIntent(Activity, Intent) // A08 通知点击（onCreate/onNewIntent 均可）
 *
 * A08 通知点击：Intent action = ACTION_A11Y_OFF_CLICK，extra EXTRA_A11Y_OFF_CLICK = true。
 *
 * “重新检测”只读取权限、服务状态、记录和诊断，不重置权限、不伪造时间、不触发入账。
 */
public class AutoStatusPage {

    /** A08 通知点击 action。MainActivity 需在 onCreate/onNewIntent 把 Intent 交给 handleIntent。 */
    public static final String ACTION_A11Y_OFF_CLICK = "com.dsh.autoledger.action.A11Y_OFF_CLICK";
    public static final String EXTRA_A11Y_OFF_CLICK = "a11y_off_click";
    /** 可选：直接打开运行状态页。 */
    public static final String ACTION_OPEN_STATUS = "com.dsh.autoledger.action.OPEN_STATUS";

    private static final String HIDDEN_A11Y_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS";

    private static WeakReference<Activity> sHost;
    private static AlertDialog sDialog;
    /** 当前 sDialog 所属 Activity；多实例/测试路径下避免把旧实例的弹窗当成当前实例的。 */
    private static Activity sDialogActivity;
    private static FrameLayout sContainer;
    private static AlertDialog sDiagDialog;
    private static AlertDialog sPendingDialog;
    private static AlertDialog sBlockDialog;
    private static Activity sBlockHost;
    private static String sBlockDialogKey = "";
    private static boolean sRefreshing = false;

    private AutoStatusPage() {
    }

    public static boolean isShowing() {
        return sDialog != null && sDialog.isShowing();
    }

    // ======================= 运行状态（A01） =======================

    /** 打开运行状态；已打开则刷新。每次打开都重新读取真实权限/连接/记录，不缓存历史“已连接”。 */
    public static void show(final Activity a) {
        if (a == null || a.isFinishing()) return;
        sHost = new WeakReference<Activity>(a);
        if (sDialog != null && sDialog.isShowing()) {
            if (sDialogActivity == a) {
                refreshIfShowing(a);
                return;
            }
            // 旧实例（多实例/测试路径）的弹窗：先关闭再在当前实例新建，避免“点了没反应”。
            try {
                sDialog.dismiss();
            } catch (Throwable ignored) {
            }
            sDialog = null;
            sContainer = null;
            sDialogActivity = null;
        }
        sContainer = new FrameLayout(a);
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("自动记账运行状态");
        b.setView(sContainer);
        b.setNegativeButton("关闭", null);
        final AlertDialog d = b.create();
        styleDialog(a, d);
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (sDialog == d) {
                    sDialog = null;
                    sContainer = null;
                    sDialogActivity = null;
                }
            }
        });
        sDialog = d;
        sDialogActivity = a;
        d.show();
        refreshIfShowing(a);
    }

    /** 弹窗显示时重建内容；不显示时什么都不做（不写诊断、不触发核对）。 */
    public static void refreshIfShowing(final Activity a) {
        if (a == null || a.isFinishing()) return;
        if (sDialog == null || !sDialog.isShowing() || sContainer == null) return;
        if (sDialogActivity != a) return; // 弹窗不属于当前 Activity（旧实例尚未销毁）：不跨实例刷新
        if (sRefreshing) return;
        sRefreshing = true;
        try {
            sHost = new WeakReference<Activity>(a);
            sContainer.removeAllViews();
            sContainer.addView(buildStatusContent(a));
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "refresh status failed: " + t, t);
        } finally {
            sRefreshing = false;
        }
    }

    /** 服务/提醒状态变化时调用：弹窗正显示则刷新（主线程执行）。 */
    public static void notifyChanged() {
        Activity act = sDialogActivity;
        if (act == null && sHost != null) act = sHost.get();
        final Activity a = act;
        if (a == null) return;
        final Runnable r = new Runnable() {
            @Override
            public void run() {
                refreshIfShowing(a);
            }
        };
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) r.run();
            else a.runOnUiThread(r);
        } catch (Throwable ignored) {
        }
    }

    /**
     * onResume 调用（替代旧 checkA11yDropped）：
     *  1) 若 Intent 是 A08 通知点击，先处理（打开无障碍设置，失败回退运行状态）；
     *  2) 获得一次合法核对机会：检测无障碍是否仍关闭、权限是否恢复、是否可补发（会写状态/诊断）；
     *  3) 若仍受阻/未确认送达，显示应用内兜底与可点击设置入口；
     *  4) 刷新已打开的运行状态弹窗。
     */
    public static void onHostResume(final Activity a) {
        if (a == null || a.isFinishing()) return;
        sHost = new WeakReference<Activity>(a);
        if (sBlockHost != a) {
            sBlockHost = a;
            sBlockDialogKey = "";
        }
        try {
            handleIntent(a, a.getIntent());
        } catch (Throwable ignored) {
        }
        Notify.A11ySync r = null;
        try {
            r = Notify.onA11yOpportunityNow(a, "host-resume");
        } catch (Throwable ignored) {
        }
        refreshIfShowing(a);
        if (r == null) return;
        if (r.pending && (r.blocked() || r.attemptsExhausted)) {
            String key = (r.corr == null ? "" : r.corr) + "|" + r.block + "|" + r.attempts;
            if (!key.equals(sBlockDialogKey)) {
                sBlockDialogKey = key;
                showA11yBlockedDialog(a, r);
            }
        } else {
            sBlockDialogKey = "";
        }
    }

    /**
     * 处理 Intent：A08 通知点击优先打开本应用无障碍服务详情，不支持则系统无障碍设置，
     * 都打不开则回退到小账运行状态并说明手动路径。点击不会自动开启无障碍。
     */
    public static boolean handleIntent(final Activity a, Intent intent) {
        if (a == null || intent == null) return false;
        String action = intent.getAction();
        boolean a11yClick = ACTION_A11Y_OFF_CLICK.equals(action)
                || intent.getBooleanExtra(EXTRA_A11Y_OFF_CLICK, false);
        boolean openStatus = ACTION_OPEN_STATUS.equals(action);
        if (!a11yClick && !openStatus) return false;
        if (a11yClick) {
            intent.removeExtra(EXTRA_A11Y_OFF_CLICK);
            if (ACTION_A11Y_OFF_CLICK.equals(action)) intent.setAction(null);
        }
        if (ACTION_OPEN_STATUS.equals(action)) intent.setAction(null);
        sHost = new WeakReference<Activity>(a);
        if (openStatus) {
            show(a);
            return true;
        }
        boolean ok = openA11ySettingsForNotification(a);
        return ok;
    }

    private static boolean openA11ySettingsForNotification(final Activity a) {
        if (tryOpenA11yDetail(a)) return true;
        if (tryOpenSystemA11y(a)) return true;
        // 回退：打开小账运行状态，并说明手动路径
        try {
            show(a);
        } catch (Throwable ignored) {
        }
        Toast.makeText(a, "无法自动打开无障碍设置，请手动到：系统设置 → 无障碍 → 小账",
                Toast.LENGTH_LONG).show();
        return true;
    }

    private static boolean tryOpenA11yDetail(Activity a) {
        try {
            Intent i = new Intent(HIDDEN_A11Y_DETAILS);
            i.putExtra(Intent.EXTRA_COMPONENT_NAME,
                    new ComponentName(a.getPackageName(), ScreenReaderService.class.getName())
                            .flattenToString());
            a.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean tryOpenSystemA11y(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void openA11ySettings(final Activity a) {
        ReadingGuide.open(a, false);
    }

    static void launchReaderSettings(final Activity a) {
        if (tryOpenA11yDetail(a)) return;
        if (tryOpenSystemA11y(a)) return;
        Toast.makeText(a, "打不开无障碍设置，请手动到：系统设置 → 无障碍 → 小账",
                Toast.LENGTH_LONG).show();
    }

    private static void openListenerSettings(final Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(a, "打不开系统设置，请手动到：系统设置 → 通知 → 通知使用权",
                    Toast.LENGTH_LONG).show();
        }
    }

    private static void openAppNotificationSettings(final Activity a) {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName());
            a.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + a.getPackageName()));
            a.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        Toast.makeText(a, "打不开通知设置，请手动到：系统设置 → 应用 → 小账 → 通知",
                Toast.LENGTH_LONG).show();
    }

    private static void openChannelSettings(final Activity a) {
        try {
            Intent i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName());
            i.putExtra(Settings.EXTRA_CHANNEL_ID, Notify.CH_WATCH);
            a.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        openAppNotificationSettings(a);
    }

    // ======================= 运行状态内容 =======================

    private static View buildStatusContent(final Activity a) {
        ScrollView sv = new ScrollView(a);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, a, 6, 0, 6, 4);

        final boolean listenerGranted = Notify.listenerEnabled(a);
        // 同时读取服务 sConnected 与三态 sState：进程重启/服务未回调时为“待确认”，
        // 不沿用历史“已连接”。
        final int lState = LedgerService.sConnected ? AutoStatus.STATE_CONNECTED
                : (LedgerService.sState == AutoStatus.STATE_UNKNOWN
                ? AutoStatus.STATE_UNKNOWN : AutoStatus.STATE_DISCONNECTED);
        final int aState = ScreenReaderService.sConnected ? AutoStatus.STATE_CONNECTED
                : (ScreenReaderService.sState == AutoStatus.STATE_UNKNOWN
                ? AutoStatus.STATE_UNKNOWN : AutoStatus.STATE_DISCONNECTED);
        final boolean a11yEnabled = Notify.a11yState(a) == A11yAlertLogic.OBS_ON;
        final Notify.A11ySync aa = Notify.peekA11y(a);

        // ------- 通知 -------
        row(a, col, "通知读取权限", listenerGranted ? AutoStatus.GRANTED : AutoStatus.NOT_GRANTED,
                listenerGranted ? Ui.INC : Ui.EXP, true, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openListenerSettings(a);
                    }
                });
        row(a, col, "通知监听服务", AutoStatus.listenerStateText(lState),
                stateColor(lState, listenerGranted), lState != AutoStatus.STATE_CONNECTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openListenerSettings(a);
                    }
                });
        row(a, col, "最近外部通知回调",
                AutoStatus.timeOrNone(Notify.statusLong(a, AutoStatus.K_NOTIFY_CB_TS)),
                Ui.TEXT, false, null);
        row(a, col, "最近支付候选通知",
                AutoStatus.timeOrNone(Notify.statusLong(a, AutoStatus.K_PAY_CAND_TS)),
                Ui.TEXT, false, null);
        row(a, col, "最近通知处理结果",
                AutoStatus.resultWithTime(Notify.statusString(a, AutoStatus.K_NOTIFY_RESULT, ""),
                        Notify.statusLong(a, AutoStatus.K_NOTIFY_RESULT_TS)),
                Ui.TEXT, false, null);
        String lHint = AutoStatus.listenerHint(listenerGranted, lState);
        if (!lHint.isEmpty()) hint(a, col, lHint);

        col.addView(Ui.divider(a));

        // ------- 读屏 -------
        row(a, col, "无障碍权限", a11yEnabled ? AutoStatus.A11Y_ON : AutoStatus.A11Y_OFF,
                a11yEnabled ? Ui.INC : Ui.EXP, true, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openA11ySettings(a);
                    }
                });
        row(a, col, "无障碍读屏服务", AutoStatus.a11yStateText(aState),
                stateColor(aState, a11yEnabled), aState != AutoStatus.STATE_CONNECTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openA11ySettings(a);
                    }
                });
        row(a, col, "最近目标应用事件",
                AutoStatus.timeOrNone(Notify.statusLong(a, AutoStatus.K_SCREEN_TARGET_TS)),
                Ui.TEXT, false, null);
        row(a, col, "最近结果页识别成功",
                AutoStatus.timeOrNone(Notify.statusLong(a, AutoStatus.K_SCREEN_SUCCESS_TS)),
                Ui.TEXT, false, null);
        row(a, col, "最近读屏结果",
                AutoStatus.resultWithTime(Notify.statusString(a, AutoStatus.K_SCREEN_RESULT, ""),
                        Notify.statusLong(a, AutoStatus.K_SCREEN_RESULT_TS)),
                Ui.TEXT, false, null);
        String aHint = AutoStatus.a11yHint(a11yEnabled, aState);
        if (!aHint.isEmpty()) hint(a, col, aHint);

        col.addView(Ui.divider(a));

        // ------- 最近结果 -------
        row(a, col, "最近自动新增",
                AutoStatus.autoAddWithTime(Notify.statusLong(a, AutoStatus.K_AUTO_ADD_TS),
                        Notify.statusString(a, AutoStatus.K_AUTO_ADD_CH, "")),
                Ui.TEXT, false, null);
        row(a, col, "最近连接变化",
                AutoStatus.connWithTime(Notify.statusLong(a, AutoStatus.K_CONN_CHANGE_TS),
                        Notify.statusString(a, AutoStatus.K_CONN_CHANGE_TEXT, "")),
                Ui.TEXT, false, null);

        // ------- A08 提醒状态 -------
        section(a, col, "无障碍关闭提醒");
        blockRow(a, col, aa.text == null || aa.text.isEmpty() ? "暂无记录" : aa.text,
                aa.delivered ? Ui.INC : (aa.pending || aa.blocked() ? Ui.EXP : Ui.HINT),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (aa.pending || aa.blocked()) {
                            showA11yBlockedDialog(a, aa);
                        } else if (!a11yEnabled) {
                            openA11ySettings(a);
                        } else {
                            openAppNotificationSettings(a);
                        }
                    }
                });

        // ------- A05 待确认入口 -------
        final int open = Db.get(a).pendingOpenCount();
        final int deferred = Db.get(a).pendingDeferredCount();
        String pv;
        if (open > 0) {
            pv = open + " 条" + (deferred > 0 ? "（另 " + deferred + " 条已暂不处理）" : "");
        } else if (deferred > 0) {
            pv = "0 条（" + deferred + " 条已暂不处理）";
        } else {
            pv = "暂无";
        }
        row(a, col, "待确认记录", pv, open > 0 ? Ui.EXP : Ui.HINT, true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showPending(a);
                    }
                });

        hint(a, col,
                "通知通道读取支付通知并自动记账；读屏通道识别支付成功结果页，可补全商户/交易号，通知漏掉时也能补记。"
                        + "只在目标应用的结果页读取，不缓存页面原文，不截屏、不录屏。两条通道独立，关闭任一条另一条仍可工作；"
                        + "拒绝权限不影响手动记账和账单导入。");
        hint(a, col,
                "“重新检测”只读取当前权限、服务连接和记录，不重置权限、不伪造时间、不触发入账。"
                        + "进程重启后服务尚未回调时显示“待确认”，不会沿用历史“已连接”。");
        hint(a, col,
                "“最近自动新增”只在自动新增事务成功后更新；补全、跳过、失败、手动和导入不会刷新它。");
        hint(a, col,
                "补漏入口：点底部「＋」手动记一笔，或「＋ → 导入账单」用微信/支付宝账单补漏。"
                        + "两条通道都没有证据时只能提示“未捕获到可用记录”，不会据此认定已付款或新增零元账。");

        // ------- 按钮 -------
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(btns, a, 4, 10, 4, 4);
        TextView diagBtn = flatButton(a, "诊断记录");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = Ui.dp(a, 6);
        diagBtn.setLayoutParams(lp1);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDiagnostics(a);
            }
        });
        btns.addView(diagBtn);

        TextView recheck = flatButton(a, "重新检测");
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = Ui.dp(a, 6);
        recheck.setLayoutParams(lp2);
        recheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 只读：重建内容即重新读取当前权限/连接/记录；不调用写入或投递逻辑。
                refreshIfShowing(a);
                Toast.makeText(a, "已重新检测（只读，不会入账）", Toast.LENGTH_SHORT).show();
            }
        });
        btns.addView(recheck);
        col.addView(btns);

        sv.addView(col);
        return sv;
    }

    private static int stateColor(int state, boolean grantedOrEnabled) {
        if (state == AutoStatus.STATE_CONNECTED) return Ui.INC;
        if (state == AutoStatus.STATE_DISCONNECTED) return grantedOrEnabled ? Ui.EXP : Ui.HINT;
        return Ui.HINT;
    }

    private static void section(Activity a, LinearLayout col, String title) {
        TextView t = Ui.tv(a, title, 12, Ui.SUB, true);
        Ui.pad(t, a, 8, 10, 8, 2);
        col.addView(t);
    }

    private static void row(Activity a, LinearLayout col, String label, String value,
                            int valueColor, boolean clickable, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(Ui.dp(a, 44));
        Ui.pad(r, a, 8, 7, 8, 7);
        TextView l = Ui.tv(a, label, 13, Ui.SUB, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(l);
        String v = value == null || value.isEmpty() ? "暂无记录" : value;
        if (clickable) v = v + " ›";
        TextView rv = Ui.tv(a, v, 13, valueColor, true);
        rv.setGravity(Gravity.END);
        r.addView(rv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (clickable && click != null) {
            r.setClickable(true);
            r.setFocusable(true);
            r.setOnClickListener(click);
        }
        col.addView(r);
    }

    /** 长文本块（无障碍提醒状态等）：标题一行、内容可换行；可点击。 */
    private static void blockRow(Activity a, LinearLayout col, String value, int valueColor,
                                 View.OnClickListener click) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(r, a, 8, 7, 8, 7);
        TextView l = Ui.tv(a, "关闭提醒当前状态", 12, Ui.SUB, false);
        r.addView(l);
        TextView v = Ui.tv(a, (value == null || value.isEmpty() ? "暂无记录" : value) + " ›",
                13, valueColor, true);
        v.setLineSpacing(Ui.dp(a, 2), 1f);
        r.addView(v);
        if (click != null) {
            r.setClickable(true);
            r.setFocusable(true);
            r.setOnClickListener(click);
        }
        col.addView(r);
    }

    private static void hint(Activity a, LinearLayout col, String text) {
        TextView h = Ui.tv(a, text, 11, Ui.HINT, false);
        h.setLineSpacing(Ui.dp(a, 3), 1f);
        Ui.pad(h, a, 8, 3, 8, 7);
        col.addView(h);
    }

    private static TextView flatButton(Activity a, String text) {
        TextView t = Ui.tv(a, text, 14, Ui.ACC, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Ui.dp(a, 46));
        Ui.pad(t, a, 12, 10, 12, 10);
        t.setBackground(Ui.stroke(a, Ui.CARD2, Ui.LINE, 12));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    private static void styleDialog(Activity a, AlertDialog d) {
        try {
            if (d.getWindow() != null) {
                d.getWindow().setBackgroundDrawable(Ui.round(a, Ui.CARD, 18));
            }
        } catch (Throwable ignored) {
        }
    }

    // ======================= 诊断记录（A02） =======================

    /** 打开诊断记录弹窗；可清空（只删诊断，不动账本）。旧 rawlog 不在此页展示。 */
    public static void showDiagnostics(final Activity a) {
        if (a == null || a.isFinishing()) return;
        sHost = new WeakReference<Activity>(a);
        if (sDiagDialog != null && sDiagDialog.isShowing()) sDiagDialog.dismiss();
        final ScrollView sv = new ScrollView(a);
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("诊断记录");
        b.setView(sv);
        b.setPositiveButton("关闭", null);
        b.setNeutralButton("清空诊断", null);
        b.setNegativeButton("刷新", null);
        final AlertDialog d = b.create();
        styleDialog(a, d);
        sDiagDialog = d;
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (sDiagDialog == d) sDiagDialog = null;
            }
        });
        fillDiag(a, sv);
        d.show();
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Db.get(a).clearDiag();
                fillDiag(a, sv);
                Toast.makeText(a, "已清空诊断（账本未改动）", Toast.LENGTH_SHORT).show();
                AutoStatusPage.notifyChanged();
            }
        });
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fillDiag(a, sv);
            }
        });
    }

    private static void fillDiag(Activity a, ScrollView sv) {
        sv.removeAllViews();
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, a, 16, 6, 16, 6);
        List<Diag.Entry> list = Db.get(a).diagList(Diag.CAPACITY);
        TextView head = Ui.tv(a, "最近 " + list.size() + " / " + Diag.CAPACITY + " 条。"
                + "字段仅有时间、通道、来源应用类别、原因码、重试次数、随机短关联号；"
                + "不含通知正文、界面文本、金额、商户、账号、密码、验证码、订单号。"
                + "旧“最近抓到的通知”原文日志不是新诊断，不在此页展示；清空只删诊断，不动账本。",
                11, Ui.HINT, false);
        head.setLineSpacing(Ui.dp(a, 3), 1f);
        Ui.pad(head, a, 0, 2, 0, 8);
        col.addView(head);
        if (list.isEmpty()) {
            TextView empty = Ui.tv(a, "暂无诊断记录。", 12, Ui.SUB, false);
            Ui.pad(empty, a, 0, 8, 0, 8);
            col.addView(empty);
        } else {
            for (int i = 0; i < list.size(); i++) {
                Diag.Entry e = list.get(i);
                LinearLayout item = new LinearLayout(a);
                item.setOrientation(LinearLayout.VERTICAL);
                Ui.pad(item, a, 0, 6, 0, 6);
                item.addView(Ui.tv(a, e.timeText() + " · " + e.channel + " · " + e.appCat,
                        12, Ui.TEXT, false));
                item.addView(Ui.tv(a, e.code + " " + e.label() + " · 重试 " + e.retry
                        + " · 关联 " + e.corr, 11, Ui.SUB, false));
                col.addView(item);
                if (i < list.size() - 1) col.addView(Ui.divider(a));
            }
        }
        sv.addView(col);
    }

    // ======================= 待确认记录与处理（A05） =======================

    /**
     * 待确认记录与处理入口：运行状态 → “待确认记录”。每条可：
     * 保留为新账 / 关联已有账（补空字段，不改原账）/ 暂不处理（不写账，可重新打开）。
     */
    public static void showPending(final Activity a) {
        if (a == null || a.isFinishing()) return;
        sHost = new WeakReference<Activity>(a);
        if (sPendingDialog != null && sPendingDialog.isShowing()) sPendingDialog.dismiss();
        final List<AutoDedup.Pending> list = Db.get(a).pendingList(true);
        final ScrollView sv = new ScrollView(a);
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        int open = Db.get(a).pendingOpenCount();
        int deferred = Db.get(a).pendingDeferredCount();
        b.setTitle("待确认记录（待处理 " + open + " · 暂不处理 " + deferred + "）");
        b.setView(sv);
        b.setPositiveButton("关闭", null);
        final AlertDialog d = b.create();
        styleDialog(a, d);
        sPendingDialog = d;
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (sPendingDialog == d) sPendingDialog = null;
            }
        });
        fillPending(a, sv, list);
        d.show();
    }

    private static void fillPending(final Activity a, ScrollView sv,
                                    final List<AutoDedup.Pending> list) {
        sv.removeAllViews();
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, a, 16, 6, 16, 6);
        TextView head = Ui.tv(a, "弱匹配或冲突不会静默丢弃、不会改写原账，暂存到这里由你决定。"
                + "点一条记录选择：保留为新账 / 关联已有账 / 暂不处理。"
                + "“关联已有账”只补空白字段，不覆盖已有商户、分类、金额、方向、备注。",
                11, Ui.HINT, false);
        head.setLineSpacing(Ui.dp(a, 3), 1f);
        Ui.pad(head, a, 0, 2, 0, 8);
        col.addView(head);
        if (list.isEmpty()) {
            TextView empty = Ui.tv(a, "暂无待确认记录。", 12, Ui.SUB, false);
            Ui.pad(empty, a, 0, 8, 0, 8);
            col.addView(empty);
        } else {
            for (int i = 0; i < list.size(); i++) {
                final AutoDedup.Pending p = list.get(i);
                LinearLayout item = new LinearLayout(a);
                item.setOrientation(LinearLayout.VERTICAL);
                Ui.pad(item, a, 10, 9, 10, 9);
                item.setBackground(Ui.round(a, Ui.CARD2, 12));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = Ui.dp(a, 8);
                item.setLayoutParams(ilp);
                String status = p.deferred() ? "已暂不处理" : "待处理";
                item.addView(Ui.tv(a, "[" + status + "] " + AutoDedup.pendingReasonLabel(p.reason),
                        12, p.deferred() ? Ui.HINT : Ui.EXP, true));
                String merchant = p.merchant == null || p.merchant.isEmpty() ? "商户未识别" : p.merchant;
                item.addView(Ui.tv(a, Diag.time(p.ts) + " · " + (p.kind == 0 ? "支出" : "收入")
                        + " ¥" + Ui.money(p.cents) + " · " + merchant, 12, Ui.TEXT, false));
                String tail = (p.channel == null ? "" : p.channel)
                        + (p.appCat == null || p.appCat.isEmpty() ? "" : "/" + p.appCat)
                        + (p.tradeNo == null || p.tradeNo.isEmpty() ? "" : " · 交易号 " + p.tradeNo);
                item.addView(Ui.tv(a, tail + " · 点此处理 ›", 11, Ui.SUB, false));
                item.setClickable(true);
                item.setFocusable(true);
                item.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showPendingActions(a, p);
                    }
                });
                col.addView(item);
            }
        }
        sv.addView(col);
    }

    private static void showPendingActions(final Activity a, final AutoDedup.Pending p) {
        final String[] items = p.deferred()
                ? new String[]{"重新打开为待确认", "保留为新账", "关联已有账"}
                : new String[]{"保留为新账", "关联已有账", "暂不处理"};
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("处理待确认记录");
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String choice = items[which];
                if ("保留为新账".equals(choice)) {
                    resolveNew(a, p);
                } else if ("关联已有账".equals(choice)) {
                    chooseLinkTarget(a, p);
                } else if ("暂不处理".equals(choice)) {
                    boolean ok = Db.get(a).deferPending(p.id);
                    Db.get(a).diag(Diag.CH_USER, Diag.APP_SELF, Diag.PENDING_DEFERRED, 0, Diag.newCorr());
                    Toast.makeText(a, ok ? "已暂不处理（未入账，可在待确认记录里重新打开）"
                            : "记录状态已变化，请刷新后再试", Toast.LENGTH_LONG).show();
                    if (ok) a.sendBroadcast(new Intent(LedgerService.ACTION_REFRESH).setPackage(a.getPackageName()));
                    showPending(a);
                    AutoStatusPage.notifyChanged();
                } else if ("重新打开为待确认".equals(choice)) {
                    boolean ok = Db.get(a).reopenPending(p.id);
                    Toast.makeText(a, ok ? "已重新打开为待确认" : "记录状态已变化，请刷新后再试",
                            Toast.LENGTH_SHORT).show();
                    if (ok) a.sendBroadcast(new Intent(LedgerService.ACTION_REFRESH).setPackage(a.getPackageName()));
                    showPending(a);
                    AutoStatusPage.notifyChanged();
                }
            }
        });
        b.setNegativeButton("取消", null);
        AlertDialog d = b.create();
        styleDialog(a, d);
        d.show();
    }

    private static void resolveNew(final Activity a, final AutoDedup.Pending p) {
        AutoDedup.WriteResult r = Db.get(a).resolvePendingNew(p.id);
        handlePendingResult(a, r, p);
    }

    private static void chooseLinkTarget(final Activity a, final AutoDedup.Pending p) {
        final List<Txn> cands = Db.get(a).pendingCandidates(p, 8);
        if (cands.isEmpty()) {
            Toast.makeText(a, "附近没有同额同向的已有记录；可保留为新账或暂不处理",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final String[] items = new String[cands.size()];
        for (int i = 0; i < cands.size(); i++) {
            Txn t = cands.get(i);
            String m = t.merchant == null || t.merchant.isEmpty() ? "商户未识别" : t.merchant;
            items[i] = Diag.time(t.ts) + " · " + (t.kind == 0 ? "支出" : "收入")
                    + " ¥" + Ui.money(t.cents) + " · " + m + " · " + Txn.sourceName(t.source);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("关联到哪一笔已有账？");
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                long target = cands.get(which).id;
                AutoDedup.WriteResult r = Db.get(a).resolvePendingLink(p.id, target);
                handlePendingResult(a, r, p);
            }
        });
        b.setNegativeButton("取消", null);
        AlertDialog d = b.create();
        styleDialog(a, d);
        d.show();
    }

    private static void handlePendingResult(final Activity a, AutoDedup.WriteResult r,
                                            AutoDedup.Pending p) {
        Db db = Db.get(a);
        if (r == null) {
            Toast.makeText(a, "写入失败：没有返回结果，待确认记录仍在，可重试", Toast.LENGTH_LONG).show();
            showPending(a);
            return;
        }
        if (r.added()) {
            db.diag(Diag.CH_USER, Diag.APP_SELF, Diag.PENDING_RESOLVED_NEW, 0, Diag.newCorr());
            notePendingResolution(a, p, Diag.ADDED);
            // 用户确认“保留为新账”是自动捕获事件真正新增成功；更新最近自动新增（补全/关联不更新）。
            if (p != null) {
                Notify.recordAutoAdd(a, p.ts, p.channel);
            }
            Toast.makeText(a, "已保留为新账（同一事件重投不会重复新增）", Toast.LENGTH_LONG).show();
            afterPendingLedgerWrite(a);
        } else if (r.enriched()) {
            db.diag(Diag.CH_USER, Diag.APP_SELF, Diag.PENDING_RESOLVED_LINK, 0, Diag.newCorr());
            notePendingResolution(a, p, Diag.ENRICHED);
            Toast.makeText(a, "已关联到已有账：只补空白字段，未改原金额/商户/分类/备注",
                    Toast.LENGTH_LONG).show();
            afterPendingLedgerWrite(a);
        } else if (r.duplicate()) {
            db.diag(Diag.CH_USER, Diag.APP_SELF, Diag.SUSPECT_DUPLICATE, 0, Diag.newCorr());
            Toast.makeText(a, "该记录已处理过，本次未重复写入", Toast.LENGTH_LONG).show();
            showPending(a);
            AutoStatusPage.notifyChanged();
        } else if (r.failed()) {
            db.diag(Diag.CH_USER, Diag.APP_SELF, Diag.WRITE_FAILED, 0, Diag.newCorr());
            Toast.makeText(a, "写入失败，待确认记录仍在，可以重试", Toast.LENGTH_LONG).show();
            showPending(a);
            AutoStatusPage.notifyChanged();
        } else {
            Toast.makeText(a, "处理结果未定，待确认记录仍在，请重试", Toast.LENGTH_LONG).show();
            showPending(a);
            AutoStatusPage.notifyChanged();
        }
    }

    /** 用户处理待确认后，让“最近通知/读屏结果”同步反映处理结果（不刷新“最近自动新增”）。 */
    private static void notePendingResolution(Activity a, AutoDedup.Pending p, String code) {
        if (p == null) return;
        long now = System.currentTimeMillis();
        if (Diag.CH_SCREEN.equals(p.channel) || Diag.CH_RETRY.equals(p.channel)) {
            Notify.recordScreenResult(a, code, now);
        } else {
            Notify.recordNotifyResult(a, code, now);
        }
    }

    /** 待确认处理真正写账后：刷新界面 + 预算提醒只依据已提交结果。 */
    private static void afterPendingLedgerWrite(Activity a) {
        try {
            Notify.checkBudget(a, Db.get(a));
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(LedgerService.ACTION_REFRESH);
            i.setPackage(a.getPackageName());
            a.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
        showPending(a);
        AutoStatusPage.notifyChanged();
    }

    // ======================= A08 应用内兜底 =======================

    private static void showA11yBlockedDialog(final Activity a, final Notify.A11ySync r) {
        if (a == null || a.isFinishing() || r == null) return;
        if (sBlockDialog != null && sBlockDialog.isShowing()) sBlockDialog.dismiss();
        sBlockHost = a;
        final String block = r.block == null ? "" : r.block;
        sBlockDialogKey = (r.corr == null ? "" : r.corr) + "|" + block + "|" + r.attempts;
        StringBuilder sb = new StringBuilder();
        if (r.attemptsExhausted) {
            sb.append("本次无障碍关闭提醒已重试多次，仍未在系统活动通知中确认到。\n");
        }
        sb.append(A11yAlertLogic.blockText(block)).append("\n\n");
        boolean on = Notify.a11yState(a) == A11yAlertLogic.OBS_ON;
        sb.append("当前无障碍权限：").append(on ? "已开启" : "未开启")
                .append("；提醒开关：").append(Notify.a11yAlertEnabled(a) ? "开启" : "关闭").append("。\n");
        sb.append("小账不会自动开启无障碍，也不会反复索要权限；权限恢复后若仍处于关闭状态，会补发一次。"
                + "重新开启无障碍会撤销提醒，之后再次关闭可再提醒。\n");
        sb.append("手动路径：系统设置 → 无障碍 → 小账。");

        AlertDialog.Builder b = new AlertDialog.Builder(a);
        b.setTitle("无障碍关闭提醒未送达");
        b.setMessage(sb.toString());
        if (A11yAlertLogic.BLOCK_CHANNEL_OFF.equals(block)) {
            b.setPositiveButton("去权限提醒渠道", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    sBlockDialogKey = "";
                    openChannelSettings(a);
                }
            });
            b.setNeutralButton("打开无障碍设置", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    sBlockDialogKey = "";
                    openA11ySettings(a);
                }
            });
            b.setNegativeButton("关闭", null);
        } else if (A11yAlertLogic.BLOCK_NO_PERM.equals(block)
                || A11yAlertLogic.BLOCK_APP_OFF.equals(block)) {
            b.setPositiveButton("去通知设置", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    sBlockDialogKey = "";
                    openAppNotificationSettings(a);
                }
            });
            b.setNeutralButton("打开无障碍设置", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    sBlockDialogKey = "";
                    openA11ySettings(a);
                }
            });
            b.setNegativeButton("关闭", null);
        } else {
            b.setPositiveButton("重试发送", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    Notify.A11ySync r2 = Notify.retryA11yNow(a);
                    if (r2 != null && r2.delivered) {
                        sBlockDialogKey = "";
                        Toast.makeText(a, "已发送，并在系统活动通知中确认到", Toast.LENGTH_LONG).show();
                        refreshIfShowing(a);
                    } else if (r2 != null && r2.pending) {
                        sBlockDialogKey = (r2.corr == null ? "" : r2.corr) + "|" + r2.block
                                + "|" + r2.attempts;
                        showA11yBlockedDialog(a, r2);
                    } else {
                        sBlockDialogKey = "";
                        Toast.makeText(a, "已重新核对：当前无需提醒", Toast.LENGTH_SHORT).show();
                        refreshIfShowing(a);
                    }
                }
            });
            b.setNeutralButton("去通知设置", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    sBlockDialogKey = "";
                    openAppNotificationSettings(a);
                }
            });
            b.setNegativeButton("关闭", null);
        }
        final AlertDialog d = b.create();
        styleDialog(a, d);
        sBlockDialog = d;
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (sBlockDialog == d) sBlockDialog = null;
            }
        });
        d.show();
    }
}
