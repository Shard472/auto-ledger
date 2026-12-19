package com.dsh.autoledger;

import com.dsh.autoledger.recon.ReconcileActivity;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.animation.ObjectAnimator;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.media.ExifInterface;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    private static final String PREF = "app";
    private static final String K_BUDGET = "budget_cents";
    private static final String K_DEDUP = "dedup_cross_app";
    private static final String K_DARK = "dark_mode";
    private static final String K_THEME_MODE = "theme_mode";
    private static final String K_SHOW_CHARACTER = "show_character";
    private static final String K_SHOW_BUBBLE = "show_bubble";
    private static final String K_CHAR_ANIM = "char_anim";

    private Db db;
    private FrameLayout content;
    private TextView[] tabs;
    private int tabIndex = 0;
    private int monthOffset = 0;

    /** 统计页周期：0 = 本月，1 = 本周，2 = 本年 */
    private int statsPeriod = 0;
    private int statsOffset = 0;
    /** 统计页标签：0 = 支出分类，1 = 收入分类，2 = 趋势 */
    private int statsTab = 0;
    boolean statsMerchantExpanded = false;
    boolean statsIncomeExpanded = false;
    /** 账单页周期：0 = 按天，1 = 按周 */
    private int listPeriod = 0;
    /** 统计页里展开的周（key = 周一的毫秒） */
    private final java.util.Set<String> expandedWeeks = new java.util.HashSet<String>();
    /** 列表/统计页当前滚动位置，重绘后要还原，否则一展开就跳回顶部 */
    private int lastScrollY = 0;
    private int pendingScrollY = -1;
    private final int[] tabScroll = new int[4];
    /** 账单页是否「全部收起」 */
    private boolean listCollapsedAll = false;
    /** 单独收起的日期（yyyy-MM-dd） */
    private final java.util.Set<String> collapsedDays = new java.util.HashSet<String>();
    /** 统计页里收起的分区 key */
    /** 当前列表里出现过的日期 key，供「全部收起」使用 */
    private final java.util.List<String> visibleDayKeys = new java.util.ArrayList<String>();

    /** 可折叠区块：body 显隐 + 箭头文字，原地切换不重建视图 */
    private static final class Fold {
        LinearLayout body;
        TextView chev;
        String key;
    }

        // 明细筛选状态
    private String detailQuery = "";
    private int detailKind = -1;             // -1 全部，0 支出，1 收入
    private String detailCategory = null;    // null 全部分类
    private String detailMerchant = null;    // null 不筛选；"" 未填写商户；其它为精确商户名
    private int detailSource = -1;           // -1 全部，0 自动，1 手动，2 导入
    private int detailTimeMode = 0;          // 0 当前月，1 近 7 天，2 近 30 天，3 全部，4 指定区间
    private long detailCustomFrom = 0;
    private long detailCustomTo = 0;
    private String detailCustomLabel = "";
    private boolean detailSearchOpen = false;
    private boolean detailReturnToStats = false;

    // 全屏「记一笔」草稿
    private Dialog entryDialog;
    private boolean entryDirty = false;
    private int entryKind = 0;
    private String entryAmount = "";
    private String entryCategory = "餐饮";
    private String entryMerchant = "";
    private String entryNote = "";
    private Calendar entryCal = Calendar.getInstance();
    private Txn entryExisting = null;
    private int entryTab = 0;                // 0 手动，1 截图，2 导入
    private TextView entryAmountView;
    private FrameLayout entryContainer;
    private ObjectAnimator charAnimator;

    private static final String[] TAB_NAMES = {"首页", "明细", "统计", "设置"};

    private static final int REQ_EXPORT = 101;
    private static final int REQ_IMPORT = 102;
    private static final int REQ_IMAGE = 103;
    private static final int REQ_NOTIF = 103;

    /** 监听服务记完一笔后广播，前台界面跟着刷新 */
    private final BroadcastReceiver refreshRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            renderTab();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        boolean dark = resolveDarkTheme();
        Ui.applyTheme(dark);
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        applyWindowTheme();
        db = Db.get(this);
        setContentView(buildShell());
        int tab = 0;
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", 0);
            monthOffset = savedInstanceState.getInt("monthOffset", 0);
            statsPeriod = savedInstanceState.getInt("statsPeriod", 0);
            statsOffset = savedInstanceState.getInt("statsOffset", 0);
            statsTab = savedInstanceState.getInt("statsTab", 0);
            listPeriod = savedInstanceState.getInt("listPeriod", 0);
            detailQuery = savedInstanceState.getString("detailQuery", "");
            detailKind = savedInstanceState.getInt("detailKind", -1);
            detailCategory = savedInstanceState.getString("detailCategory", null);
            detailSource = savedInstanceState.getInt("detailSource", -1);
            detailTimeMode = savedInstanceState.getInt("detailTimeMode", 0);
            detailCustomFrom = savedInstanceState.getLong("detailCustomFrom", 0);
            detailCustomTo = savedInstanceState.getLong("detailCustomTo", 0);
            detailCustomLabel = savedInstanceState.getString("detailCustomLabel", "");
            detailSearchOpen = savedInstanceState.getBoolean("detailSearchOpen", false);
            detailReturnToStats = savedInstanceState.getBoolean("detailReturnToStats", false);
        }
        switchTab(tab);
        AutoStatusPage.handleIntent(this, getIntent());
        askNotificationPermission();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tabIndex);
        out.putInt("monthOffset", monthOffset);
        out.putInt("statsPeriod", statsPeriod);
        out.putInt("statsOffset", statsOffset);
        out.putInt("statsTab", statsTab);
        out.putInt("listPeriod", listPeriod);
        out.putString("detailQuery", detailQuery);
        out.putInt("detailKind", detailKind);
        out.putString("detailCategory", detailCategory);
        out.putInt("detailSource", detailSource);
        out.putInt("detailTimeMode", detailTimeMode);
        out.putLong("detailCustomFrom", detailCustomFrom);
        out.putLong("detailCustomTo", detailCustomTo);
        out.putString("detailCustomLabel", detailCustomLabel);
        out.putBoolean("detailSearchOpen", detailSearchOpen);
        out.putBoolean("detailReturnToStats", detailReturnToStats);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        AutoStatusPage.handleIntent(this, intent);
    }

    @Override
    public void onBackPressed() {
        if (entryDialog != null && entryDialog.isShowing()) {
            closeEntry();
            return;
        }
        if (tabIndex == 1 && detailReturnToStats) {
            switchTab(2);
            return;
        }
        if (tabIndex == 1 && detailSearchOpen) {
            detailSearchOpen = false;
            renderTab();
            return;
        }
        super.onBackPressed();
    }

    private static final String THEME_SYSTEM = "system";
    private static final String THEME_LIGHT = "light";
    private static final String THEME_DARK = "dark";

    private boolean systemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private String themeMode() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String mode = sp.getString(K_THEME_MODE, null);
        if (THEME_DARK.equals(mode) || THEME_LIGHT.equals(mode) || THEME_SYSTEM.equals(mode)) {
            return mode;
        }
        // 老版本只有 dark_mode 布尔值：保留用户的显式选择；没有设置过就跟随系统
        if (sp.contains(K_DARK)) return sp.getBoolean(K_DARK, true) ? THEME_DARK : THEME_LIGHT;
        return THEME_SYSTEM;
    }

    private boolean resolveDarkTheme() {
        String mode = themeMode();
        if (THEME_DARK.equals(mode)) return true;
        if (THEME_LIGHT.equals(mode)) return false;
        return systemDark();
    }

    /** 状态栏 / 导航栏 / 窗口底色跟着主题走 */
    private void applyWindowTheme() {
        try {
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(Ui.BG);
            if (Build.VERSION.SDK_INT >= 26) {
                getWindow().setNavigationBarDividerColor(Ui.BG);
            }
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            int lightStatus = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            int lightNav = 0x00000010;   // SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            if (Ui.isDark()) {
                flags &= ~lightStatus;
                flags &= ~lightNav;
            } else {
                flags |= lightStatus;
                flags |= lightNav;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().getDecorView().setBackgroundColor(Ui.BG);
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "applyWindowTheme failed: " + t, t);
        }
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
            if (sp.getBoolean("notif_perm_asked", false)) return;
            try {
                sp.edit().putBoolean("notif_perm_asked", true).apply();
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sounds.resume(this);
        IntentFilter f = new IntentFilter(LedgerService.ACTION_REFRESH);
        try {
            // Android 13+ 动态注册非系统广播必须声明导出标志，否则直接抛异常
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(refreshRx, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(refreshRx, f);
            }
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "register refresh receiver failed", t);
        }
        // A08：处理通知点击、无障碍状态核对/补发/兜底，并刷新已打开的运行状态页
        AutoStatusPage.onHostResume(this);
        renderTab();
        LanCompanion.offer(this,null);
    }

    @Override
    protected void onPause() {
        if(handoff!=null){
            if(handoff.getParent() instanceof ViewGroup)((ViewGroup)handoff.getParent()).removeView(handoff);
            handoff=null;
        }
        fish.pause();
        sounds.pause();
        super.onPause();
        try {
            unregisterReceiver(refreshRx);
        } catch (Throwable ignored) {
        }
    }

    int dp(float v) {
        return Ui.dp(this, v);
    }

    // ---------------- 外壳 ----------------

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        content = new FrameLayout(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(content, clp);

        View topLine = new View(this);
        topLine.setBackgroundColor(Ui.LINE);
        root.addView(topLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.CARD);
        Ui.pad(bar, this, 10, 6, 10, 6);
        tabs = new TextView[TAB_NAMES.length];

        bar.addView(bottomTab(0, "首页"));
        bar.addView(bottomTab(1, "明细"));

        FrameLayout plusCell = new FrameLayout(this);
        plusCell.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView plus = Ui.tv(this, "+", 28, Ui.ON_PRIMARY, false);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(Ui.round(this, Ui.PRIMARY, 28));
        plus.setElevation(dp(4));
        plus.setContentDescription("记一笔");
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(56), dp(56),
                Gravity.CENTER);
        plus.setLayoutParams(plp);
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEntry(null);
            }
        });
        plusCell.addView(plus);
        bar.addView(plusCell);

        bar.addView(bottomTab(2, "统计"));
        bar.addView(bottomTab(3, "设置"));
        root.addView(bar);
        return root;
    }

    private TextView bottomTab(final int idx, String label) {
        TextView t = Ui.tv(this, label, 12, Ui.SUB, false);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48));
        Ui.pad(t, this, 0, 10, 0, 10);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
        t.setLayoutParams(lp);
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (idx == 2 && tabIndex == 2) return;
                switchTab(idx);
            }
        });
        tabs[idx] = t;
        return t;
    }

    private void switchTab(int idx) {
        if (idx < 0 || idx >= TAB_NAMES.length) return;
        if (tabIndex == 1 && idx != 1) detailReturnToStats = false;
        if (tabIndex >= 0 && tabIndex < tabScroll.length) tabScroll[tabIndex] = lastScrollY;
        tabIndex = idx;
        lastScrollY = tabScroll[idx];
        pendingScrollY = lastScrollY;
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] == null) continue;
            boolean on = i == idx;
            tabs[i].setTextColor(on ? Ui.ACC : Ui.SUB);
            tabs[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            tabs[i].setBackground(on ? Ui.round(this, Ui.SELECTED, 14) : null);
        }
        renderTab();
    }

    private void renderTab() {
        if (content == null) return;
        stopCharAnimation();
        content.removeAllViews();
        View v;
        if (tabIndex == 0) v = buildHome();
        else if (tabIndex == 1) v = buildDetails();
        else if (tabIndex == 2) v = buildStatsV2();
        else v = buildSettingsV2();
        content.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ---------------- 月份工具 ----------------

    private static Calendar monthCal(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.MONTH, offset);
        return c;
    }

    private long monthFrom(int offset) {
        return monthCal(offset).getTimeInMillis();
    }

    private long monthTo(int offset) {
        return monthCal(offset + 1).getTimeInMillis();
    }

    private String dayLabel(long ts) {
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(ts);
        String base = new SimpleDateFormat("M 月 d 日 EEE", Locale.CHINA).format(new Date(ts));
        if (now.get(Calendar.YEAR) != then.get(Calendar.YEAR)) {
            base = new SimpleDateFormat("yyyy 年 M 月 d 日", Locale.CHINA).format(new Date(ts));
        }
        if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) {
            base = "今天 · " + base;
        }
        return base;
    }

    private String timeLabel(long ts) {
        return new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(ts));
    }

    private String fullTime(long ts) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(ts));
    }

    // ---------------- 月份切换条 ----------------

    private void attachScrollMemory(final ScrollView sv) {        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int x, int y, int oldX, int oldY) {
                lastScrollY = y;
            }
        });
        if (pendingScrollY >= 0) {
            final int target = pendingScrollY;
            pendingScrollY = -1;
            sv.post(new Runnable() {
                @Override
                public void run() {
                    sv.scrollTo(0, target);
                }
            });
        }
    }

    /** 原位重绘（展开/折叠等），保持滚动位置 */
    private void renderKeepScroll() {
        pendingScrollY = lastScrollY;
        renderTab();
    }

    private void buildGroups(LinearLayout col, List<Txn> list, boolean weekly) {
        Map<String, String> keyToLabel = new LinkedHashMap<String, String>();
        Map<String, long[]> sums = new LinkedHashMap<String, long[]>();
        for (Txn t : list) {
            String k = weekly ? weekKey(t.ts) : dayKey(t.ts);
            if (!keyToLabel.containsKey(k)) {
                keyToLabel.put(k, weekly ? weekLabel(t.ts) : dayLabel(t.ts));
                sums.put(k, new long[]{0, 0});
            }
            long[] s = sums.get(k);
            if (t.kind == 0) s[0] += t.cents;
            else s[1] += t.cents;
        }
        visibleDayKeys.clear();
        visibleDayKeys.addAll(keyToLabel.keySet());

        String lastKey = null;
        LinearLayout card = null;
        LinearLayout body = null;
        boolean firstInGroup = true;
        for (final Txn t : list) {
            String k = weekly ? weekKey(t.ts) : dayKey(t.ts);
            if (!k.equals(lastKey)) {
                if (card != null) col.addView(card);
                card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(Ui.round(this, Ui.CARD, 18));
                LinearLayout.LayoutParams clp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.bottomMargin = dp(12);
                card.setLayoutParams(clp);

                final boolean folded = listCollapsedAll || collapsedDays.contains(k);
                final Fold fold = new Fold();
                fold.key = k;
                View header = groupHeader(keyToLabel.get(k), sums.get(k), folded);
                fold.chev = (TextView) header.getTag();
                body = new LinearLayout(this);
                body.setOrientation(LinearLayout.VERTICAL);
                body.setVisibility(folded ? View.GONE : View.VISIBLE);
                fold.body = body;

                header.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean visible = fold.body.getVisibility() == View.VISIBLE;
                        fold.body.setVisibility(visible ? View.GONE : View.VISIBLE);
                        setGroupChev(fold.chev, !visible);
                        if (visible) collapsedDays.add(fold.key);
                        else collapsedDays.remove(fold.key);
                        listCollapsedAll = false;
                    }
                });

                card.addView(header);
                card.addView(body);
                lastKey = k;
                firstInGroup = true;
            }
            if (!firstInGroup) body.addView(Ui.divider(this));
            body.addView(txnRow(t));
            firstInGroup = false;
        }
        if (card != null) col.addView(card);
    }

    /** 账单页顶部：按天 / 按周 */
    private static String weekKey(long ts) {
        return "w" + dayKey(weekStartOf(ts));
    }

    private static String weekLabel(long ts) {
        long ws = weekStartOf(ts);
        long we = ws + 7L * 86400000L - 1;
        boolean current = ws == weekStartOf(System.currentTimeMillis());
        return md(ws) + " - " + md(we) + (current ? " · 本周" : "");
    }

    /** 分组头：箭头文字挂在 tag 上，折叠时原地改字 */
    private View groupHeader(String label, long[] sums, boolean folded) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 14, 11, 14, 11);

        TextView l = Ui.tv(this, (folded ? "▸ " : "▾ ") + label, 12, Ui.SUB, false);
        l.setTag(label);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);

        row.addView(l);
        if (sums[0] > 0) {
            row.addView(Ui.tv(this, "支出 ¥" + Ui.money(sums[0]), 11, Ui.SUB, false));
        }
        if (sums[1] > 0) {
            TextView sumInc = Ui.tv(this, "收入 ¥" + Ui.money(sums[1]), 11, Ui.INC, false);
            Ui.pad(sumInc, this, 8, 0, 0, 0);
            row.addView(sumInc);
        }
        row.setTag(l);
        return row;
    }

    private static void setGroupChev(TextView labelView, boolean open) {
        Object tag = labelView.getTag();
        labelView.setText((open ? "▾ " : "▸ ") + (tag == null ? "" : tag.toString()));
    }

    /** 一次性把所有分组的显隐刷成当前状态（不重建视图） */

    private View txnRow(final Txn t) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 14, 13, 14, 13);
        row.setBackground(null);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String merchant = t.merchant == null ? "" : t.merchant.trim();
        String note = t.note == null ? "" : t.note.trim();
        String catName = t.category == null || t.category.trim().isEmpty()
                ? "其他" : t.category.trim();
        // 分类胶囊永远在；右侧优先商户、其次备注，空则用展示占位，绝不合并/改写数据。
        String primary;
        boolean placeholder = false;
        if (!merchant.isEmpty()) primary = merchant;
        else if (!note.isEmpty()) primary = note;
        else {
            primary = "未填写商户";
            placeholder = true;
        }
        boolean hideTitle = primary.equals(catName);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView cat = Ui.tv(this, catName, 11, Ui.ACC, false);
        cat.setSingleLine(true);
        Ui.pad(cat, this, 6, 2, 6, 2);
        cat.setBackground(Ui.round(this, Ui.SELECTED, 8));
        top.addView(cat);
        TextView p = Ui.tv(this, primary, 15, placeholder ? Ui.SUB : Ui.TEXT, false);
        p.setSingleLine(true);
        p.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.leftMargin = dp(8);
        p.setLayoutParams(plp);
        if (!hideTitle) top.addView(p);

        StringBuilder sb = new StringBuilder();
        if (!note.isEmpty() && !primary.equals(note)) sb.append(note).append(" · ");
        sb.append(timeLabel(t.ts)).append(" · ").append(Txn.sourceName(t.source));
        TextView s = Ui.tv(this, sb.toString(), 11, Ui.HINT, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout.LayoutParams slp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        left.addView(top);
        left.addView(s, slp);

        String sign = t.kind == 0 ? "-" : "+";
        TextView amt = Ui.tv(this, sign + "¥" + Ui.money(t.cents), 16,
                t.kind == 0 ? Ui.TEXT : Ui.INC, true);
        amt.setSingleLine(true);

        row.addView(left);
        row.addView(amt);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEntry(t);
            }
        });
        return row;
    }

    private static long dayStart(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static String dayKey(long ts) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ts));
    }

    /** 所在周的周一 00:00 */
    private static long weekStartOf(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(dayStart(ts));
        int dow = c.get(Calendar.DAY_OF_WEEK); // 周日=1 … 周六=7
        int back = (dow == Calendar.SUNDAY) ? 6 : (dow - Calendar.MONDAY);
        c.add(Calendar.DAY_OF_MONTH, -back);
        return c.getTimeInMillis();
    }

    private static String md(long ts) {
        return new SimpleDateFormat("M/d", Locale.CHINA).format(new Date(ts));
    }

    private AlertDialog styledDialog(AlertDialog.Builder b) {
        AlertDialog d = b.create();
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(Ui.round(this, Ui.CARD, 18));
        }
        d.show();
        return d;
    }

    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Ui.CARD, 18));
        LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        l.setLayoutParams(lp);
        return l;
    }

    private View settingRow(String label, View right, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        Ui.pad(row, this, 16, 13, 16, 13);
        TextView l = Ui.tv(this, label, 14, Ui.TEXT, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(l);
        if (right != null) row.addView(right);
        if (click != null) row.setOnClickListener(click);
        return row;
    }

    private void openListenerSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "打不开系统设置，请手动到「设置 → 通知 → 通知使用权」里开启",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 「设置 → 无障碍」里是否已经勾选本应用 */
    private boolean accessibilityEnabled() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (flat == null) return false;
            return flat.contains(getPackageName() + "/" + ScreenReaderService.class.getName())
                    || flat.contains(getPackageName() + "/.ScreenReaderService");
        } catch (Throwable t) {
            return false;
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "在列表里找到「小账」并打开", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开系统设置，请手动到「设置 → 无障碍」里开启", Toast.LENGTH_LONG).show();
        }
    }

    /** 是否已加入「电池优化」白名单 */
    private boolean ignoringBatteryOptimizations() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void requestIgnoreBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                Toast.makeText(this, "打不开电池优化设置，请手动到「设置 → 电池 → 电池优化」里允许",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void confirmClearAll() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("清空全部数据")
                .setMessage("账目和抓取日志都会被删除，且无法恢复。确定吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        confirmClearAllFinal();
                    }
                });
        styledDialog(b);
    }

    private void confirmClearAllFinal() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("最后确认")
                .setMessage("真的清空全部账目和抓取日志吗？此操作无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空全部", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        db.deleteAll();
                        Notify.checkBudget(MainActivity.this, db);
                        renderTab();
                        Toast.makeText(MainActivity.this, "已清空", Toast.LENGTH_SHORT).show();
                    }
                });
        styledDialog(b);
    }

    private void showBudgetDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setHint("例如 3000，填 0 表示不设预算");
        et.setHintTextColor(Ui.HINT);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(20);
        et.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(et, this, 16, 12, 16, 12);
        long cur = budgetCents();
        if (cur > 0) et.setText(Ui.plain(cur));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(box, this, 18, 14, 18, 4);
        box.addView(et);
        TextView hint = Ui.tv(this,
                "预算剩余 = 月预算 + 月结余；收入会抵扣预算，剩余为负才超限。", 11, Ui.HINT, false);
        Ui.pad(hint, this, 0, 8, 0, 0);
        box.addView(hint);

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("月度预算");
        b.setView(box);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("保存", null);
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long c;
                try {
                    c = Rules.parseCents(et.getText().toString());
                } catch (RuntimeException e) {
                    Toast.makeText(MainActivity.this, "填个数字，例如 3000", Toast.LENGTH_SHORT).show();
                    return;
                }
                getSharedPreferences(PREF, MODE_PRIVATE).edit().putLong(K_BUDGET, c).apply();
                d.dismiss();
                Notify.checkBudget(MainActivity.this, db);
                renderTab();
            }
        });
    }

    // ---------------- CSV 导入导出 ----------------

    private void doExport() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/csv");
        i.putExtra(Intent.EXTRA_TITLE,
                "小账-" + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + ".csv");
        try {
            startActivityForResult(i, REQ_EXPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void doImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_EXPORT) exportTo(uri);
        else if (req == REQ_IMPORT) importFrom(uri);
        else if (req == REQ_IMAGE) ocrFrom(uri);
    }

    // ---------------- 截图识别（离线 OCR） ----------------

    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        try {
            startActivityForResult(i, REQ_IMAGE);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开图片选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 选好截图后用本机 ML Kit 中文 OCR 识别，全过程离线、不联网 */
    private void ocrFrom(final Uri uri) {
        Toast.makeText(this, "正在识别截图…", Toast.LENGTH_SHORT).show();
        try {
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) {
                Toast.makeText(this, "图片读不出来，换一张试试", Toast.LENGTH_LONG).show();
                return;
            }
            final byte[] rawBytes = Csv.readAll(is);
            if (is != null) is.close();
            final String imageDigest = sha256Hex(rawBytes);
            final long captureDay = captureDayFrom(uri, rawBytes);
            Bitmap bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length);
            if (bmp == null) {
                Toast.makeText(this, "图片读不出来，换一张试试", Toast.LENGTH_LONG).show();
                return;
            }
            int max = Math.max(bmp.getWidth(), bmp.getHeight());
            if (max > 2400) {
                float s = 2400f / max;
                bmp = Bitmap.createScaledBitmap(bmp,
                        Math.round(bmp.getWidth() * s), Math.round(bmp.getHeight() * s), true);
            }
            final Bitmap img = bmp;
            final String digest = imageDigest;
            final long capDay = captureDay;
            com.google.mlkit.vision.text.TextRecognizer rec =
                    com.google.mlkit.vision.text.TextRecognition.getClient(
                            new com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build());
            rec.process(com.google.mlkit.vision.common.InputImage.fromBitmap(img, 0))
                    .addOnSuccessListener(new com.google.android.gms.tasks.OnSuccessListener<com.google.mlkit.vision.text.Text>() {
                        @Override
                        public void onSuccess(com.google.mlkit.vision.text.Text text) {
                            onOcrDone(text, img, digest, capDay);
                        }
                    })
                    .addOnFailureListener(new com.google.android.gms.tasks.OnFailureListener() {
                        @Override
                        public void onFailure(Exception e) {
                            Toast.makeText(MainActivity.this, "识别失败：" + e.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
        } catch (Throwable t) {
            Toast.makeText(this, "识别失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static long startOfDayMs(long ms) {
        if (ms <= 0) return 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /**
     * 只从图片自身带的时间元数据取"截图/拍摄日期"：EXIF DateTimeOriginal/Digitized，
     * 或 MediaStore DATE_TAKEN。不读文件修改时间，避免复制/下载/编辑图片导致日期漂移。
     */
    private long captureDayFrom(Uri uri, byte[] bytes) {
        long ms = 0;
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(bytes));
            String s = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (s == null || s.trim().isEmpty()) {
                s = exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED);
            }
            if (s != null && !s.trim().isEmpty()) {
                for (String pattern : new String[]{"yyyy:MM:dd HH:mm:ss", "yyyy-MM-dd HH:mm:ss"}) {
                    try {
                        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
                        f.setLenient(false);
                        Date d = f.parse(s.trim());
                        if (d != null) {
                            ms = d.getTime();
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (ms <= 0) {
            Cursor c = null;
            try {
                c = getContentResolver().query(uri,
                        new String[]{MediaStore.Images.Media.DATE_TAKEN}, null, null, null);
                if (c != null && c.moveToFirst() && !c.isNull(0)) ms = c.getLong(0);
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        return startOfDayMs(ms);
    }

    private static String briefText(String s) {
        if (s == null) return "";
        String x = s.replace('\n', '|').trim();
        return x.length() > 160 ? x.substring(0, 160) + "…" : x;
    }

    private static java.util.List<OcrParser.Line> ocrLines(com.google.mlkit.vision.text.Text text) {
        java.util.List<OcrParser.Line> out = new java.util.ArrayList<OcrParser.Line>();
        try {
            for (com.google.mlkit.vision.text.Text.TextBlock block : text.getTextBlocks()) {
                for (com.google.mlkit.vision.text.Text.Line line : block.getLines()) {
                    android.graphics.Rect r = line.getBoundingBox();
                    int top = r == null ? 0 : r.top;
                    int bottom = r == null ? 0 : r.bottom;
                    int left = r == null ? 0 : r.left;
                    out.add(new OcrParser.Line(line.getText(), top, bottom, left, line.getConfidence()));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** OCR 商户名对齐账本：认错字/多字/截断时改用账本里的标准商户名，并套用历史分类 */
    private void fixOcrMerchant(OcrParser.Hit h) {
        if (h == null || h.merchant == null || h.merchant.trim().length() < 2) return;
        MerchantFix.Result r = db.fixMerchant(h.merchant);
        if (r == null || !r.corrected) return;
        h.merchant = r.name;
        h.correctedFrom = r.from;
        String cat = db.resolveCategory(h.merchant, "");
        if (cat == null || cat.isEmpty()) cat = db.historyCategory(h.merchant);
        if (cat != null && !cat.isEmpty()) {
            h.category = cat;
        } else {
            h.category = Rules.guessCategory(h.merchant, h.merchant, h.kind);
        }
    }

    private void onOcrDone(com.google.mlkit.vision.text.Text ot, final Bitmap img,
                           final String imageDigest, final long captureDay) {
        String text = ot.getText();
        java.util.List<OcrParser.Line> lines = ocrLines(ot);
        // 账单列表截图（一图多笔）：按每行坐标聚成视觉行再配对，绝不把「支出/收入」汇总当交易
        final OcrParser.Bill bill = OcrParser.parseBill(lines, captureDay);
        if (bill.billLike && !bill.items.isEmpty()) {
            if (bill.needsBaseDate && captureDay <= 0) {
                promptBaseDate("选择截图日期（今天/昨天/只有时分会按它换算）",
                        System.currentTimeMillis(), new DateChosen() {
                            @Override
                            public void onDateChosen(long dayStart) {
                                OcrParser.Bill reselected = OcrParser.parseBill(lines, dayStart);
                                finishBill(reselected, img, dayStart, imageDigest);
                            }
                        });
                return;
            }
            finishBill(bill, img, captureDay, imageDigest);
            return;
        }
        OcrParser.Hit h = OcrParser.parse(text, lines);
        if (h.cents <= 0) {
            new AlertDialog.Builder(this)
                    .setTitle("没认出金额")
                    .setMessage("识别到的文字：\n" + briefText(text)
                            + "\n\n可以换一张更清晰的截图，或者用「手动记一笔」自己填。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        fixOcrMerchant(h);
        Txn pre = new Txn();
        pre.ts = h.ts;
        pre.cents = h.cents;
        pre.kind = h.kind;
        pre.merchant = h.merchant;
        pre.category = db.resolveCategory(h.merchant, h.category);
        pre.note = "截图识别";
        pre.ocrImage = imageDigest;
        pre.ocrRow = 0;
        pre.tradeNo = h.tradeNo;
        String title = "截图识别结果";
        if (h.correctedFrom != null && !h.correctedFrom.isEmpty()) title += "（商户已按账本纠正）";
        if (h.uncertain) title += "（金额请核对）";
        if (h.kindUncertain) title += "（收支方向请核对）";
        if (h.ts <= 0) title += "（时间未识别，请设置）";
        showTxnDialog(pre, title, true);
    }

    private void finishBill(final OcrParser.Bill bill, final Bitmap img,
                            final long baseDay, final String imageDigest) {
        bill.imageDigest = imageDigest;
        bill.baseDate = baseDay;
        // 金额二次复核：右侧金额列放大再认一遍，两次不一致的行会标出来（3/5 容易认错）
        recheckAmountsAsync(img, bill, new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < bill.items.size(); i++) {
                    OcrParser.Hit h = bill.items.get(i);
                    fixOcrMerchant(h);
                    h.imageDigest = imageDigest;
                    h.ocrRow = i;
                }
                showBillPreview(bill);
            }
        });
    }

    private interface DateChosen {
        void onDateChosen(long dayStart);
    }

    private void promptBaseDate(String title, long defaultMs, final DateChosen chosen) {
        final Calendar c = Calendar.getInstance();
        if (defaultMs > 0) c.setTimeInMillis(defaultMs);
        DatePickerDialog dp = new DatePickerDialog(this, new DatePickerDialog.OnDateSetListener() {
            @Override
            public void onDateSet(DatePicker view, int y, int m, int d) {
                Calendar day = Calendar.getInstance();
                day.set(y, m, d, 0, 0, 0);
                day.set(Calendar.MILLISECOND, 0);
                chosen.onDateChosen(day.getTimeInMillis());
            }
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        dp.setTitle(title);
        dp.show();
    }

    /**
     * 金额二次复核：裁出右侧金额列、放大 2 倍再 OCR，逐行比对金额。
     * 两次不一致的行标「复核不一致」（3/5 这类数字最容易认错）；复核失败不影响主流程。
     */
    private void recheckAmountsAsync(final Bitmap img, final OcrParser.Bill bill, final Runnable done) {
        try {
            final int x0 = img.getWidth() * 50 / 100;
            final int w = img.getWidth() - x0;
            final int h = img.getHeight();
            if (w < 60 || h < 60) {
                done.run();
                return;
            }
            Bitmap crop = Bitmap.createBitmap(img, x0, 0, w, h);
            int nw = Math.min(1600, w * 2);
            final float scale = (float) nw / w;
            int nh = (int) ((long) h * nw / w);
            Bitmap big = Bitmap.createScaledBitmap(crop, nw, nh, true);
            com.google.mlkit.vision.text.TextRecognizer rec =
                    com.google.mlkit.vision.text.TextRecognition.getClient(
                            new com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build());
            rec.process(com.google.mlkit.vision.common.InputImage.fromBitmap(big, 0))
                    .addOnSuccessListener(new com.google.android.gms.tasks.OnSuccessListener<com.google.mlkit.vision.text.Text>() {
                        @Override
                        public void onSuccess(com.google.mlkit.vision.text.Text text) {
                            try {
                                java.util.List<OcrParser.Line> ls = new java.util.ArrayList<OcrParser.Line>();
                                for (com.google.mlkit.vision.text.Text.TextBlock b : text.getTextBlocks()) {
                                    for (com.google.mlkit.vision.text.Text.Line line : b.getLines()) {
                                        android.graphics.Rect r = line.getBoundingBox();
                                        int top = r == null ? 0 : Math.round(r.top / scale);
                                        int bottom = r == null ? 0 : Math.round(r.bottom / scale);
                                        ls.add(new OcrParser.Line(line.getText(), top, bottom, x0, line.getConfidence()));
                                    }
                                }
                                int mm = OcrParser.recheckAmounts(bill, ls);
                            } catch (Throwable ignored) {
                            }
                            done.run();
                        }
                    })
                    .addOnFailureListener(new com.google.android.gms.tasks.OnFailureListener() {
                        @Override
                        public void onFailure(Exception e) {
                            done.run();
                        }
                    });
        } catch (Throwable t) {
            done.run();
        }
    }

    /** 账单列表截图识别结果：逐笔列出、可勾选、可逐笔修改，确认后一笔一笔入账 */
    private void showBillPreview(final OcrParser.Bill bill) {
        final java.util.List<OcrParser.Hit> items = bill.items;
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(root, this, 18, 16, 18, 8);
        root.addView(Ui.tv(this, "识别到 " + items.size() + " 笔交易", 17, Ui.TEXT, true));
        final TextView tip = Ui.tv(this, "", 11, Ui.HINT, false);
        tip.setLineSpacing(dp(2), 1f);
        Ui.pad(tip, this, 0, 4, 0, 8);
        root.addView(tip);

        final ScrollView sc = new ScrollView(this);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final java.util.List<android.widget.CheckBox> boxes = new java.util.ArrayList<android.widget.CheckBox>();
        final boolean[] checked = new boolean[items.size()];
        for (int i = 0; i < checked.length; i++) checked[i] = true;

        // 用数组持有重建逻辑：行点击回调里要引用它自己
        final Runnable[] rebuildHolder = new Runnable[1];
        final Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                boxes.clear();
                for (int i = 0; i < items.size(); i++) {
                    final int idx = i;
                    final OcrParser.Hit h = items.get(i);
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    Ui.pad(row, MainActivity.this, 10, 8, 10, 8);
                    row.setBackground(Ui.round(MainActivity.this, Ui.CARD2, 10));

                    android.widget.CheckBox cb = new android.widget.CheckBox(MainActivity.this);
                    cb.setChecked(checked[idx]);
                    cb.setPadding(0, 0, 0, 0);
                    cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                            checked[idx] = isChecked;
                        }
                    });
                    boxes.add(cb);
                    row.addView(cb);

                    LinearLayout mid = new LinearLayout(MainActivity.this);
                    mid.setOrientation(LinearLayout.VERTICAL);
                    mid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    mid.addView(Ui.tv(MainActivity.this, h.merchant, 13, Ui.TEXT, false));
                    String sub = (h.kind == 1 ? "收入" : "支出") + (h.ts > 0 ? " · " + fullTime(h.ts) : " · 时间未识别");
                    mid.addView(Ui.tv(MainActivity.this, sub, 10, Ui.HINT, false));
                    if (h.altCents > 0) {
                        mid.addView(Ui.tv(MainActivity.this,
                                "⚠ 放大复核读到 ¥" + Ui.money(h.altCents) + "，与上面金额不一致，请核对", 10, Ui.EXP, false));
                    } else if (h.uncertain) {
                        mid.addView(Ui.tv(MainActivity.this, "⚠ 金额置信度低，请核对（3/5 这类数字易认错）", 10, Ui.EXP, false));
                    }
                    if (h.kindUncertain) {
                        mid.addView(Ui.tv(MainActivity.this, "⚠ 金额符号和页面状态冲突，收支方向请核对", 10, Ui.EXP, false));
                    }
                    if (h.correctedFrom != null && !h.correctedFrom.isEmpty()) {
                        mid.addView(Ui.tv(MainActivity.this, "已按账本纠正，原识别为「" + h.correctedFrom + "」", 10, Ui.HINT, false));
                    }
                    row.addView(mid);

                    row.addView(Ui.tv(MainActivity.this, (h.kind == 1 ? "+¥" : "-¥") + Ui.money(h.cents), 14,
                            h.kind == 1 ? Ui.INC : Ui.EXP, true));

                    // 整行点一下 = 修改这一笔（不是勾选）
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            showRowEdit(items, idx, rebuildHolder[0]);
                        }
                    });
                    LinearLayout.LayoutParams rlp = Ui.mp(MainActivity.this, ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(2);
                    list.addView(row, rlp);
                }
                tip.setText(billTip(bill, items));
            }
        };
        rebuildHolder[0] = rebuild;
        rebuild.run();
        sc.addView(list);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(400), dp(66) * items.size())));

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(root);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("导入选中", null);
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                java.util.List<OcrParser.Hit> chosen = new java.util.ArrayList<OcrParser.Hit>();
                for (int i = 0; i < items.size(); i++) {
                    if (boxes.get(i).isChecked()) chosen.add(items.get(i));
                }
                if (chosen.isEmpty()) {
                    Toast.makeText(MainActivity.this, "至少勾选一笔", Toast.LENGTH_SHORT).show();
                    return;
                }
                int missingTime = 0;
                for (OcrParser.Hit h : chosen) if (h.ts <= 0) missingTime++;
                if (missingTime > 0) {
                    Toast.makeText(MainActivity.this,
                            "有 " + missingTime + " 笔时间未识别，请先点开对应行设置日期和时间",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                final java.util.List<Txn> existing = db.listAll();
                final java.util.Set<Long> used = new java.util.HashSet<Long>();
                int dups = 0;
                for (OcrParser.Hit h : chosen) {
                    OcrMatcher.Match m = OcrMatcher.find(txnFromHit(h), existing, used);
                    if (m != null) {
                        used.add(m.existing.id);
                        dups++;
                    }
                }
                if (dups > 0) {
                    final java.util.List<OcrParser.Hit> sel = chosen;
                    final int dcount = dups;
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("发现 " + dcount + " 条重复/疑似重复")
                            .setMessage("勾选的交易里有 " + dcount + " 笔命中已有记录（同图、交易号、确认时间+金额+商户，"
                                    + "或 ±3 分钟内同额同向）。\n\n“跳过重复”只导入没有命中的行；"
                                    + "“全部记入”会按当前勾选全部新增。")
                            .setPositiveButton("跳过重复", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface x, int w) {
                                    x.dismiss();
                                    d.dismiss();
                                    showBillImportResult(importBillRows(sel, false), bill);
                                }
                            })
                            .setNeutralButton("全部记入", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface x, int w) {
                                    x.dismiss();
                                    d.dismiss();
                                    showBillImportResult(importBillRows(sel, true), bill);
                                }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                } else {
                    d.dismiss();
                    showBillImportResult(importBillRows(chosen, false), bill);
                }
            }
        });
    }

    /**
     * 预览顶部说明。注意：不拿账单顶部「支出/收入合计」做校验——截图可能没截全，合计不一定等于可见明细之和。
     * 只提示逐行的金额置信度、方向冲突 / 已按账本纠正。
     */
    private static String billTip(OcrParser.Bill bill, java.util.List<OcrParser.Hit> items) {
        boolean anyUncertain = false, anyKind = false, anyFixed = false, anyAlt = false;
        boolean anyRelative = false;
        int missingTimes = 0;
        for (OcrParser.Hit h : items) {
            if (h.altCents > 0) anyAlt = true;
            if (h.uncertain) anyUncertain = true;
            if (h.kindUncertain) anyKind = true;
            if (h.correctedFrom != null && !h.correctedFrom.isEmpty()) anyFixed = true;
            if ("relative".equals(h.dateSource) || "group".equals(h.dateSource)
                    || "base".equals(h.dateSource)) anyRelative = true;
            if (h.ts <= 0) missingTimes++;
        }
        StringBuilder sb = new StringBuilder("勾选要导入的；点某一行可改商户 / 金额 / 时间 / 分类，每笔单独入账");
        if (bill != null && bill.baseDate > 0 && anyRelative) {
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                    .format(new Date(bill.baseDate));
            sb.append("\n相对日期按整图日期 ").append(day)
                    .append(" 换算；显式年月日/行内日期优先");
        }
        if (missingTimes > 0) {
            sb.append("\n⚠ 有 ").append(missingTimes)
                    .append(" 笔时间未识别，必须点开设置后才能导入");
        }
        if (anyAlt) sb.append("\n⚠ 有行的金额「放大复核」与第一次不一致，已标出两次金额，请点开核对");
        else if (anyUncertain) sb.append("\n⚠ 带「金额置信度低」的行请重点核对（3/5 这类数字最容易认错）");
        if (anyKind) sb.append("\n⚠ 有行的金额符号和页面状态冲突，收支方向请点开核对");
        if (anyFixed) sb.append("\n带「已按账本纠正」的行是照你账本里的商户名改的，可点开再确认");
        return sb.toString();
    }

    /** 预览里改一笔：商户 / 金额 / 收支 / 分类，改完刷新列表 */
    private void showRowEdit(final java.util.List<OcrParser.Hit> items, final int index, final Runnable onDone) {
        final OcrParser.Hit h = items.get(index);
        final int[] kind = {h.kind};
        final String[] category = {h.category};

        // 分类网格先建好，类型按钮的回调里要用
        final GridLayout gridExp = new GridLayout(this);
        gridExp.setColumnCount(4);
        final GridLayout gridInc = new GridLayout(this);
        gridInc.setColumnCount(4);
        final java.util.List<TextView> chipsExp = new java.util.ArrayList<TextView>();
        final java.util.List<TextView> chipsInc = new java.util.ArrayList<TextView>();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(root, this, 18, 16, 18, 4);
        root.addView(Ui.tv(this, "修改这一笔", 16, Ui.TEXT, true));

        final EditText merchant = new EditText(this);
        merchant.setHint("商户");
        merchant.setHintTextColor(Ui.HINT);
        merchant.setTextColor(Ui.TEXT);
        merchant.setTextSize(14);
        merchant.setSingleLine(true);
        merchant.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(merchant, this, 14, 9, 14, 9);
        merchant.setText(h.merchant);
        LinearLayout.LayoutParams mlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(12);
        root.addView(merchant, mlp);

        final EditText amount = new EditText(this);
        amount.setHint("金额");
        amount.setHintTextColor(Ui.HINT);
        amount.setTextColor(Ui.TEXT);
        amount.setTextSize(20);
        amount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(amount, this, 14, 8, 14, 8);
        amount.setText(Ui.plain(h.cents));
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(8);
        root.addView(amount, alp);

        // 日期时间：识别不到必须明确显示；确认后的时间用于预览、查重和保存。
        final long[] changedTs = {h.ts};
        final Calendar timeCal = Calendar.getInstance();
        if (h.ts > 0) timeCal.setTimeInMillis(h.ts);
        final TextView time = Ui.tv(this,
                h.ts > 0 ? "时间  " + fullTime(h.ts) : "时间  未识别，请点击设置",
                13, Ui.SUB, false);
        time.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(time, this, 14, 9, 14, 9);
        LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(8);
        time.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                DatePickerDialog dp = new DatePickerDialog(MainActivity.this,
                        new DatePickerDialog.OnDateSetListener() {
                            @Override
                            public void onDateSet(DatePicker view, int y, int m, int d) {
                                timeCal.set(Calendar.YEAR, y);
                                timeCal.set(Calendar.MONTH, m);
                                timeCal.set(Calendar.DAY_OF_MONTH, d);
                                new TimePickerDialog(MainActivity.this,
                                        new TimePickerDialog.OnTimeSetListener() {
                                            @Override
                                            public void onTimeSet(TimePicker view, int hh, int mi) {
                                                timeCal.set(Calendar.HOUR_OF_DAY, hh);
                                                timeCal.set(Calendar.MINUTE, mi);
                                                timeCal.set(Calendar.SECOND, 0);
                                                timeCal.set(Calendar.MILLISECOND, 0);
                                                changedTs[0] = timeCal.getTimeInMillis();
                                                time.setText("时间  " + fullTime(changedTs[0]));
                                            }
                                        }, timeCal.get(Calendar.HOUR_OF_DAY),
                                        timeCal.get(Calendar.MINUTE), true).show();
                            }
                        }, timeCal.get(Calendar.YEAR), timeCal.get(Calendar.MONTH),
                        timeCal.get(Calendar.DAY_OF_MONTH));
                dp.show();
            }
        });
        root.addView(time, tlp);

        // 类型
        final TextView[] kindBtn = new TextView[2];
        LinearLayout kindRow = new LinearLayout(this);
        kindRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams krlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        krlp.topMargin = dp(10);
        String[] kn = {"支出", "收入"};
        for (int i = 0; i < 2; i++) {
            final int k = i;
            TextView b = Ui.tv(this, kn[i], 13, Ui.SUB, false);
            b.setGravity(Gravity.CENTER);
            Ui.pad(b, this, 0, 9, 0, 9);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp.rightMargin = dp(8);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    kind[0] = k;
                    for (int j = 0; j < 2; j++) {
                        boolean on = j == k;
                        kindBtn[j].setTextColor(on ? Ui.TEXT : Ui.SUB);
                        kindBtn[j].setBackground(on ? Ui.round(MainActivity.this, Ui.CARD2, 12)
                                : Ui.stroke(MainActivity.this, 0x00000000, Ui.LINE, 12));
                    }
                    applyChipKind(gridExp, gridInc, chipsExp, chipsInc, k, category);
                }
            });
            kindBtn[i] = b;
            kindRow.addView(b);
        }
        root.addView(kindRow, krlp);

        // 分类
        fillChips(gridExp, chipsExp, Rules.categoriesFor(0), category);
        fillChips(gridInc, chipsInc, Rules.categoriesFor(1), category);
        LinearLayout.LayoutParams glp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        root.addView(gridExp, glp);
        LinearLayout.LayoutParams glp2 = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp2.topMargin = dp(8);
        root.addView(gridInc, glp2);
        for (int j = 0; j < 2; j++) {
            boolean on = j == kind[0];
            kindBtn[j].setTextColor(on ? Ui.TEXT : Ui.SUB);
            kindBtn[j].setBackground(on ? Ui.round(this, Ui.CARD2, 12)
                    : Ui.stroke(this, 0x00000000, Ui.LINE, 12));
        }
        applyChipKind(gridExp, gridInc, chipsExp, chipsInc, kind[0], category);

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(root);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("保存", null);
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long cents;
                try {
                    cents = parseCents(amount.getText().toString());
                } catch (RuntimeException e) {
                    Toast.makeText(MainActivity.this, "金额格式不对，示例：12.50", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (cents <= 0) {
                    Toast.makeText(MainActivity.this, "金额要大于 0", Toast.LENGTH_SHORT).show();
                    return;
                }
                String newMerchant = merchant.getText().toString().trim();
                if (newMerchant.isEmpty()) {
                    Toast.makeText(MainActivity.this, "商户别空着（不认识就写「其他」）", Toast.LENGTH_SHORT).show();
                    return;
                }
                h.merchant = newMerchant;
                h.cents = cents;
                h.kind = kind[0];
                h.ts = changedTs[0];
                if (h.ts > 0) h.dateSource = "manual";
                // 分类以用户在这张弹窗里选中的为准（改了商户也不会偷偷覆盖你的选择）
                h.category = db.resolveCategory(newMerchant, category[0]);
                // 用户确认过的商户/分类记进记忆表：下次识别直接套用
                db.rememberMerchant(h.merchant, h.category);
                d.dismiss();
                onDone.run();
            }
        });
    }
    private static final class BillImportResult {
        int added;
        int skipped;
        int failed;
        final java.util.List<OcrParser.Hit> addedRows = new java.util.ArrayList<OcrParser.Hit>();
        final java.util.List<OcrParser.Hit> failedRows = new java.util.ArrayList<OcrParser.Hit>();
    }

    private Txn txnFromHit(OcrParser.Hit h) {
        Txn t = new Txn();
        t.ts = h.ts;
        t.cents = h.cents;
        t.kind = h.kind;
        t.merchant = h.merchant;
        t.category = db.resolveCategory(h.merchant, h.category);
        t.note = "截图识别";
        t.source = 2;
        t.raw = OcrMatcher.rawFor("ocr:bill", h.imageDigest, h.ocrRow);
        t.tradeNo = h.tradeNo == null ? "" : h.tradeNo;
        return t;
    }

    private void showBillImportResult(final BillImportResult res, final OcrParser.Bill source) {
        sounds.batch(res.added,res.failed);
        String msg = "成功 " + res.added + " 笔，跳过重复 " + res.skipped + " 笔，写入失败 " + res.failed + " 笔";
        StringBuilder ok = new StringBuilder();
        for (OcrParser.Hit h : res.addedRows) {
            if (ok.length() > 0) ok.append('\n');
            ok.append(importedLine(h));
        }
        if (res.failed > 0) {
            StringBuilder detail = new StringBuilder();
            for (int i = 0; i < Math.min(3, res.failedRows.size()); i++) {
                OcrParser.Hit h = res.failedRows.get(i);
                if (detail.length() > 0) detail.append('\n');
                detail.append("第 ").append(h.ocrRow >= 0 ? h.ocrRow + 1 : i + 1).append(" 笔  ")
                        .append(h.merchant == null ? "" : h.merchant)
                        .append("  ").append(h.kind == 1 ? "+¥" : "-¥").append(Ui.money(h.cents));
            }
            if (res.failedRows.size() > 3) detail.append("\n另有 ").append(res.failedRows.size() - 3).append(" 笔");
            AlertDialog.Builder b = new AlertDialog.Builder(this);
            b.setTitle("导入完成（有失败）");
            b.setMessage((ok.length() > 0 ? ok + "\n\n" : "") + msg
                    + "\n\n失败项：\n" + detail + "\n\n可以只重试失败项；成功项不会重复写入。");
            b.setPositiveButton("重试失败", new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface dialog, int which) {
                    OcrParser.Bill retry = new OcrParser.Bill();
                    retry.billLike = true;
                    retry.imageDigest = source.imageDigest;
                    retry.baseDate = source.baseDate;
                    retry.items.addAll(res.failedRows);
                    showBillPreview(retry);
                }
            });
            b.setNegativeButton("关闭", null);
            styledDialog(b);
        } else if (res.added > 0) {
            showImportSuccessDialog(ok.toString(),
                    res.skipped > 0 ? "跳过重复 " + res.skipped + " 笔" : "");
        } else {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
    }

    private String importedLine(Txn t) {
        String who = t.merchant == null || t.merchant.trim().isEmpty()
                ? "未填写商户" : t.merchant.trim();
        return "已成功导入 " + who + " " + (t.kind == 1 ? "+¥" : "-¥") + Ui.money(t.cents);
    }

    private String importedLine(OcrParser.Hit h) {
        String who = h.merchant == null || h.merchant.trim().isEmpty()
                ? "未填写商户" : h.merchant.trim();
        return "已成功导入 " + who + " " + (h.kind == 1 ? "+¥" : "-¥") + Ui.money(h.cents);
    }

    private void showImportSuccessDialog(String lines, String footer) {
        StringBuilder msg = new StringBuilder(lines == null ? "" : lines);
        if (footer != null && !footer.isEmpty()) {
            if (msg.length() > 0) msg.append("\n\n");
            msg.append(footer);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("导入成功");
        b.setMessage(msg.toString());
        b.setPositiveButton("知道了", null);
        styledDialog(b);
    }

    /** 逐笔入账（来自账单截图）；forceAll=true 表示重复的也照样记。 */
    private BillImportResult importBillRows(java.util.List<OcrParser.Hit> rows, boolean forceAll) {
        BillImportResult result = new BillImportResult();
        java.util.List<Txn> existing = db.listAll();
        java.util.Set<Long> used = new java.util.HashSet<Long>();
        for (OcrParser.Hit h : rows) {
            if (h.ts <= 0) {
                result.failed++;
                result.failedRows.add(h);
                continue;
            }
            if (!forceAll) {
                OcrMatcher.Match m = OcrMatcher.find(txnFromHit(h), existing, used);
                if (m != null) {
                    used.add(m.existing.id);
                    result.skipped++;
                    continue;
                }
            }
            Db.InsertResult r = db.insertForcedDetailed(txnFromHit(h));
            if (r.status == Db.INSERT_OK) {
                result.added++;
                result.addedRows.add(h);
            } else {
                result.failed++;
                result.failedRows.add(h);
            }
        }
        if (result.added > 0) Notify.checkBudget(MainActivity.this, db);
        renderTab();
        return result;
    }

    private void exportTo(Uri uri) {
        OutputStream os = null;
        try {
            os = getContentResolver().openOutputStream(uri);
            Csv.export(db.listAll(), os);
            Toast.makeText(this, "已导出 " + db.countAll() + " 条记录", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void importFrom(final Uri uri) {
        Toast.makeText(this, "正在读取账单…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                Csv.Parsed p = null;
                String err = "";
                try {
                    InputStream is = getContentResolver().openInputStream(uri);
                    byte[] all = Csv.readAll(is);
                    if (is != null) is.close();
                    p = Xlsx.looksLikeXlsx(all) ? Xlsx.parse(all) : Csv.parseBytes(all);
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage());
                }
                final Csv.Parsed parsed = p;
                final String ferr = err;
                // 先按当前账本生成一份配对计划；后面的弹窗计数和真正写入都用这份结果，
                // 避免「预览说跳过、写入时又按不同匹配结果处理」。
                final ImportPlanner.Plan plan = (parsed == null || !parsed.error.isEmpty())
                        ? null : ImportPlanner.plan(parsed.items, db.listAll(), false);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (parsed == null || !parsed.error.isEmpty()) {
                            Toast.makeText(MainActivity.this,
                                    "导入失败：" + (parsed == null ? (ferr.isEmpty() ? "文件无法解析" : ferr) : parsed.error),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        showImportPreview(parsed, plan);
                    }
                });
            }
        }).start();
    }

    /** 导入前统一预览：新增、疑似重复、补全与跳过，然后确认。 */
    private void showImportPreview(final Csv.Parsed parsed, final ImportPlanner.Plan plan) {
        if (parsed == null || plan == null) return;
        int dups = plan.duplicates;
        StringBuilder sb = new StringBuilder();
        sb.append("文件格式：").append(parsed.format).append('\n');
        sb.append("有效记录：").append(parsed.items.size()).append(" 笔\n");
        sb.append("新增：").append(plan.added).append(" 条\n");
        sb.append("疑似重复：").append(dups).append(" 条\n");
        if (plan.enriched > 0) sb.append("补全已有记录：").append(plan.enriched).append(" 条\n");
        if (parsed.skippedRows > 0) sb.append("跳过行：").append(parsed.skippedRows).append(" 行\n");
        sb.append('\n');
        if (dups > 0) {
            sb.append("疑似重复是时间、金额、方向相同或文件内完全相同的行。\n")
                    .append("可以只导入新增，也可以把重复项也各记一条。");
        } else if (parsed.items.isEmpty()) {
            sb.append("文件里没有可导入的有效记录。");
        } else {
            sb.append("确认后写入账本，下一步会显示导入结果。");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("导入预览");
        b.setMessage(sb.toString());
        if (parsed.items.isEmpty()) {
            b.setPositiveButton("知道了", null);
        } else {
            b.setNegativeButton("取消", null);
            b.setPositiveButton(dups > 0 ? "跳过重复并导入" : "确认导入",
                    new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            runImportPlan(parsed, plan);
                        }
                    });
            if (dups > 0) {
                b.setNeutralButton("全部记入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        runImport(parsed, true);
                    }
                });
            }
        }
        styledDialog(b);
    }

    /** 用户确认「全部记入」：重新按强制模式生成计划，不做任何去重。 */
    private void runImport(final Csv.Parsed p, final boolean forceAll) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                ImportPlanner.Plan plan = ImportPlanner.plan(p.items, db.listAll(), forceAll);
                applyImportPlan(p, plan);
            }
        }).start();
    }

    /** 使用预览阶段已经算好的同一份配对计划写入。 */
    private void runImportPlan(final Csv.Parsed p, final ImportPlanner.Plan plan) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                applyImportPlan(p, plan);
            }
        }).start();
    }

    private void applyImportPlan(final Csv.Parsed p, final ImportPlanner.Plan plan) {
        int added = 0;
        int dup = plan == null ? 0 : plan.duplicates;
        int enriched = 0;
        int failed = 0;
        final java.util.List<String> failedRows = new java.util.ArrayList<String>();
        if (plan != null) {
            for (ImportPlanner.Op op : plan.ops) {
                Txn t = op.row;
                t.category = db.resolveCategory(t.merchant, t.category);
                if (op.action == ImportPlanner.ADD) {
                    // 前缀必须保持 "csv|"——旧版本写入的指纹就是这个格式，
                    // 换了前缀会让老用户重导入时全部被当成新记录。
                    Db.InsertResult r = plan.forceAll
                            ? db.insertForcedDetailed(t)
                            : db.insertDetailed(t, importFingerprint(t));
                    if (r.status == Db.INSERT_OK) {
                        added++;
                    } else if (r.status == Db.INSERT_DUPLICATE) {
                        dup++;
                    } else {
                        failed++;
                        failedRows.add("第 " + op.rowNo + " 行 " + rowBrief(t));
                    }
                } else if (op.action == ImportPlanner.ENRICH) {
                    int rows = db.enrichImport(op.targetId, t.merchant, t.category, t.note, t.srcCat);
                    if (rows > 0) {
                        enriched++;
                    } else if (!db.existsTxn(op.targetId)) {
                        failed++;
                        failedRows.add("第 " + op.rowNo + " 行 " + rowBrief(t));
                    }
                }
            }
        }
        // 批次结束后只检查一次预算；逐笔检查会在一次导入里重复触发。
        if (added > 0 || enriched > 0) Notify.checkBudget(this, db);
        String extra = "";
        if (p.skippedRows > 0) extra = "，跳过 " + p.skippedRows + " 行（退款/关闭/无金额）";
        final String msg = "导入完成（" + p.format + "）：新增 " + added + " 条，重复跳过 " + dup + " 条，写入失败 "
                + failed + " 条"
                + (enriched > 0 ? "，补全 " + enriched + " 条" : "") + extra;
        final String failText;
        if (failed > 0) {
            StringBuilder fb = new StringBuilder();
            for (int i = 0; i < Math.min(3, failedRows.size()); i++) {
                if (fb.length() > 0) fb.append('\n');
                fb.append(failedRows.get(i));
            }
            if (failedRows.size() > 3) fb.append("\n另有 ").append(failedRows.size() - 3).append(" 行");
            failText = fb.toString();
        } else {
            failText = "";
        }
        final int failedFinal = failed;
        final int writtenFinal = added + enriched;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                sounds.batch(writtenFinal,failedFinal);
                if (failedFinal > 0) {
                    AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                    b.setTitle("导入完成（有失败）");
                    b.setMessage(msg + "\n\n失败行：\n" + failText);
                    b.setPositiveButton("知道了", null);
                    styledDialog(b);
                } else {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
                renderTab();
            }
        });
    }

    private static String rowBrief(Txn t) {
        String who = t.merchant == null || t.merchant.trim().isEmpty()
                ? "未填写商户" : t.merchant.trim();
        return who + " " + (t.kind == 1 ? "+¥" : "-¥") + Ui.money(t.cents);
    }

    private static String importFingerprint(Txn t) {
        String tail = t.tradeNo != null && !t.tradeNo.isEmpty()
                ? t.tradeNo : (t.merchant == null ? "" : t.merchant);
        return "csv|" + t.ts + "|" + t.cents + "|" + t.kind + "|" + tail;
    }
    private void confirmMergeDup() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("合并重复记录")
                .setMessage("通知和读屏可能把同一笔各记一次。这里把「读屏记的那条」并进另一条（同金额、同方向、3 分钟内），保留商户和分类，只删读屏重复的那条 —— 不会动两份账单里本来就存在的真实同额交易。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        int n = db.mergeScreenDuplicates(180000L);
                        renderTab();
                        Toast.makeText(MainActivity.this,
                                n == 0 ? "没有发现读屏产生的重复记录" : ("已合并 " + n + " 条重复记录"),
                                Toast.LENGTH_LONG).show();
                    }
                });
        styledDialog(b);
    }

    private void confirmReclassify() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("按当前规则重新分类")
                .setMessage("会用最新关键词表重算所有账目的分类；你手动改过的商户分类（商户记忆）保持不变。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        final int changed = db.reclassify();
                        renderTab();
                        Toast.makeText(MainActivity.this,
                                changed == 0 ? "分类已是最新，没有需要改的" : ("已重新分类，" + changed + " 条有变化"),
                                Toast.LENGTH_LONG).show();
                    }
                });
        styledDialog(b);
    }

    private void confirmClearMemory() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("清空商户记忆")
                .setMessage("清空后，之前你手动改过的分类偏好会失效，回归关键词判断。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        db.clearMerchantRules();
                        renderTab();
                        Toast.makeText(MainActivity.this, "已清空商户记忆", Toast.LENGTH_SHORT).show();
                    }
                });
        styledDialog(b);
    }

    // ---------------- 手动记账对话框 ----------------

    private long budgetCents() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getLong(K_BUDGET, 0L);
    }

    private void showTxnDialog(final Txn existing) {
        showTxnDialog(existing, null, false);
    }

    private void showTxnDialog(final Txn existing, final String titleOverride, final boolean fromOcr) {
        final Calendar cal = Calendar.getInstance();
        if (existing != null && existing.ts > 0) cal.setTimeInMillis(existing.ts);
        final int[] kind = {existing == null ? 0 : existing.kind};
        final String[] category = {existing == null ? "餐饮" : existing.category};

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(root, this, 18, 16, 18, 4);

        // 预填的新记录（截图识别）id 还是 0，不算编辑已有记录
        final boolean editing = existing != null && existing.id > 0;
        final boolean[] timeConfirmed = {!fromOcr || (existing != null && existing.ts > 0)};
        String dlgTitle = titleOverride != null ? titleOverride : (editing ? "编辑账目" : "记一笔");
        root.addView(Ui.tv(this, dlgTitle, 17, Ui.TEXT, true));

        // 两套分类网格都建好，切换时只显隐，避免重建导致闪烁
        final GridLayout gridExp = new GridLayout(this);
        gridExp.setColumnCount(4);
        final GridLayout gridInc = new GridLayout(this);
        gridInc.setColumnCount(4);
        final java.util.List<TextView> chipsExp = new java.util.ArrayList<TextView>();
        final java.util.List<TextView> chipsInc = new java.util.ArrayList<TextView>();

        // 类型
        final TextView[] kindBtn = new TextView[2];
        LinearLayout kindRow = new LinearLayout(this);
        kindRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams krlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        krlp.topMargin = dp(14);
        String[] kn = {"支出", "收入"};
        for (int i = 0; i < 2; i++) {
            final int k = i;
            TextView b = Ui.tv(this, kn[i], 13, Ui.SUB, false);
            b.setGravity(Gravity.CENTER);
            Ui.pad(b, this, 0, 9, 0, 9);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp.rightMargin = dp(8);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    kind[0] = k;
                    for (int j = 0; j < 2; j++) {
                        boolean on = j == k;
                        kindBtn[j].setTextColor(on ? Ui.TEXT : Ui.SUB);
                        kindBtn[j].setBackground(on ? Ui.round(MainActivity.this, Ui.CARD2, 12)
                                : Ui.stroke(MainActivity.this, 0x00000000, Ui.LINE, 12));
                    }
                    applyChipKind(gridExp, gridInc, chipsExp, chipsInc, k, category);
                }
            });
            kindBtn[i] = b;
            kindRow.addView(b);
        }
        root.addView(kindRow, krlp);

        // 金额
        final EditText amount = new EditText(this);
        amount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setTextSize(30);
        amount.setTextColor(Ui.TEXT);
        amount.setHint("0.00");
        amount.setHintTextColor(Ui.HINT);
        amount.setBackground(Ui.round(this, Ui.CARD2, 14));
        Ui.pad(amount, this, 16, 10, 16, 10);
        if (existing != null) amount.setText(Ui.plain(existing.cents));
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(12);
        root.addView(amount, alp);

        // 分类
        TextView catLabel = Ui.tv(this, "分类", 12, Ui.SUB, false);
        LinearLayout.LayoutParams clp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        root.addView(catLabel, clp);

        LinearLayout.LayoutParams glp1 = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp1.topMargin = dp(8);
        LinearLayout.LayoutParams glp2 = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp2.topMargin = dp(8);
        fillChips(gridExp, chipsExp, Rules.categoriesFor(0), category);
        fillChips(gridInc, chipsInc, Rules.categoriesFor(1), category);
        root.addView(gridExp, glp1);
        root.addView(gridInc, glp2);
        applyChipKind(gridExp, gridInc, chipsExp, chipsInc, kind[0], category);

        // 商户（截图识别会填进来；手动记账也可以填）
        final EditText merchant = new EditText(this);
        merchant.setHint("商户（可空）");
        merchant.setHintTextColor(Ui.HINT);
        merchant.setTextColor(Ui.TEXT);
        merchant.setTextSize(14);
        merchant.setSingleLine(true);
        merchant.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(merchant, this, 14, 9, 14, 9);
        if (existing != null) merchant.setText(existing.merchant == null ? "" : existing.merchant);
        LinearLayout.LayoutParams mlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(14);
        root.addView(merchant, mlp);

        // 备注
        final EditText note = new EditText(this);
        note.setHint("备注（可空）");
        note.setHintTextColor(Ui.HINT);
        note.setTextColor(Ui.TEXT);
        note.setTextSize(14);
        note.setSingleLine(true);
        note.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(note, this, 14, 9, 14, 9);
        if (existing != null) note.setText(existing.note);
        LinearLayout.LayoutParams nlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(14);
        root.addView(note, nlp);

        // 时间
        final TextView time = Ui.tv(this,
                timeConfirmed[0] ? "时间  " + fullTime(cal.getTimeInMillis())
                        : "时间  未识别，请点击设置", 13, Ui.SUB, false);
        time.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(time, this, 14, 10, 14, 10);
        LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        time.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                DatePickerDialog dp = new DatePickerDialog(MainActivity.this,
                        new DatePickerDialog.OnDateSetListener() {
                            @Override
                            public void onDateSet(DatePicker view, int y, int m, int d) {
                                final int pickedY = y, pickedM = m, pickedD = d;
                                new TimePickerDialog(MainActivity.this,
                                        new TimePickerDialog.OnTimeSetListener() {
                                            @Override
                                            public void onTimeSet(TimePicker view, int h, int mi) {
                                                cal.set(Calendar.YEAR, pickedY);
                                                cal.set(Calendar.MONTH, pickedM);
                                                cal.set(Calendar.DAY_OF_MONTH, pickedD);
                                                cal.set(Calendar.HOUR_OF_DAY, h);
                                                cal.set(Calendar.MINUTE, mi);
                                                cal.set(Calendar.SECOND, 0);
                                                cal.set(Calendar.MILLISECOND, 0);
                                                timeConfirmed[0] = true;
                                                time.setText("时间  " + fullTime(cal.getTimeInMillis()));
                                            }
                                        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
                            }
                        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
                dp.show();
            }
        });
        root.addView(time, tlp);

        for (int j = 0; j < 2; j++) {
            boolean on = j == kind[0];
            kindBtn[j].setTextColor(on ? Ui.TEXT : Ui.SUB);
            kindBtn[j].setBackground(on ? Ui.round(this, Ui.CARD2, 12)
                    : Ui.stroke(this, 0x00000000, Ui.LINE, 12));
        }

        ScrollView sc = new ScrollView(this);
        sc.addView(root);

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(sc);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("保存", null);
        if (editing) {
            b.setNeutralButton("删除", null);
        }
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long cents;
                try {
                    cents = parseCents(amount.getText().toString());
                } catch (RuntimeException e) {
                    Toast.makeText(MainActivity.this, "金额格式不对，示例：12.50", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (cents <= 0) {
                    Toast.makeText(MainActivity.this, "金额要大于 0", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (fromOcr && !timeConfirmed[0]) {
                    Toast.makeText(MainActivity.this, "时间未识别，请先点时间设置", Toast.LENGTH_SHORT).show();
                    return;
                }
                Txn t = existing != null ? copyTxn(existing) : new Txn();
                if (!editing) t.id = 0;
                final String oldCategory = editing ? existing.category : "";
                t.ts = cal.getTimeInMillis();
                t.cents = cents;
                t.kind = kind[0];
                t.category = category[0];
                t.merchant = merchant.getText().toString().trim();
                t.note = note.getText().toString().trim();
                if (!editing) {
                    t.source = fromOcr ? 2 : 1;
                    // 明确区分截图来源与文件导入，导入配对时只把截图记录当候选。
                    if (fromOcr) {
                        t.raw = OcrMatcher.rawFor("ocr:single",
                                existing == null ? "" : existing.ocrImage, 0);
                        t.tradeNo = existing == null ? "" : existing.tradeNo;
                    }
                }
                if (!editing && fromOcr) {
                    java.util.Set<Long> used = new java.util.HashSet<Long>();
                    final OcrMatcher.Match near = OcrMatcher.find(t, db.listAll(), used);
                    if (near != null) {
                        final Txn cand = t;
                        final AlertDialog dlg = d;
                        String why = OcrMatcher.R_IMAGE.equals(near.reason)
                                ? "同一张截图（摘要+行号）已经导入过"
                                : (OcrMatcher.R_TRADE.equals(near.reason)
                                ? "交易单号相同"
                                : (OcrMatcher.R_EXACT.equals(near.reason)
                                ? "时间、金额、方向和商户完全相同"
                                : "同金额、时间相差不到 3 分钟"));
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(near.strong ? "发现重复记录" : "疑似重复")
                                .setMessage("账本里已经有一笔：\n" + fullTime(near.existing.ts)
                                        + "  ¥" + Ui.money(near.existing.cents)
                                        + "  " + near.existing.category
                                        + (near.existing.merchant == null || near.existing.merchant.isEmpty()
                                        ? "" : " · " + near.existing.merchant)
                                        + "\n\n" + why + "。要跳过这次吗？")
                                .setNegativeButton("仍然记入", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface x, int w) {
                                        Db.InsertResult r = db.insertForcedDetailed(cand);
                                        if (r.status != Db.INSERT_OK) {
                                            showEntrySaveError("写入失败，账本没有新增记录；识别结果还在，可以重试。");
                                            return;
                                        }
                                        x.dismiss();
                                        afterTxnDialogSaved(dlg, cand, false, "", true, true,
                                                "已记入（未去重）");
                                    }
                                })
                                .setPositiveButton("跳过", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface x, int w) {
                                        dlg.dismiss();
                                        Toast.makeText(MainActivity.this, "已跳过，没有重复记账", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setNeutralButton("返回修改", null)
                                .show();
                        return;
                    }
                }
                if (!editing) {
                    Db.InsertResult r = db.insertDetailed(t, "");
                    if (r.status != Db.INSERT_OK) {
                        showEntrySaveError("写入失败，账本没有新增记录；识别结果还在，可以重试。");
                        return;
                    }
                    afterTxnDialogSaved(d, t, false, oldCategory, fromOcr, false, "已保存");
                } else {
                    int rows = db.update(t);
                    if (rows != 1) {
                        showEntrySaveError("原记录没有更新（可能已被删除或数据异常）；当前输入还在，可以重试。");
                        return;
                    }
                    afterTxnDialogSaved(d, t, true, oldCategory, false, false, "已保存");
                }
            }
        });
        if (editing) {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!deleteWithFeedback(existing.id)) return;
                    d.dismiss();
                    renderTab();
                }
            });
        }
    }

    private void afterTxnDialogSaved(AlertDialog d, Txn t, boolean editing,
                                     String oldCategory, boolean fromOcr, boolean forced,
                                     String toast) {
        sounds.play(t.kind==1 ? LedgerSounds.INCOME : LedgerSounds.EXPENSE);
        try {
            if (!editing || oldCategory == null || !oldCategory.equals(t.category)) {
                db.rememberMerchant(t.merchant, t.category);
            }
        } catch (Throwable e) {
            android.util.Log.e("AutoLedger", "remember merchant failed", e);
        }
        Notify.checkBudget(this, db);
        d.dismiss();
        monthOffset = 0;
        renderTab();
        if (!editing && fromOcr) {
            showImportSuccessDialog(importedLine(t),
                    forced ? "已按“仍然记入”保存（未去重）" : "");
        } else {
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        }
    }

    /** 把一套分类填进网格 */
    private void fillChips(GridLayout grid, java.util.List<TextView> chips, String[] names, final String[] category) {
        grid.removeAllViews();
        chips.clear();
        for (int i = 0; i < names.length; i++) {
            final String name = names[i];
            TextView chip = Ui.tv(this, name, 12, Ui.SUB, false);
            chip.setGravity(Gravity.CENTER);
            Ui.pad(chip, this, 0, 8, 0, 8);
            GridLayout.LayoutParams gplp = new GridLayout.LayoutParams();
            gplp.width = 0;
            gplp.columnSpec = GridLayout.spec(i % 4, 1f);
            gplp.rowSpec = GridLayout.spec(i / 4);
            gplp.setMargins(dp(3), dp(3), dp(3), dp(3));
            chip.setLayoutParams(gplp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    category[0] = name;
                    restyleChips(chips, name);
                }
            });
            chips.add(chip);
            grid.addView(chip);
        }
        restyleChips(chips, category[0]);
    }

    /** 切换收支类型：只换网格显隐，不重建 */
    private void applyChipKind(GridLayout gridExp, GridLayout gridInc,
                               java.util.List<TextView> chipsExp, java.util.List<TextView> chipsInc,
                               int kind, String[] category) {
        String[] names = Rules.categoriesFor(kind);
        boolean kept = false;
        for (String n : names) {
            if (n.equals(category[0])) kept = true;
        }
        if (!kept) {
            // 收入默认「收入」，支出默认第一项（餐饮）
            category[0] = kind == 1 ? "收入" : names[0];
        }
        gridExp.setVisibility(kind == 0 ? View.VISIBLE : View.GONE);
        gridInc.setVisibility(kind == 1 ? View.VISIBLE : View.GONE);
        restyleChips(kind == 0 ? chipsExp : chipsInc, category[0]);
    }

    private void restyleChips(java.util.List<TextView> chips, String selected) {
        for (TextView chip : chips) {
            boolean on = chip.getText().toString().equals(selected);
            chip.setTextColor(on ? Ui.TEXT : Ui.SUB);
            chip.setBackground(on ? Ui.round(this, Ui.ACC, 10)
                    : Ui.stroke(this, 0x00000000, Ui.LINE, 10));
        }
    }

    /** "12.5" -> 1250 */
    static long parseCents(String raw) {
        return Rules.parseCents(raw);
    }

    private int balanceColor(long balance) {
        if (balance < 0) return Ui.EXP;
        if (balance > 0) return Ui.INC;
        return Ui.TEXT;
    }

    private String monthBalanceLabel() {
        return monthOffset == 0 ? "本月结余" : "当月结余";
    }

    private String detailBalanceLabel() {
        return isDetailFilterActive() ? "筛选结余" : monthBalanceLabel();
    }

    /** A 布局：结余标签独占一行、大号结余另起一行，下方支出/收入两列（标签上、金额下）。 */
    private LinearLayout summaryAContent(String label, long income, long spent) {
        long balance = BalanceMath.balance(income, spent);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Ui.tv(this, label, 12, Ui.SUB, false));

        TextView amount = Ui.tv(this, BalanceMath.signedYuan(balance), 30,
                balanceColor(balance), true);
        amount.setSingleLine(true);
        amount.setAutoSizeTextTypeUniformWithConfiguration(18, 32, 1,
                TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(2);
        box.addView(amount, alp);

        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);

        LinearLayout exp = new LinearLayout(this);
        exp.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        elp.rightMargin = dp(6);
        exp.setLayoutParams(elp);
        exp.addView(Ui.tv(this, "支出", 11, Ui.SUB, false));
        TextView expAmt = Ui.tv(this, BalanceMath.yuan(spent), 16, Ui.EXP, true);
        expAmt.setSingleLine(true);
        expAmt.setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1,
                TypedValue.COMPLEX_UNIT_SP);
        expAmt.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        exp.addView(expAmt);

        LinearLayout inc = new LinearLayout(this);
        inc.setOrientation(LinearLayout.VERTICAL);
        inc.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inc.addView(Ui.tv(this, "收入", 11, Ui.SUB, false));
        TextView incAmt = Ui.tv(this, "¥" + BalanceMath.money(income), 16, Ui.INC, true);
        incAmt.setSingleLine(true);
        incAmt.setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1,
                TypedValue.COMPLEX_UNIT_SP);
        incAmt.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        inc.addView(incAmt);

        cols.addView(exp);
        cols.addView(inc);
        box.addView(cols, clp);
        return box;
    }

    /** B 布局：第一行结余标签与金额同排；第二行支出、收入各自“标签 + 金额”并排。 */
    private LinearLayout summaryBContent(String label, long income, long spent) {
        long balance = BalanceMath.balance(income, spent);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        TextView lab = Ui.tv(this, label, 12, Ui.SUB, false);
        lab.setSingleLine(true);
        lab.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lab.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(lab);
        TextView amt = Ui.tv(this, BalanceMath.signedYuan(balance), 22,
                balanceColor(balance), true);
        amt.setSingleLine(true);
        amt.setAutoSizeTextTypeUniformWithConfiguration(15, 22, 1,
                TypedValue.COMPLEX_UNIT_SP);
        row1.addView(amt);
        box.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(6);

        LinearLayout exp = new LinearLayout(this);
        exp.setOrientation(LinearLayout.HORIZONTAL);
        exp.setGravity(Gravity.CENTER_VERTICAL);
        exp.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        exp.addView(Ui.tv(this, "支出 ", 11, Ui.SUB, false));
        TextView expAmt = Ui.tv(this, BalanceMath.yuan(spent), 14, Ui.EXP, true);
        expAmt.setSingleLine(true);
        expAmt.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1,
                TypedValue.COMPLEX_UNIT_SP);
        expAmt.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        exp.addView(expAmt);

        LinearLayout inc = new LinearLayout(this);
        inc.setOrientation(LinearLayout.HORIZONTAL);
        inc.setGravity(Gravity.CENTER_VERTICAL);
        inc.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inc.addView(Ui.tv(this, "收入 ", 11, Ui.SUB, false));
        TextView incAmt = Ui.tv(this, "¥" + BalanceMath.money(income), 14, Ui.INC, true);
        incAmt.setSingleLine(true);
        incAmt.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1,
                TypedValue.COMPLEX_UNIT_SP);
        incAmt.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inc.addView(incAmt);

        row2.addView(exp);
        row2.addView(inc);
        box.addView(row2, rlp);
        return box;
    }

    private final LedgerSounds sounds=new LedgerSounds();

    private boolean deleteWithFeedback(long id) {
        try {
            if (db.delete(id)) {
                sounds.play(LedgerSounds.DELETE);
                return true;
            }
        } catch (RuntimeException failure) {
            android.util.Log.e("AutoLedger", "delete failed", failure);
        }
        sounds.play(LedgerSounds.ERROR);
        Toast.makeText(this, "删除失败，请刷新后重试", Toast.LENGTH_SHORT).show();
        return false;
    }

    private Switch soundSwitch(final String key) {
        Switch sw=new Switch(this);
        sw.setChecked(prefBool(key,!LedgerSounds.FOLLOW.equals(key)));
        sw.setSoundEffectsEnabled(false);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener(){
            @Override public void onCheckedChanged(android.widget.CompoundButton v,boolean value){
                getSharedPreferences(PREF,MODE_PRIVATE).edit().putBoolean(key,value).apply();
            }
        });
        return sw;
    }

    private void addSoundOptions(LinearLayout col){
        LinearLayout box=card();
        box.addView(settingsHeader("音效设置",null,null));
        String[] titles={"互动音效","记账音效","机械键盘音","跟随手机静音模式"};
        String[] keys={LedgerSounds.TOUCH,LedgerSounds.BOOK,LedgerSounds.KEYS,LedgerSounds.FOLLOW};
        for(int i=0;i<keys.length;i++){
            box.addView(settingRow(titles[i],soundSwitch(keys[i]),null));
            box.addView(Ui.divider(this));
        }
        int current=getSharedPreferences(PREF,MODE_PRIVATE).getInt(LedgerSounds.VOLUME,LedgerSounds.DEFAULT_VOLUME);
        final TextView value=Ui.tv(this,current+"%",13,Ui.ACC,false);
        box.addView(settingRow("音效音量",value,null));
        android.widget.SeekBar slider=new android.widget.SeekBar(this);
        slider.setContentDescription("音效音量");
        slider.setMax(100);
        slider.setProgress(current);
        slider.setMinimumHeight(dp(48));
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(android.widget.SeekBar bar){}
            public void onStopTrackingTouch(android.widget.SeekBar bar){}
            public void onProgressChanged(android.widget.SeekBar bar,int number,boolean user){
                value.setText(number+"%");
                if(user) getSharedPreferences(PREF,MODE_PRIVATE).edit().putInt(LedgerSounds.VOLUME,number).apply();
            }
        });
        box.addView(slider);
        final TextView status=Ui.tv(this,"使用媒体音量。勿扰时不播放，后台自动记账不播放。",12,Ui.SUB,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.pad(status,this,16,6,16,14);
        final int[] cues={LedgerSounds.KEY,LedgerSounds.BACK,LedgerSounds.ENTER,
            LedgerSounds.EXPENSE,LedgerSounds.INCOME,LedgerSounds.DELETE,LedgerSounds.DONE,
            LedgerSounds.ERROR,LanCompanion.selected(this)?LedgerSounds.ICE:LedgerSounds.POP};
        final String[] labels={"数字键","退格与清空","保存键","支出","收入","删除","批量完成","写入失败",LanCompanion.selected(this)?"白龙·岚":"鲸鱼娘"};
        View preview=settingRow("试听音效",Ui.tv(this,"选择声音 ›",13,Ui.ACC,false),new View.OnClickListener(){
            @Override public void onClick(View v){
                AlertDialog.Builder b=new AlertDialog.Builder(MainActivity.this);
                b.setTitle("试听音效");
                b.setItems(labels,new android.content.DialogInterface.OnClickListener(){
                    public void onClick(android.content.DialogInterface dialog,int which){
                        String result=sounds.preview(cues[which]);
                        status.setText(labels[which]+" · "+result);
                        Toast.makeText(MainActivity.this,result,Toast.LENGTH_SHORT).show();
                    }
                });
                b.setNegativeButton("关闭",null);
                styledDialog(b);
            }
        });
        preview.setSoundEffectsEnabled(false);
        box.addView(preview);
        box.addView(status);
        col.addView(box);
    }

    void bookmarksReady(android.app.Dialog theatre) {
        renderKeepScroll();
        LanCompanion.offer(this,theatre);
    }

    void companionChanged(boolean lan) {
        fish.pause();
        renderKeepScroll();
        String exchange=lan ? "ds鲸鱼娘　那我先去吃饭啦！\n岚　……你刚才不是一直在吃吗？"
                : "岚　书签夹好了，交给你啦。\nds鲸鱼娘　收到！这次我把碗放下。";
        if(prefBool(K_SHOW_BUBBLE,true)) showHandoff(exchange);
    }

    private TextView handoff;
    private void showHandoff(String exchange) {
        final android.widget.FrameLayout root=findViewById(android.R.id.content);
        if(root==null)return;
        if(handoff!=null)root.removeView(handoff);
        final TextView card=Ui.tv(this,exchange,14,Ui.TEXT,false);
        handoff=card;
        card.setSingleLine(false);
        card.setBackground(Ui.round(this,Ui.SELECTED,16));
        card.setElevation(dp(7));
        card.setLineSpacing(dp(3),1);
        card.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.pad(card,this,16,12,16,12);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        lp.setMargins(dp(18),0,dp(18),dp(94));
        root.addView(card,lp);
        card.postDelayed(new Runnable(){
            @Override public void run(){
                root.removeView(card);
                if(handoff==card)handoff=null;
            }
        },3600);
    }

    private final FishBubbles fish = new FishBubbles();

    private void bindFish(ImageView image, TextView text, FishDialogues.Scene scene,
                          long income, long spent, long budget) {
        fish.bind(image, text, scene, income, spent, budget, fishCooldownMs(),
                prefBool(FishDialogues.K_TAP_ENABLED, FishDialogues.DEFAULT_TAP_ENABLED),
                prefBool(K_CHAR_ANIM, true), sounds);
    }

    private boolean compactSummary() {
        return getResources().getConfiguration().screenWidthDp < 380
                || getResources().getConfiguration().fontScale >= 1.2f;
    }

    private View buildHome() {
        stopCharAnimation();
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 4, 16, 44);

        TextView settings = linkButton("设置");
        settings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(3);
            }
        });
        col.addView(pageHeader("小账", 26, settings));
        col.addView(monthNavV2());

        long from = monthFrom(monthOffset);
        long to = monthTo(monthOffset);
        long[] sums = db.sums(from, to);
        long spent = sums[0];
        long income = sums[1];
        long balance = income - spent;
        boolean showChar = prefBool(K_SHOW_CHARACTER, true);
        boolean showBubble = prefBool(K_SHOW_BUBBLE, true);

        LinearLayout top = card();
        Ui.pad(top, this, 16, 16, 16, 16);
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        main.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = summaryAContent(monthBalanceLabel(), income, spent);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        main.addView(left);

        ImageView character = null;
        if (showChar) {
            character = new WhaleView(this);
            if(LanCompanion.selected(this)) character.setImageBitmap(LanCompanion.image(this,LanCompanion.BOOK));
            else character.setImageResource(characterRes());
            character.setScaleType(ImageView.ScaleType.FIT_CENTER);
            character.setClickable(false);
            character.setFocusable(false);
            character.setContentDescription(LanCompanion.selected(this)?"白龙·岚":"ds鲸鱼娘");
            boolean compact = compactSummary();
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    dp(compact ? 84 : 108), dp(compact ? 106 : 136));
            clp.leftMargin = dp(compact ? 4 : 8);
            main.addView(character, clp);
        }
        top.addView(main);
        if (showChar && !showBubble) bindFish(character,null,FishDialogues.Scene.HOME,income,spent,0);
        if (showChar && showBubble) {
            TextView bubble = Ui.tv(this, "", 12, Ui.TEXT, false);
            bindFish(character, bubble, FishDialogues.Scene.HOME, income, spent,
                    monthOffset == 0 ? budgetCents() : 0);
            Ui.pad(bubble, this, 12, 9, 12, 9);
            bubble.setBackground(Ui.round(this, Ui.SELECTED, 14));
            LinearLayout.LayoutParams blp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(10);
            top.addView(bubble, blp);
        }
        col.addView(top);

        col.addView(budgetBlock(income, spent));
        int reviewCount = db.pendingOpenCount();
        if (reviewCount > 0) {
            TextView review = linkButton("有 " + reviewCount + " 条自动记账待确认，未计入收支 ›");
            review.setSingleLine(false);
            review.setMinHeight(dp(48));
            review.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { AutoStatusPage.showPending(MainActivity.this); }
            });
            col.addView(review);
        }

        LinearLayout recentHead = new LinearLayout(this);
        recentHead.setOrientation(LinearLayout.HORIZONTAL);
        recentHead.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(recentHead, this, 4, 8, 4, 4);
        TextView rh = Ui.tv(this, "今日流水", 16, Ui.TEXT, true);
        rh.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        recentHead.addView(rh);
        TextView all = linkButton("全部 ›");
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetDetailFilters();
                switchTab(1);
            }
        });
        recentHead.addView(all);
        col.addView(recentHead);

        // 今日流水独立于上方月份：只看设备本地自然日，包含全部收支和来源。
        // listRange 的 SQL 是 ts DESC, id DESC，同一分钟的两笔也保持稳定顺序。
        List<Txn> rows = db.listRange(startOfDayOffset(0), startOfDayOffset(1));
        if (rows.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            Ui.pad(empty, this, 0, 32, 0, 32);
            TextView emptyText = Ui.tv(this, "今天还没有记录", 15, Ui.SUB, false);
            emptyText.setGravity(Gravity.CENTER);
            empty.addView(emptyText);
            TextView tip = Ui.tv(this, "点下方 ＋ 记一笔", 12, Ui.HINT, false);
            LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            empty.addView(tip, tlp);
            col.addView(empty);
        } else {
            LinearLayout recentCard = card();
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) recentCard.addView(Ui.divider(this));
                recentCard.addView(recentRow(rows.get(i)));
            }
            col.addView(recentCard);
        }

        if (character != null) startCharAnimation(character);
        sv.addView(col);
        attachScrollMemory(sv);
        return sv;
    }

    private LinearLayout pageHeader(String title, float sp, View right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 0, 12, 0, 4);
        TextView t = Ui.tv(this, title, sp, Ui.TEXT, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        if (right != null) row.addView(right);
        return row;
    }

    TextView linkButton(String text) {
        TextView t = Ui.tv(this, text, 13, Ui.ACC, false);
        Ui.pad(t, this, 8, 10, 8, 10);
        t.setMinHeight(dp(48));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private boolean prefBool(String key, boolean def) {
        return getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(key, def);
    }

    private String themeModeLabel() {
        String m = themeMode();
        if (THEME_DARK.equals(m)) return "深色";
        if (THEME_LIGHT.equals(m)) return "浅色";
        return "跟随系统";
    }

    private String monthLabelV2(int offset) {
        return new SimpleDateFormat("yyyy 年 M 月", Locale.CHINA).format(monthCal(offset).getTime());
    }

    private View monthNavV2() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 0, 0, 0, 6);
        TextView prev = Ui.tv(this, "‹", 22, Ui.SUB, false);
        prev.setGravity(Gravity.CENTER);
        prev.setMinWidth(dp(48));
        prev.setMinHeight(dp(48));
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                monthOffset--;
                renderKeepScroll();
            }
        });
        TextView label = Ui.tv(this, monthLabelV2(monthOffset), 14, Ui.TEXT, true);
        label.setGravity(Gravity.CENTER);
        label.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        label.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                monthOffset = 0;
                renderKeepScroll();
            }
        });
        TextView next = Ui.tv(this, "›", 22, Ui.SUB, false);
        next.setGravity(Gravity.CENTER);
        next.setMinWidth(dp(48));
        next.setMinHeight(dp(48));
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (monthOffset < 0) {
                    monthOffset++;
                    renderKeepScroll();
                }
            }
        });
        row.addView(prev);
        row.addView(label);
        row.addView(next);
        return row;
    }

    private View recentRow(final Txn t) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 16, 12, 16, 12);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String merchant = t.merchant == null ? "" : t.merchant.trim();
        String note = t.note == null ? "" : t.note.trim();
        String cat = t.category == null || t.category.trim().isEmpty()
                ? "其他" : t.category.trim();
        boolean placeholder = false;
        String rightName;
        if (!merchant.isEmpty()) rightName = merchant;
        else if (!note.isEmpty()) rightName = note;
        else {
            rightName = "未填写商户";
            placeholder = true;
        }
        String recentTitle = rightName.equals(cat) ? cat : (cat + " · " + rightName);
        left.addView(Ui.tv(this, recentTitle, 14, placeholder ? Ui.SUB : Ui.TEXT, false));
        left.addView(Ui.tv(this, timeLabel(t.ts) + " · " + Txn.sourceName(t.source),
                11, Ui.HINT, false));
        row.addView(left);
        String sign = t.kind == 1 ? "+" : "-";
        TextView amount = Ui.tv(this, sign + "¥" + Ui.money(t.cents), 16,
                t.kind == 1 ? Ui.INC : Ui.TEXT, true);
        row.addView(amount);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEntry(t);
            }
        });
        return row;
    }

    private View budgetBlock(long income, long spent) {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        long budget = sp.getLong(K_BUDGET, 0);
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(8);
        block.setLayoutParams(blp);
        Ui.pad(block, this, 4, 0, 4, 0);
        if (budget <= 0) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(48));
            TextView left = Ui.tv(this, "月预算", 13, Ui.SUB, false);
            left.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(left);
            row.addView(Ui.tv(this, "未设置 · 去设置 ›", 12, Ui.ACC, false));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showBudgetDialog();
                }
            });
            block.addView(row);
            return block;
        }
        long balance = BalanceMath.balance(income, spent);
        boolean over = BalanceMath.over(budget, balance);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView budgetTv = Ui.tv(this, "月预算 ¥" + Ui.money(budget), 12, Ui.SUB, false);
        budgetTv.setSingleLine(true);
        budgetTv.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1,
                TypedValue.COMPLEX_UNIT_SP);
        budgetTv.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(budgetTv);
        TextView remainTv = Ui.tv(this, BalanceMath.remainingText(budget, balance), 12,
                over ? Ui.EXP : Ui.SUB, true);
        remainTv.setSingleLine(true);
        remainTv.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1,
                TypedValue.COMPLEX_UNIT_SP);
        row.addView(remainTv);
        block.addView(row);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams barlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barlp.topMargin = dp(7);
        barlp.bottomMargin = dp(5);
        // 净占用 = max(0, -月结余)；条长限制在 0..budget，超限时文字另显示实际比例。
        float usedW = Math.max(0, Math.min(BalanceMath.netUsed(balance), budget));
        float restW = Math.max(0, budget - usedW);
        if (usedW > 0) {
            View used = new View(this);
            used.setBackground(Ui.round(this, over ? Ui.EXP : Ui.PRIMARY, 4));
            used.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, usedW));
            bar.addView(used);
        }
        if (restW > 0) {
            View rest = new View(this);
            rest.setBackground(Ui.round(this, Ui.LINE, 4));
            rest.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, restW));
            bar.addView(rest);
        }
        block.addView(bar, barlp);
        block.addView(Ui.tv(this, BalanceMath.usageText(budget, balance), 11,
                over ? Ui.EXP : (balance > 0 ? Ui.INC : Ui.HINT), false));
        return block;
    }

    private int characterRes() {
        int id = getResources().getIdentifier("character_review", "drawable", getPackageName());
        return id != 0 ? id : R.drawable.character_placeholder;
    }

    /** 统计页坐姿整图；资源缺失时退回首页立绘/占位。 */
    private int statsCharacterRes() {
        int id = getResources().getIdentifier("character_sit_review", "drawable", getPackageName());
        return id != 0 ? id : characterRes();
    }

    private void stopCharAnimation() {
        if (charAnimator != null) {
            charAnimator.cancel();
            charAnimator = null;
        }
    }

    private void startCharAnimation(View v) {
        if (!prefBool(K_CHAR_ANIM, true)) return;
        charAnimator = ObjectAnimator.ofFloat(v, "translationY", 0f, (float) -dp(4), 0f);
        charAnimator.setDuration(900);
        charAnimator.setRepeatCount(1);
        charAnimator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        charAnimator.start();
    }

    private View buildDetails() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 4, 16, 44);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        TextView searchToggle = linkButton(detailSearchOpen ? "收起" : "搜索");
        searchToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                detailSearchOpen = !detailSearchOpen;
                renderKeepScroll();
            }
        });
        actions.addView(searchToggle);
        TextView filter = linkButton("筛选");
        filter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFilterMenu();
            }
        });
        actions.addView(filter);
        col.addView(pageHeader("明细", 24, actions));

        if (detailSearchOpen) {
            LinearLayout searchRow = new LinearLayout(this);
            searchRow.setOrientation(LinearLayout.HORIZONTAL);
            searchRow.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(searchRow, this, 0, 2, 0, 2);
            final EditText search = new EditText(this);
            search.setText(detailQuery);
            search.setHint("搜索商户、分类、备注");
            search.setHintTextColor(Ui.HINT);
            search.setTextColor(Ui.TEXT);
            search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            search.setSingleLine(true);
            search.setInputType(InputType.TYPE_CLASS_TEXT);
            search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            search.setBackground(Ui.stroke(this, Ui.CARD, Ui.LINE, 14));
            Ui.pad(search, this, 12, 10, 12, 10);
            search.setMinHeight(dp(48));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            slp.rightMargin = dp(8);
            searchRow.addView(search, slp);
            search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override
                public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                    if (actionId == EditorInfo.IME_ACTION_SEARCH
                            || actionId == EditorInfo.IME_ACTION_DONE
                            || (event != null
                            && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                        applyDetailSearch(search);
                        return true;
                    }
                    return false;
                }
            });
            TextView apply = linkButton("搜索");
            apply.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyDetailSearch(search);
                }
            });
            searchRow.addView(apply);
            col.addView(searchRow);
        }

        if (detailTimeMode == 0) {
            col.addView(monthNavV2());
        } else {
            LinearLayout rangeRow = new LinearLayout(this);
            rangeRow.setOrientation(LinearLayout.HORIZONTAL);
            rangeRow.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(rangeRow, this, 4, 2, 4, 2);
            TextView range = Ui.tv(this, "时间：" + detailRangeLabel(), 13, Ui.TEXT, true);
            range.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rangeRow.addView(range);
            TextView reset = linkButton("重置");
            reset.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    resetDetailFilters();
                    renderTab();
                }
            });
            rangeRow.addView(reset);
            col.addView(rangeRow);
        }

        LinearLayout kindRow = new LinearLayout(this);
        kindRow.setOrientation(LinearLayout.HORIZONTAL);
        kindRow.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(kindRow, this, 0, 0, 0, 2);
        final int[] kindValues = {-1, 0, 1};
        final String[] kindNames = {"全部", "支出", "收入"};
        for (int i = 0; i < kindValues.length; i++) {
            final int k = kindValues[i];
            TextView chip = Ui.tv(this, kindNames[i], 12,
                    detailKind == k ? Ui.ACC : Ui.SUB, detailKind == k);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(48));
            chip.setMinimumWidth(dp(56));
            Ui.pad(chip, this, 12, 4, 12, 4);
            Ui.styleChip(chip, detailKind == k);
            LinearLayout.LayoutParams klp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            klp.rightMargin = dp(4);
            chip.setLayoutParams(klp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    detailKind = k;
                    if (k >= 0 && detailCategory != null) {
                        boolean ok = false;
                        for (String c : Rules.categoriesFor(k)) {
                            if (c.equals(detailCategory)) {
                                ok = true;
                                break;
                            }
                        }
                        if (!ok) detailCategory = null;
                    }
                    renderTab();
                }
            });
            kindRow.addView(chip);
        }
        TextView spacer = new TextView(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        kindRow.addView(spacer);
        TextView sourceLink = linkButton("来源：" + detailSourceLabel() + " ▾");
        sourceLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSourcePicker();
            }
        });
        kindRow.addView(sourceLink);
        col.addView(kindRow);

        if (isDetailFilterActive()) {
            LinearLayout banner = new LinearLayout(this);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(banner, this, 4, 0, 4, 0);
            TextView b = Ui.tv(this, "筛选：" + detailFilterSummary(), 11, Ui.HINT, false);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            banner.addView(b);
            TextView clear = linkButton("清除");
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    resetDetailFilters();
                    renderTab();
                }
            });
            banner.addView(clear);
            col.addView(banner);
        }

        List<Txn> filtered = detailFiltered();
        long spent = 0;
        long income = 0;
        for (Txn t : filtered) {
            if (t.kind == 0) spent += t.cents;
            else income += t.cents;
        }
        LinearLayout sumCard = card();
        Ui.pad(sumCard, this, 16, 14, 16, 14);
        sumCard.addView(summaryBContent(detailBalanceLabel(), income, spent));
        col.addView(sumCard);

        if (filtered.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            Ui.pad(empty, this, 0, 48, 0, 30);
            empty.addView(Ui.tv(this, isDetailFilterActive() ? "没有符合条件的记录"
                    : "这个月还没有记录", 15, Ui.SUB, false));
            TextView tip = Ui.tv(this, isDetailFilterActive() ? "调整筛选条件，或清除筛选"
                    : "点下方 ＋ 记一笔", 12, Ui.HINT, false);
            LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            empty.addView(tip, tlp);
            if (isDetailFilterActive()) {
                TextView clear = linkButton("清除筛选");
                clear.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        resetDetailFilters();
                        renderTab();
                    }
                });
                empty.addView(clear);
            }
            col.addView(empty);
        } else {
            buildGroups(col, filtered, listPeriod == 1);
        }

        sv.addView(col);
        attachScrollMemory(sv);
        return sv;
    }

    private void applyDetailSearch(EditText search) {
        detailQuery = search.getText().toString().trim();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        renderTab();
    }

    private long startOfDayOffset(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, offset);
        return c.getTimeInMillis();
    }

    private long detailFrom() {
        switch (detailTimeMode) {
            case 1:
                return startOfDayOffset(-6);
            case 2:
                return startOfDayOffset(-29);
            case 3:
                return 0;
            case 4:
                return detailCustomFrom;
            default:
                return monthFrom(monthOffset);
        }
    }

    private long detailTo() {
        switch (detailTimeMode) {
            case 1:
            case 2:
                return startOfDayOffset(1);
            case 3:
                return Long.MAX_VALUE;
            case 4:
                return detailCustomTo;
            default:
                return monthTo(monthOffset);
        }
    }

    private String detailRangeLabel() {
        switch (detailTimeMode) {
            case 1:
                return "近 7 天";
            case 2:
                return "近 30 天";
            case 3:
                return "全部时间";
            case 4:
                return detailCustomLabel == null || detailCustomLabel.isEmpty()
                        ? "统计周期" : detailCustomLabel;
            default:
                return monthLabelV2(monthOffset);
        }
    }

    private String detailSourceLabel() {
        return detailSource < 0 ? "全部" : Txn.sourceName(detailSource);
    }

    private String detailTimeOptionLabel() {
        switch (detailTimeMode) {
            case 1:
                return "近 7 天";
            case 2:
                return "近 30 天";
            case 3:
                return "全部时间";
            case 4:
                return "统计周期" + (detailCustomLabel.isEmpty() ? "" : "（" + detailCustomLabel + "）");
            default:
                return "按当前选择的月份";
        }
    }

    private boolean isDetailFilterActive() {
        return !detailQuery.isEmpty() || detailKind >= 0 || detailCategory != null
                || detailMerchant != null
                || detailSource >= 0 || detailTimeMode != 0;
    }

    private List<Txn> detailFiltered() {
        List<Txn> raw = db.listRange(detailFrom(), detailTo());
        if (!isDetailFilterActive()) return raw;
        List<Txn> out = new java.util.ArrayList<Txn>();
        String q = detailQuery.toLowerCase(Locale.ROOT);
        for (Txn t : raw) {
            if (detailKind >= 0 && t.kind != detailKind) continue;
            if (detailCategory != null && !detailCategory.equals(t.category)) continue;
            if (detailMerchant != null
                    && !detailMerchant.equals(t.merchant == null ? "" : t.merchant.trim())) continue;
            if (detailSource >= 0 && t.source != detailSource) continue;
            if (!q.isEmpty()) {
                String hay = ((t.merchant == null ? "" : t.merchant) + " "
                        + (t.category == null ? "" : t.category) + " "
                        + (t.note == null ? "" : t.note)).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(t);
        }
        return out;
    }

    private String detailFilterSummary() {
        List<String> parts = new java.util.ArrayList<String>();
        if (!detailQuery.isEmpty()) {
            String q = detailQuery.length() > 14
                    ? detailQuery.substring(0, 14) + "…" : detailQuery;
            parts.add("搜索“" + q + "”");
        }
        if (detailKind == 0) parts.add("支出");
        else if (detailKind == 1) parts.add("收入");
        if (detailCategory != null) parts.add("分类：" + detailCategory);
        if (detailMerchant != null) {
            parts.add("商户：" + (detailMerchant.isEmpty() ? "未填写商户" : detailMerchant));
        }
        if (detailSource >= 0) parts.add("来源：" + detailSourceLabel());
        if (detailTimeMode != 0) parts.add("时间：" + detailTimeOptionLabel());
        StringBuilder sb = new StringBuilder();
        for (String s : parts) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(s);
        }
        return sb.toString();
    }

    private void resetDetailFilters() {
        detailQuery = "";
        detailKind = -1;
        detailCategory = null;
        detailMerchant = null;
        detailSource = -1;
        detailTimeMode = 0;
        detailCustomFrom = 0;
        detailCustomTo = 0;
        detailCustomLabel = "";
        detailSearchOpen = false;
    }

    private String[] categoryChoices() {
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>();
        if (detailKind == 1) {
            for (String c : Rules.categoriesFor(1)) set.add(c);
        } else if (detailKind == 0) {
            for (String c : Rules.categoriesFor(0)) set.add(c);
        } else {
            for (String c : Rules.categoriesFor(0)) set.add(c);
            for (String c : Rules.categoriesFor(1)) set.add(c);
        }
        String[] out = new String[set.size() + 1];
        out[0] = "全部分类";
        int i = 1;
        for (String c : set) out[i++] = c;
        return out;
    }

    private void chooseDialog(String title, String[] options, int selected,
                              final IntChoice callback) {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(title);
        final AlertDialog[] holder = new AlertDialog[1];
        b.setSingleChoiceItems(options, selected, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (holder[0] != null) holder[0].dismiss();
                callback.onChoice(which);
            }
        });
        b.setNegativeButton("取消", null);
        holder[0] = styledDialog(b);
    }

    private void showFilterMenu() {
        String[] items = {
                "分类：" + (detailCategory == null ? "全部" : detailCategory),
                "时间：" + detailTimeOptionLabel(),
                "来源：" + detailSourceLabel(),
                "分组：" + (listPeriod == 1 ? "按周" : "按天"),
                "清除全部筛选"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("筛选");
        final AlertDialog[] holder = new AlertDialog[1];
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (holder[0] != null) holder[0].dismiss();
                if (which == 0) showCategoryPicker();
                else if (which == 1) showTimePicker();
                else if (which == 2) showSourcePicker();
                else if (which == 3) showGroupingPicker();
                else {
                    resetDetailFilters();
                    renderTab();
                }
            }
        });
        b.setNegativeButton("关闭", null);
        holder[0] = styledDialog(b);
    }

    private void showCategoryPicker() {
        final String[] options = categoryChoices();
        int selected = 0;
        if (detailCategory != null) {
            for (int i = 1; i < options.length; i++) {
                if (options[i].equals(detailCategory)) {
                    selected = i;
                    break;
                }
            }
        }
        chooseDialog("分类", options, selected, new IntChoice() {
            @Override
            public void onChoice(int index) {
                detailCategory = index == 0 ? null : options[index];
                renderTab();
            }
        });
    }

    private void showTimePicker() {
        String[] options = {"按当前选择的月份", "近 7 天", "近 30 天", "全部时间"};
        int selected = detailTimeMode <= 3 ? detailTimeMode : -1;
        chooseDialog("时间", options, selected, new IntChoice() {
            @Override
            public void onChoice(int index) {
                detailTimeMode = index;
                detailCustomFrom = 0;
                detailCustomTo = 0;
                detailCustomLabel = "";
                renderTab();
            }
        });
    }

    private void showSourcePicker() {
        String[] options = {"全部来源", "自动", "手动", "导入"};
        chooseDialog("来源", options, detailSource + 1, new IntChoice() {
            @Override
            public void onChoice(int index) {
                detailSource = index - 1;
                renderTab();
            }
        });
    }

    private void showGroupingPicker() {
        String[] options = {"按天", "按周"};
        chooseDialog("分组", options, listPeriod, new IntChoice() {
            @Override
            public void onChoice(int index) {
                listPeriod = index;
                listCollapsedAll = false;
                collapsedDays.clear();
                renderKeepScroll();
            }
        });
    }

    private interface IntChoice {
        void onChoice(int index);
    }

    private View buildStatsV2() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 4, 16, 44);

        col.addView(pageHeader("统计", 24, statsPeriodTabs()));
        col.addView(statsDateNav());
        col.addView(statsSummaryCard());
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final StatsCharts charts = new StatsCharts(this, db, statsPeriod, statsFrom(), statsTo());
        col.addView(StatsTabs.create(this, statsTab, new StatsTabs.OnSelect() {
            @Override public void select(int index) {
                statsTab = index;
                resetStatsRankingExpand();
                charts.render(body, statsTab);
            }
        }));
        col.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        charts.render(body, statsTab);
        sv.addView(col);
        attachScrollMemory(sv);
        return sv;
    }

    private View statsPeriodTabs() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"月", "周", "年"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView chip = Ui.tv(this, names[i], 12, Ui.SUB, false);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(48));
            chip.setMinimumWidth(dp(48));
            Ui.pad(chip, this, 12, 4, 12, 4);
            Ui.styleChip(chip, statsPeriod == idx);
            LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx == statsPeriod) return;
                    statsPeriod = idx;
                    statsOffset = 0;
                    resetStatsRankingExpand();
                    renderTab();
                }
            });
            row.addView(chip);
        }
        return row;
    }

    private View statsDateNav() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 0, 0, 0, 2);
        TextView prev = Ui.tv(this, "‹", 22, Ui.SUB, false);
        prev.setGravity(Gravity.CENTER);
        prev.setMinWidth(dp(48));
        prev.setMinHeight(dp(48));
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                statsOffset--;
                resetStatsRankingExpand();
                renderTab();
            }
        });
        TextView label = Ui.tv(this, statsRangeLabel(), 14, Ui.TEXT, true);
        label.setGravity(Gravity.CENTER);
        label.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        label.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                statsOffset = 0;
                resetStatsRankingExpand();
                renderTab();
            }
        });
        TextView next = Ui.tv(this, "›", 22, Ui.SUB, false);
        next.setGravity(Gravity.CENTER);
        next.setMinWidth(dp(48));
        next.setMinHeight(dp(48));
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (statsOffset < 0) {
                    statsOffset++;
                    resetStatsRankingExpand();
                    renderTab();
                }
            }
        });
        row.addView(prev);
        row.addView(label);
        row.addView(next);
        return row;
    }

    private View statsSummaryCard() {
        long from = statsFrom();
        long to = statsTo();
        long[] s = db.sums(from, to);
        long spent = s[0];
        long income = s[1];
        boolean showChar = prefBool(K_SHOW_CHARACTER, true);

        FrameLayout stage = new FrameLayout(this);
        LinearLayout.LayoutParams slp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = dp(12);
        stage.setLayoutParams(slp);
        stage.setClipChildren(false);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        final boolean compact = compactSummary();
        final int charW = compact ? 72 : 89;
        final int charH = compact ? 84 : 104;
        final int charTop = 4;
        // 卡片上沿约为整图高度的 73%（104×0.73≈76dp）；上方留出角色空间。
        final int cardTop = showChar ? charTop + Math.round(charH * 0.73f) : 0;
        // Reserve the seated mascot width only on the numeric summary.
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(cardTop);
        stage.addView(card, clp);

        LinearLayout numbers = summaryAContent(statsBalanceLabel(), income, spent);
        if (showChar) numbers.setPadding(0, 0, dp(charW - 2), 0);
        card.addView(numbers);

        ImageView character = null;
        if (showChar) {
            character = new WhaleView(this);
            if(LanCompanion.selected(this)) character.setImageBitmap(LanCompanion.image(this,LanCompanion.SIT));
            else character.setImageResource(statsCharacterRes());
            character.setScaleType(ImageView.ScaleType.FIT_CENTER);
            character.setClickable(false);
            character.setFocusable(false);
            character.setContentDescription(LanCompanion.selected(this)?"白龙·岚":"ds鲸鱼娘");
            FrameLayout.LayoutParams chlp = new FrameLayout.LayoutParams(dp(charW), dp(charH),
                    Gravity.TOP | Gravity.END);
            chlp.topMargin = dp(charTop);
            chlp.rightMargin = dp(8);
            stage.addView(character, chlp);
            if (prefBool(K_SHOW_BUBBLE, true)) {
                TextView message = Ui.tv(this, "", 12, Ui.TEXT, false);
                Ui.pad(message, this, 10, 7, 10, 7);
                message.setBackground(Ui.round(this, Ui.SELECTED, 14));
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                params.topMargin = dp(10);
                message.setSingleLine(false);
                card.addView(message, params);
                bindFish(character, message, FishDialogues.Scene.STATS, income, spent,
                        statsPeriod == 0 && statsOffset == 0 ? budgetCents() : 0);
            } else bindFish(character,null,FishDialogues.Scene.STATS,income,spent,0);
        }
        if (character != null) startCharAnimation(character);
        return stage;
    }

    private long statsYearFrom(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.MONTH, Calendar.JANUARY);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.YEAR, offset);
        return c.getTimeInMillis();
    }

    private long statsFrom() {
        if (statsPeriod == 0) return monthFrom(statsOffset);
        if (statsPeriod == 1) return TrendSeries.weekBoundary(System.currentTimeMillis(), statsOffset);
        return statsYearFrom(statsOffset);
    }

    private long statsTo() {
        if (statsPeriod == 0) return monthTo(statsOffset);
        if (statsPeriod == 1) return TrendSeries.weekBoundary(System.currentTimeMillis(), statsOffset + 1);
        return statsYearFrom(statsOffset + 1);
    }

    private String statsRangeLabel() {
        if (statsPeriod == 0) return monthLabelV2(statsOffset);
        if (statsPeriod == 1) {
            long from = statsFrom();
            long to = statsTo() - 1;
            SimpleDateFormat f = new SimpleDateFormat("M 月 d 日", Locale.CHINA);
            return f.format(new Date(from)) + " - " + f.format(new Date(to));
        }
        return new SimpleDateFormat("yyyy 年", Locale.CHINA).format(new Date(statsFrom()));
    }

    private String statsBalanceLabel() {
        if (statsPeriod == 0) return statsOffset == 0 ? "本月结余" : "当月结余";
        if (statsPeriod == 1) return statsOffset == 0 ? "本周结余" : "当周结余";
        return statsOffset == 0 ? "本年结余" : "当年结余";
    }

    void openDetailsFromStats(String category, int kind) {
        resetDetailFilters();
        detailKind = kind;
        detailCategory = category;
        detailTimeMode = 4;
        detailCustomFrom = statsFrom();
        detailCustomTo = statsTo();
        detailCustomLabel = statsRangeLabel();
        detailReturnToStats = true;
        switchTab(1);
    }

    void openMerchantDetailsFromStats(String merchant, int kind) {
        resetDetailFilters();
        detailKind = kind;
        detailMerchant = merchant == null ? "" : merchant.trim();
        detailTimeMode = 4;
        detailCustomFrom = statsFrom();
        detailCustomTo = statsTo();
        detailCustomLabel = statsRangeLabel();
        detailReturnToStats = true;
        switchTab(1);
    }

    private void resetStatsRankingExpand() {
        statsMerchantExpanded = false;
        statsIncomeExpanded = false;
    }

    private View buildSettingsV2() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 4, 16, 44);
        col.addView(pageHeader("设置", 24, null));

        // ---- 自动记账 ----
        LinearLayout auto = card();
        final boolean access = Notify.listenerEnabled(this);
        final boolean a11y = accessibilityEnabled();
        auto.addView(settingsHeader("自动记账", "运行状态 ›", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAutoStatusDialog();
            }
        }));
        auto.addView(Ui.divider(this));
        auto.addView(settingRow("通知读取",
                Ui.tv(this, (access ? "已授权" : "未开启") + " ›", 12,
                        access ? Ui.INC : Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openListenerSettings();
                    }
                }));
        auto.addView(Ui.divider(this));
        auto.addView(settingRow("无障碍读屏",
                Ui.tv(this, (a11y ? "已开启" : "未开启") + " ›", 12,
                        a11y ? Ui.INC : Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAccessibilitySettings();
                    }
                }));
        auto.addView(Ui.divider(this));
        Switch a11yAlertSw = new Switch(this);
        a11yAlertSw.setChecked(Notify.a11yAlertEnabled(this));
        a11yAlertSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(Notify.K_A11Y_ALERT, isChecked).apply();
                if (!isChecked) Notify.cancelA11yOff(MainActivity.this);
            }
        });
        auto.addView(settingRow("无障碍关闭提醒", a11yAlertSw, null));
        auto.addView(Ui.divider(this));
        Switch confirmSw = new Switch(this);
        confirmSw.setChecked(Notify.confirmEnabled(this));
        confirmSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(Notify.K_CONFIRM, isChecked).apply();
            }
        });
        auto.addView(settingRow("记账后通知", confirmSw, null));
        auto.addView(Ui.divider(this));
        Switch dedupSw = new Switch(this);
        dedupSw.setChecked(getSharedPreferences(PREF, MODE_PRIVATE)
                .getBoolean(LedgerService.K_DEDUP, true));
        dedupSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(LedgerService.K_DEDUP, isChecked).apply();
            }
        });
        auto.addView(settingRow("跨应用同额待确认", dedupSw, null));
        auto.addView(Ui.divider(this));
        auto.addView(settingRow("电池优化与诊断记录",
                Ui.tv(this, "›", 16, Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showBatteryLogsDialog();
                    }
                }));
        auto.addView(Ui.divider(this));
        TextView autoHint = Ui.tv(this,
                "权限说明：通知读取与无障碍读屏仅在本机处理，不上传；拒绝任一权限不影响手动记账和账单导入。",
                11, Ui.HINT, false);
        Ui.pad(autoHint, this, 16, 10, 16, 12);
        auto.addView(autoHint);
        col.addView(auto);

        // ---- 外观与角色 ----
        LinearLayout look = card();
        look.addView(settingsHeader("外观与角色", null, null));
        look.addView(settingRow("主题",
                Ui.tv(this, themeModeLabel() + " ›", 12, Ui.ACC, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showThemePicker();
                    }
                }));
        look.addView(Ui.divider(this));
        final Switch charSw = new Switch(this);
        final Switch bubbleSw = new Switch(this);
        final Switch animSw = new Switch(this);
        final Switch tapSw = new Switch(this);
        final TextView fishCooldownValue = Ui.tv(this,
                FishDialogues.cooldownLabel(fishCooldownMs()), 12, Ui.ACC, false);
        final View fishCooldownRow = settingRow("台词冷却", fishCooldownValue,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showFishCooldownPicker(fishCooldownValue);
                    }
                });
        boolean showChar = prefBool(K_SHOW_CHARACTER, true);
        charSw.setChecked(showChar);
        bubbleSw.setChecked(prefBool(K_SHOW_BUBBLE, true));
        animSw.setChecked(prefBool(K_CHAR_ANIM, true));
        tapSw.setChecked(prefBool(FishDialogues.K_TAP_ENABLED, FishDialogues.DEFAULT_TAP_ENABLED));
        bubbleSw.setEnabled(showChar);
        bubbleSw.setAlpha(showChar ? 1f : 0.35f);
        animSw.setEnabled(showChar);
        animSw.setAlpha(showChar ? 1f : 0.35f);
        tapSw.setEnabled(showChar);
        tapSw.setAlpha(showChar ? 1f : 0.35f);
        fishCooldownRow.setEnabled(showChar);
        fishCooldownRow.setAlpha(showChar ? 1f : 0.35f);
        charSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(K_SHOW_CHARACTER, isChecked).apply();
                bubbleSw.setEnabled(isChecked);
                bubbleSw.setAlpha(isChecked ? 1f : 0.35f);
                animSw.setEnabled(isChecked);
                animSw.setAlpha(isChecked ? 1f : 0.35f);
                tapSw.setEnabled(isChecked);
                tapSw.setAlpha(isChecked ? 1f : 0.35f);
                fishCooldownRow.setEnabled(isChecked);
                fishCooldownRow.setAlpha(isChecked ? 1f : 0.35f);
            }
        });
        bubbleSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(K_SHOW_BUBBLE, isChecked).apply();
            }
        });
        animSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(K_CHAR_ANIM, isChecked).apply();
            }
        });
        tapSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(FishDialogues.K_TAP_ENABLED, isChecked).apply();
            }
        });
        look.addView(settingRow(LanCompanion.unlocked(this)?"显示看板娘":"显示 ds鲸鱼娘", charSw, null));
        LanCompanion.addSelector(this,look);
        look.addView(Ui.divider(this));
        look.addView(settingRow("对话气泡", bubbleSw, null));
        look.addView(Ui.divider(this));
        look.addView(settingRow("角色动效", animSw, null));
        look.addView(Ui.divider(this));
        look.addView(settingRow("触摸互动", tapSw, null));
        look.addView(Ui.divider(this));
        look.addView(fishCooldownRow);

        look.addView(Ui.divider(this));
        look.addView(settingRow("场景台词预览",
                Ui.tv(this, "›", 16, Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showFishScenePicker();
                    }
                }));
        TextView fishHint = Ui.tv(this,
                "试试连点、长按、在头顶轻划或左右滑动。冷却只限制换台词。",
                11, Ui.HINT, false);
        Ui.pad(fishHint, this, 16, 0, 16, 12);
        look.addView(fishHint);
        col.addView(look);
        addSoundOptions(col);

        // ---- 预算与数据 ----
        LinearLayout data = card();
        data.addView(settingsHeader("预算与数据", null, null));
        final long bud = budgetCents();
        data.addView(settingRow("月度预算",
                Ui.tv(this, (bud <= 0 ? "未设置" : "¥" + Ui.money(bud)) + " ›", 12,
                        bud <= 0 ? Ui.HINT : Ui.ACC, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showBudgetDialog();
                    }
                }));
        TextView budHint = Ui.tv(this,
                "预算剩余 = 月预算 + 月结余；收入会抵扣预算，剩余为负才超限；超限时只提醒一次。",
                11, Ui.HINT, false);
        Ui.pad(budHint, this, 16, 0, 16, 12);
        data.addView(budHint);
        data.addView(Ui.divider(this));
        data.addView(settingRow("数据管理与导出",
                Ui.tv(this, "›", 16, Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showDataManagementDialog();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("关于小账 · 形象鸣谢",
                Ui.tv(this, "›", 16, Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showAboutDialog();
                    }
                }));
        col.addView(data);

        sv.addView(col);
        attachScrollMemory(sv);
        return sv;
    }

    private View settingsHeader(String title, String linkText, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        Ui.pad(row, this, 16, 12, 12, 4);
        TextView t = Ui.tv(this, title, 15, Ui.TEXT, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        if (linkText != null) row.addView(Ui.tv(this, linkText, 12, Ui.ACC, false));
        if (click != null) row.setOnClickListener(click);
        return row;
    }

    private void showAutoStatusDialog() {
        AutoStatusPage.show(this);
    }

    private void showBatteryLogsDialog() {
        boolean ok = ignoringBatteryOptimizations();
        final String[] items = {
                "电池优化：" + (ok ? "已允许" : "未允许"),
                "诊断记录（脱敏，最近 100 条） ›"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("电池优化与诊断记录");
        final AlertDialog[] holder = new AlertDialog[1];
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (holder[0] != null) holder[0].dismiss();
                if (which == 0) requestIgnoreBattery();
                else AutoStatusPage.showDiagnostics(MainActivity.this);
            }
        });
        b.setNegativeButton("关闭", null);
        holder[0] = styledDialog(b);
    }

    private void showDataManagementDialog() {
        final String[] items = {
                "导出 CSV",
                "清空商户记忆（" + db.countMerchantRules() + " 个）",
                "按当前规则重新分类",
                "合并重复记录",
                "清空全部数据"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("数据管理与导出（" + db.countAll() + " 条账目）");
        final AlertDialog[] holder = new AlertDialog[1];
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (holder[0] != null) holder[0].dismiss();
                if (which == 0) doExport();
                else if (which == 1) confirmClearMemory();
                else if (which == 2) confirmReclassify();
                else if (which == 3) confirmMergeDup();
                else confirmClearAll();
            }
        });
        b.setNegativeButton("关闭", null);
        holder[0] = styledDialog(b);
    }

    private void showAboutDialog() {
        String version = "2.0.0";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        NightShift.about(this, version, sounds);
    }

    private void showThemePicker() {
        String mode = themeMode();
        int selected = THEME_SYSTEM.equals(mode) ? 0 : (THEME_LIGHT.equals(mode) ? 1 : 2);
        String[] options = {"跟随系统", "浅色", "深色"};
        chooseDialog("主题", options, selected, new IntChoice() {
            @Override
            public void onChoice(int index) {
                SharedPreferences.Editor ed = getSharedPreferences(PREF, MODE_PRIVATE).edit();
                if (index == 0) {
                    ed.putString(K_THEME_MODE, THEME_SYSTEM).remove(K_DARK);
                } else if (index == 1) {
                    ed.putString(K_THEME_MODE, THEME_LIGHT).putBoolean(K_DARK, false);
                } else {
                    ed.putString(K_THEME_MODE, THEME_DARK).putBoolean(K_DARK, true);
                }
                ed.apply();
                recreate();
            }
        });
    }

    /** 读取并归一化点击冷却；非法存储值回落 6 秒。 */
    private long fishCooldownMs() {
        long stored = getSharedPreferences(PREF, MODE_PRIVATE)
                .getLong(FishDialogues.K_COOLDOWN_MS, FishDialogues.DEFAULT_COOLDOWN_MS);
        return FishDialogues.normalizeCooldown(stored);
    }

    /** 设置页：选择点击冷却（3/6/12 秒）。 */
    private void showFishCooldownPicker(final TextView valueView) {
        chooseDialog("台词冷却", FishDialogues.cooldownLabels(),
                FishDialogues.cooldownIndex(fishCooldownMs()), new IntChoice() {
                    @Override
                    public void onChoice(int index) {
                        long[] options = FishDialogues.cooldownOptions();
                        int safe = Math.max(0, Math.min(index, options.length - 1));
                        long picked = options[safe];
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putLong(FishDialogues.K_COOLDOWN_MS, picked).apply();
                        valueView.setText(FishDialogues.cooldownLabel(picked));
                    }
                });
    }

    /** 设置页：先选首页/统计场景，再预览该场景的预览稿台词。 */
    private void showFishScenePicker() {
        chooseDialog("场景台词预览（选一个场景）",
                new String[]{LanCompanion.selected(this)?"首页 · 抱书":"首页 · 捧碗", "统计 · 坐姿"}, 0, new IntChoice() {
                    @Override
                    public void onChoice(int index) {
                        showFishScenePreview(index == 0
                                ? FishDialogues.Scene.HOME : FishDialogues.Scene.STATS);
                    }
                });
    }

    private void showFishScenePreview(FishDialogues.Scene scene) {
        if(LanCompanion.selected(this)){
            boolean stats=scene==FishDialogues.Scene.STATS;
            AlertDialog.Builder preview=new AlertDialog.Builder(this);
            preview.setTitle(stats?"岚 · 统计台词":"岚 · 首页台词");
            preview.setMessage(LanLines.preview(stats));
            preview.setPositiveButton("知道了",null);
            styledDialog(preview);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(FishDialogues.COPY_STATUS).append(" · 不评价消费\n");
        FishDialogues.Mood[] moods = {
                FishDialogues.Mood.EMPTY, FishDialogues.Mood.NORMAL,
                FishDialogues.Mood.POSITIVE, FishDialogues.Mood.OVER_BUDGET
        };
        for (FishDialogues.Mood mood : moods) {
            sb.append("\n【").append(FishDialogues.moodLabel(mood)).append("】\n");
            for (String line : FishDialogues.lines(scene, mood)) {
                sb.append("· ").append(line).append("\n");
            }
        }
        WhaleLines.preview(sb,scene==FishDialogues.Scene.STATS);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(FishDialogues.sceneLabel(scene) + "台词（预览）");
        b.setMessage(sb.toString().trim());
        b.setPositiveButton("知道了", null);
        styledDialog(b);
    }

    void showEntry(Txn existing) {
        showEntry(existing, 0);
    }

    private void showEntry(Txn existing, int initialTab) {
        if (entryDialog != null && entryDialog.isShowing()) {
            dismissEntry();
        }
        entryExisting = existing;
        if (existing != null) {
            entryKind = existing.kind;
            entryAmount = Ui.plain(existing.cents);
            entryCategory = existing.category;
            entryMerchant = existing.merchant == null ? "" : existing.merchant;
            entryNote = existing.note == null ? "" : existing.note;
            entryCal = Calendar.getInstance();
            entryCal.setTimeInMillis(existing.ts);
            entryDirty = false;
        } else {
            entryKind = 0;
            entryAmount = "";
            entryCategory = "餐饮";
            entryMerchant = "";
            entryNote = "";
            entryCal = Calendar.getInstance();
            entryDirty = false;
        }
        entryTab = existing == null ? initialTab : 0;
        EntryDialog d = new EntryDialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        entryContainer = new FrameLayout(this);
        entryContainer.setBackgroundColor(Ui.BG);
        entryContainer.setFitsSystemWindows(true);
        d.setContentView(entryContainer);
        d.setCanceledOnTouchOutside(false);
        d.setCancelable(false);
        entryDialog = d;
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setStatusBarColor(Ui.BG);
            w.setNavigationBarColor(Ui.BG);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        refreshEntry();
    }

    private void refreshEntry() {
        if (entryContainer == null) return;
        entryAmountView = null;
        entryContainer.removeAllViews();
        entryContainer.addView(buildEntryRoot(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View buildEntryRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.addView(buildEntryHeader());
        if (entryExisting == null) root.addView(buildEntryTabs());
        View body;
        if (entryExisting == null && entryTab != 0) {
            body = buildEntryModePanel();
        } else {
            body = buildEntryManualPanel();
        }
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private View buildEntryHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 8, 8, 8, 4);
        TextView close = Ui.tv(this, "×", 26, Ui.SUB, false);
        close.setGravity(Gravity.CENTER);
        close.setMinWidth(dp(48));
        close.setMinHeight(dp(48));
        close.setContentDescription("关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeEntry();
            }
        });
        row.addView(close);
        TextView title = Ui.tv(this, entryExisting == null ? "记一笔" : "编辑账目",
                19, Ui.TEXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(title);
        if (entryExisting != null) {
            TextView del = Ui.tv(this, "删除", 13, Ui.EXP, false);
            del.setGravity(Gravity.CENTER);
            del.setMinHeight(dp(48));
            Ui.pad(del, this, 10, 0, 6, 0);
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDeleteEntry();
                }
            });
            row.addView(del);
        }
        return row;
    }

    private View buildEntryTabs() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(row, this, 12, 0, 12, 4);
        String[] names = {"手动记账", "截图识别", "导入账单"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView tab = Ui.tv(this, names[i], 13, Ui.SUB, false);
            tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(48));
            Ui.pad(tab, this, 4, 4, 4, 4);
            Ui.styleChip(tab, entryTab == idx);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(3);
            lp.rightMargin = dp(3);
            tab.setLayoutParams(lp);
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    entryTab = idx;
                    refreshEntry();
                }
            });
            row.addView(tab);
        }
        return row;
    }

    private View buildEntryManualPanel() {
        // 矮屏：把金额类型与金额合一行、时间与备注合一行，保留固定自定义键盘。
        boolean compact = getResources().getConfiguration().screenHeightDp < 700;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout amountWrap = new LinearLayout(this);
        amountWrap.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(amountWrap, this, 16, compact ? 2 : 4, 16, 0);
        amountWrap.addView(buildEntryAmountCard(compact));
        panel.addView(amountWrap);

        ScrollView formScroll = new ScrollView(this);
        formScroll.setFillViewport(true);
        formScroll.setClipToPadding(false);
        LinearLayout formWrap = new LinearLayout(this);
        formWrap.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(formWrap, this, 16, compact ? 6 : 10, 16, compact ? 4 : 8);
        formWrap.addView(buildEntryFormCard(compact));
        formScroll.addView(formWrap);
        panel.addView(formScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        panel.addView(buildEntryKeypad(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(232)));
        return panel;
    }

    private TextView entryTypeToggle(final int kind, String label) {
        TextView chip = Ui.tv(this, label, 13, Ui.SUB, false);
        chip.setGravity(Gravity.CENTER);
        chip.setMinHeight(dp(48));
        chip.setMinimumWidth(dp(64));
        Ui.pad(chip, this, 12, 6, 12, 6);
        Ui.styleChip(chip, entryKind == kind);
        LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setEntryKind(kind);
            }
        });
        return chip;
    }

    private View buildEntryAmountCard(boolean compact) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        Ui.pad(card, this, 16, compact ? 6 : 10, 16, compact ? 8 : 14);

        String[] types = {"支出", "收入"};
        TextView amount;
        if (compact) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < types.length; i++) {
                row.addView(entryTypeToggle(i, types[i]));
            }
            TextView yen = Ui.tv(this, "¥", 20, Ui.SUB, false);
            LinearLayout.LayoutParams yenLp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            yenLp.leftMargin = dp(4);
            row.addView(yen, yenLp);
            amount = Ui.tv(this, "0.00", 30, Ui.TEXT, true);
            amount.setGravity(Gravity.END);
            amount.setSingleLine(true);
            amount.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            amount.setAutoSizeTextTypeUniformWithConfiguration(18, 32, 1,
                    TypedValue.COMPLEX_UNIT_SP);
            row.addView(amount);
            card.addView(row);
        } else {
            LinearLayout typeRow = new LinearLayout(this);
            typeRow.setOrientation(LinearLayout.HORIZONTAL);
            typeRow.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < types.length; i++) {
                typeRow.addView(entryTypeToggle(i, types[i]));
            }
            card.addView(typeRow);

            LinearLayout amountRow = new LinearLayout(this);
            amountRow.setOrientation(LinearLayout.HORIZONTAL);
            amountRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams arlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            arlp.topMargin = dp(2);
            TextView yen = Ui.tv(this, "¥", 24, Ui.SUB, false);
            amountRow.addView(yen);
            amount = Ui.tv(this, "0.00", 38, Ui.TEXT, true);
            amount.setGravity(Gravity.END);
            amount.setSingleLine(true);
            amount.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            amount.setAutoSizeTextTypeUniformWithConfiguration(22, 40, 1,
                    TypedValue.COMPLEX_UNIT_SP);
            amountRow.addView(amount);
            card.addView(amountRow, arlp);
        }
        entryAmountView = amount;
        updateEntryAmountDisplay();
        return card;
    }

    private View buildEntryFormCard(boolean compact) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        Ui.pad(card, this, 16, compact ? 4 : 6, 16, compact ? 2 : 4);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout cats = new LinearLayout(this);
        cats.setOrientation(LinearLayout.HORIZONTAL);
        cats.setGravity(Gravity.CENTER_VERTICAL);
        String[] top = entryTopCategories();
        for (String name : top) {
            TextView chip = entryCategoryChip(name, name.equals(entryCategory));
            LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            cats.addView(chip);
        }
        TextView more = entryCategoryChip("更多", false);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEntryMoreCategories();
            }
        });
        cats.addView(more);
        hsv.addView(cats);
        card.addView(hsv);
        card.addView(Ui.divider(this));

        String merchantDisplay = entryMerchant.isEmpty() ? "点击填写" : entryMerchant;
        card.addView(entryFieldRow("商户", merchantDisplay, true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEntryTextDialog(true);
            }
        }));
        card.addView(Ui.divider(this));
        String noteDisplay = entryNote.isEmpty() ? "点击填写" : entryNote;
        if (compact) {
            LinearLayout pair = new LinearLayout(this);
            pair.setOrientation(LinearLayout.HORIZONTAL);
            pair.setGravity(Gravity.CENTER_VERTICAL);
            pair.setMinimumHeight(dp(48));
            pair.addView(entryCompactField("时间", entryTimeLabel(), new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEntryTimePicker();
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pair.addView(entryCompactField("备注", noteDisplay, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEntryTextDialog(false);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(pair);
        } else {
            card.addView(entryFieldRow("时间", entryTimeLabel(), true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEntryTimePicker();
                }
            }));
            card.addView(Ui.divider(this));
            card.addView(entryFieldRow("备注", noteDisplay, false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEntryTextDialog(false);
                }
            }));
        }
        return card;
    }

    private View entryCompactField(String label, String value, View.OnClickListener click) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        col.setMinimumHeight(dp(48));
        Ui.pad(col, this, 0, 4, 0, 4);
        col.addView(Ui.tv(this, label, 11, Ui.SUB, false));
        TextView val = Ui.tv(this, value, 13, "点击填写".equals(value) ? Ui.HINT : Ui.TEXT, false);
        val.setSingleLine(true);
        val.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(val);
        col.setOnClickListener(click);
        return col;
    }

    private TextView entryCategoryChip(String name, boolean selected) {
        TextView chip = Ui.tv(this, name, 13, selected ? Ui.ACC : Ui.SUB, selected);
        chip.setGravity(Gravity.CENTER);
        chip.setMinHeight(dp(48));
        Ui.pad(chip, this, 14, 6, 14, 6);
        Ui.styleChip(chip, selected);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!name.equals(entryCategory)) {
                    entryCategory = name;
                    entryDirty = true;
                    refreshEntry();
                }
            }
        });
        return chip;
    }

    private View entryFieldRow(String label, String value, boolean arrow,
                               View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        Ui.pad(row, this, 0, 11, 0, 11);
        TextView lab = Ui.tv(this, label, 14, Ui.SUB, false);
        lab.setMinWidth(dp(50));
        row.addView(lab);
        boolean empty = "点击填写".equals(value);
        TextView val = Ui.tv(this, value, 14, empty ? Ui.HINT : Ui.TEXT, false);
        val.setSingleLine(true);
        val.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vlp.leftMargin = dp(10);
        val.setLayoutParams(vlp);
        row.addView(val);
        if (arrow) row.addView(Ui.tv(this, "›", 17, Ui.HINT, false));
        row.setOnClickListener(click);
        return row;
    }

    private View buildEntryKeypad() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(pad, this, 8, 6, 8, 8);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 3f));
        String[][] rows = {{"7", "8", "9"}, {"4", "5", "6"}, {"1", "2", "3"}, {".", "0", "00"}};
        for (String[] labels : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            for (final String label : labels) {
                TextView key = entryKey(label, Ui.TEXT, Ui.CARD, 22, false);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                klp.setMargins(dp(3), dp(3), dp(3), dp(3));
                key.setLayoutParams(klp);
                key.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        sounds.play(LedgerSounds.KEY);
                        appendEntryAmount(label);
                    }
                });
                row.addView(key);
            }
            left.addView(row);
        }
        pad.addView(left);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView back = entryKey("⌫", Ui.SUB, Ui.CARD, 21, false);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        blp.setMargins(dp(3), dp(3), dp(3), dp(3));
        back.setLayoutParams(blp);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sounds.play(LedgerSounds.BACK);
                entryBackspace();
            }
        });
        right.addView(back);
        TextView clear = entryKey("清空", Ui.SUB, Ui.CARD, 13, false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        clp.setMargins(dp(3), dp(3), dp(3), dp(3));
        clear.setLayoutParams(clp);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sounds.play(LedgerSounds.BACK);
                if (!entryAmount.isEmpty()) {
                    entryAmount = "";
                    entryDirty = true;
                    updateEntryAmountDisplay();
                }
            }
        });
        right.addView(clear);
        TextView save = entryKey("保存这笔", Ui.ON_PRIMARY, Ui.PRIMARY, 16, true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f);
        slp.setMargins(dp(3), dp(3), dp(3), dp(3));
        save.setLayoutParams(slp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sounds.play(LedgerSounds.ENTER);
                entrySave();
            }
        });
        right.addView(save);
        pad.addView(right);
        return pad;
    }

    private TextView entryKey(String label, int color, int background, float sp, boolean bold) {
        TextView key = Ui.tv(this, label, sp, color, bold);
        key.setGravity(Gravity.CENTER);
        key.setMinHeight(dp(48));
        key.setSoundEffectsEnabled(false);
        key.setBackground(Ui.round(this, background, 14));
        key.setClickable(true);
        return key;
    }

    private View buildEntryModePanel() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 8, 16, 24);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        Ui.pad(card, this, 20, 20, 20, 20);
        boolean shot = entryTab == 1;
        card.addView(Ui.tv(this, shot ? "截图识别" : "导入账单", 20, Ui.TEXT, true));
        TextView desc = Ui.tv(this,
                shot ? "选一张支付成功页，或微信 / 支付宝账单列表截图。\n\n"
                        + "本机离线 OCR 识别金额、方向、时间与商户，逐笔核对后才能入账；图片不上传。\n\n"
                        + "切换回「手动记账」，已经填写的内容仍然保留。"
                        : "支持微信 Excel、支付宝 CSV 账单文件。\n\n"
                        + "普通导入：先预览新增与疑似重复，确认后才写入账本。\n"
                        + "智能对账：逐笔核对已匹配 / 疑似漏记 / 疑似重复 / 待核对，再选择处理。\n\n"
                        + "文件只在本机解析；切换回「手动记账」，已经填写的内容仍然保留。"
                        ,
                13, Ui.SUB, false);
        desc.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams dlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(10);
        card.addView(desc, dlp);
        TextView go = Ui.primaryButton(this, shot ? "选择截图" : "选择 CSV / XLSX");
        LinearLayout.LayoutParams glp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(18);
        go.setLayoutParams(glp);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shot) pickImage();
                else doImport();
            }
        });
        card.addView(go);
        if (!shot) {
            TextView rec = Ui.tv(this, "智能对账（逐笔核对差异）", 14, Ui.ACC, true);
            rec.setGravity(Gravity.CENTER);
            rec.setMinHeight(dp(48));
            rec.setFocusable(true);
            rec.setClickable(true);
            Ui.pad(rec, this, 16, 12, 16, 12);
            rec.setBackground(Ui.stroke(this, Ui.CARD, Ui.ACC, 14));
            LinearLayout.LayoutParams rlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(10);
            rec.setLayoutParams(rlp);
            rec.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    launchReconcile();
                }
            });
            card.addView(rec);
        }
        col.addView(card);
        sv.addView(col);
        return sv;
    }

    private void launchReconcile() {
        try {
            startActivity(new Intent(MainActivity.this, ReconcileActivity.class));
            dismissEntry();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开智能对账，请重试", Toast.LENGTH_SHORT).show();
        }
    }

    private String[] entryTopCategories() {
        String[] order = entryKind == 1
                ? new String[]{"工资", "转账", "红包", "退款"}
                : new String[]{"餐饮", "购物", "交通", "娱乐"};
        if (entryCategory != null && !entryCategory.isEmpty()) {
            boolean found = false;
            for (String s : order) if (s.equals(entryCategory)) found = true;
            if (!found) {
                for (String s : Rules.categoriesFor(entryKind)) {
                    if (s.equals(entryCategory)) {
                        order[order.length - 1] = entryCategory;
                        break;
                    }
                }
            }
        }
        return order;
    }

    private void setEntryKind(int kind) {
        if (kind == entryKind) return;
        entryKind = kind;
        boolean ok = false;
        for (String c : Rules.categoriesFor(kind)) {
            if (c.equals(entryCategory)) {
                ok = true;
                break;
            }
        }
        if (!ok) entryCategory = kind == 1 ? "收入" : "餐饮";
        entryDirty = true;
        refreshEntry();
    }

    private void showEntryMoreCategories() {
        final String[] options = Rules.categoriesFor(entryKind);
        int selected = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i].equals(entryCategory)) {
                selected = i;
                break;
            }
        }
        chooseDialog("更多分类", options, selected, new IntChoice() {
            @Override
            public void onChoice(int index) {
                if (!options[index].equals(entryCategory)) {
                    entryCategory = options[index];
                    entryDirty = true;
                }
                refreshEntry();
            }
        });
    }

    private void showEntryTextDialog(final boolean merchant) {
        final String old = merchant ? entryMerchant : entryNote;
        final EditText et = new EditText(this);
        et.setText(old);
        et.setHint(merchant ? "例如 星砂饭堂" : "例如 午餐");
        et.setHintTextColor(Ui.HINT);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setBackground(Ui.round(this, Ui.CARD2, 12));
        Ui.pad(et, this, 14, 12, 14, 12);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(box, this, 16, 12, 16, 2);
        box.addView(et);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(merchant ? "商户" : "备注");
        b.setView(box);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("保存", null);
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String val = et.getText().toString().trim();
                if (!val.equals(old)) {
                    if (merchant) entryMerchant = val;
                    else entryNote = val;
                    entryDirty = true;
                }
                d.dismiss();
                refreshEntry();
            }
        });
    }

    private void showEntryTimePicker() {
        final Calendar cal = (Calendar) entryCal.clone();
        DatePickerDialog dp = new DatePickerDialog(this, new DatePickerDialog.OnDateSetListener() {
            @Override
            public void onDateSet(DatePicker view, int y, int m, int d) {
                cal.set(Calendar.YEAR, y);
                cal.set(Calendar.MONTH, m);
                cal.set(Calendar.DAY_OF_MONTH, d);
                new TimePickerDialog(MainActivity.this, new TimePickerDialog.OnTimeSetListener() {
                    @Override
                    public void onTimeSet(TimePicker view, int h, int mi) {
                        cal.set(Calendar.HOUR_OF_DAY, h);
                        cal.set(Calendar.MINUTE, mi);
                        cal.set(Calendar.SECOND, 0);
                        cal.set(Calendar.MILLISECOND, 0);
                        entryCal = cal;
                        entryDirty = true;
                        refreshEntry();
                    }
                }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
            }
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
        dp.show();
    }

    private String entryTimeLabel() {
        return new SimpleDateFormat("M 月 d 日 HH:mm", Locale.CHINA)
                .format(new Date(entryCal.getTimeInMillis()));
    }

    private void appendEntryAmount(String s) {
        if (s == null || s.isEmpty()) return;
        if (entryAmount.contains(".")) {
            if (".".equals(s)) return;
            int dot = entryAmount.indexOf('.');
            int decimals = entryAmount.length() - dot - 1;
            int room = 2 - decimals;
            if (room <= 0) return;
            if (s.length() > room) s = s.substring(0, room);
            entryAmount += s;
        } else {
            if (".".equals(s)) {
                entryAmount = entryAmount.isEmpty() ? "0." : entryAmount + ".";
            } else if ("0".equals(entryAmount)) {
                entryAmount = s;
            } else if (entryAmount.isEmpty() && "00".equals(s)) {
                entryAmount = "0";
            } else {
                entryAmount += s;
            }
            if (entryAmount.length() > 10) {
                entryAmount = entryAmount.substring(0, 10);
            }
        }
        entryDirty = true;
        updateEntryAmountDisplay();
    }

    private void entryBackspace() {
        if (entryAmount.isEmpty()) return;
        entryAmount = entryAmount.substring(0, entryAmount.length() - 1);
        entryDirty = true;
        updateEntryAmountDisplay();
    }

    private void updateEntryAmountDisplay() {
        if (entryAmountView == null) return;
        if (entryAmount.isEmpty()) {
            entryAmountView.setText("0.00");
            entryAmountView.setTextColor(Ui.HINT);
        } else {
            entryAmountView.setText(entryAmount);
            entryAmountView.setTextColor(Ui.TEXT);
        }
    }

    private void entrySave() {
        String raw = entryAmount;
        if (raw.endsWith(".")) raw = raw.substring(0, raw.length() - 1);
        long cents;
        try {
            cents = parseCents(raw);
        } catch (RuntimeException e) {
            Toast.makeText(this, "金额格式不对，示例：12.50", Toast.LENGTH_SHORT).show();
            return;
        }
        if (cents <= 0) {
            Toast.makeText(this, "金额要大于 0", Toast.LENGTH_SHORT).show();
            return;
        }
        if (entryCategory == null || entryCategory.isEmpty()) {
            entryCategory = entryKind == 1 ? "收入" : "餐饮";
        }
        // 编辑时在临时对象上改，只有数据库确实更新成功才关闭页面/动商户记忆。
        Txn t = entryExisting != null ? copyTxn(entryExisting) : new Txn();
        String oldCategory = entryExisting != null ? entryExisting.category : "";
        if (entryExisting == null) t.id = 0;
        t.ts = entryCal.getTimeInMillis();
        t.cents = cents;
        t.kind = entryKind;
        t.category = entryCategory;
        t.merchant = entryMerchant.trim();
        t.note = entryNote.trim();
        boolean saved;
        if (entryExisting == null) {
            t.source = 1;
            try {
                long id = db.insert(t, "");
                saved = id > 0;
                if (!saved) showEntrySaveError("账本没有接受这条新记录，可能存储异常；草稿已保留，可以重试。");
            } catch (RuntimeException e) {
                android.util.Log.e("AutoLedger", "manual insert failed", e);
                saved = false;
                showEntrySaveError("写入过程出错，账本未改动；草稿已保留，可以重试。");
            }
        } else {
            try {
                int rows = db.update(t);
                saved = rows == 1;
                if (!saved) showEntrySaveError("没有找到可更新的原记录，可能已被删除；草稿已保留。");
            } catch (RuntimeException e) {
                android.util.Log.e("AutoLedger", "manual update failed", e);
                saved = false;
                showEntrySaveError("更新过程出错，原记录未改动；草稿已保留，可以重试。");
            }
        }
        if (!saved) return;
        boolean lanIncome=entryExisting==null && t.kind==1 && LanCompanion.selected(this)
                && prefBool(K_SHOW_CHARACTER,true) && prefBool(K_SHOW_BUBBLE,true);
        if (entryExisting == null || !oldCategory.equals(t.category)) {
            try {
                db.rememberMerchant(t.merchant, t.category);
            } catch (RuntimeException e) {
                android.util.Log.e("AutoLedger", "remember merchant failed", e);
            }
        }
        Notify.checkBudget(this, db);
        dismissEntry();
        renderKeepScroll();
        sounds.play(t.kind==1 ? LedgerSounds.INCOME : LedgerSounds.EXPENSE);
        Toast.makeText(this, lanIncome ? "岚　"+fish.incomeLine() : "已保存", Toast.LENGTH_SHORT).show();
    }

    private Txn copyTxn(Txn s) {
        Txn t = new Txn();
        t.id = s.id;
        t.ts = s.ts;
        t.cents = s.cents;
        t.kind = s.kind;
        t.category = s.category;
        t.merchant = s.merchant;
        t.note = s.note;
        t.source = s.source;
        t.raw = s.raw;
        t.srcCat = s.srcCat;
        t.tradeNo = s.tradeNo;
        t.ocrImage = s.ocrImage;
        t.ocrRow = s.ocrRow;
        return t;
    }

    private void showEntrySaveError(String detail) {
        sounds.play(LedgerSounds.ERROR);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("保存失败");
        b.setMessage(detail + "\n\n当前输入都还在，可以关掉提示后重试。");
        b.setPositiveButton("继续修改", null);
        styledDialog(b);
    }

    private void confirmDeleteEntry() {
        if (entryExisting == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("删除这笔？")
                .setMessage("¥" + Ui.money(entryExisting.cents)
                        + (entryExisting.merchant.isEmpty() ? "" : " · " + entryExisting.merchant)
                        + "\n删除后无法恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (!deleteWithFeedback(entryExisting.id)) return;
                        Notify.checkBudget(MainActivity.this, db);
                        dismissEntry();
                        renderKeepScroll();
                        Toast.makeText(MainActivity.this, "已删除", Toast.LENGTH_SHORT).show();
                    }
                });
        styledDialog(b);
    }

    private void closeEntry() {
        if (entryDialog == null || !entryDialog.isShowing()) return;
        if (!entryDirty) {
            dismissEntry();
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(entryExisting == null ? "放弃这笔？" : "放弃修改？")
                .setMessage(entryExisting == null
                        ? "还没有保存，退出后输入的内容不会保留。"
                        : "修改还没有保存，退出后会恢复原样。")
                .setNegativeButton("继续编辑", null)
                .setPositiveButton("放弃", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        dismissEntry();
                    }
                });
        styledDialog(b);
    }

    private void dismissEntry() {
        if (entryDialog != null) entryDialog.dismiss();
        entryDialog = null;
        entryContainer = null;
        entryAmountView = null;
        entryDirty = false;
        entryExisting = null;
    }

    private class EntryDialog extends Dialog {
        EntryDialog(Context c) {
            super(c);
        }

        @Override
        public void onBackPressed() {
            closeEntry();
        }
    }
}
