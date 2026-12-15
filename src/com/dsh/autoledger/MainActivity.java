package com.dsh.autoledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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

    private Db db;
    private FrameLayout content;
    private TextView[] tabs;
    private int tabIndex = 0;
    private int monthOffset = 0;

    /** 统计页周期：0 = 本月，1 = 本周 */
    private int statsPeriod = 0;
    /** 账单页周期：0 = 按天，1 = 按周 */
    private int listPeriod = 0;
    /** 统计页里展开的周（key = 周一的毫秒） */
    private final java.util.Set<String> expandedWeeks = new java.util.HashSet<String>();
    /** 列表/统计页当前滚动位置，重绘后要还原，否则一展开就跳回顶部 */
    private int lastScrollY = 0;
    private int pendingScrollY = -1;
    /** 账单页是否「全部收起」 */
    private boolean listCollapsedAll = false;
    /** 单独收起的日期（yyyy-MM-dd） */
    private final java.util.Set<String> collapsedDays = new java.util.HashSet<String>();
    /** 统计页里收起的分区 key */
    private final java.util.Set<String> collapsedStats = new java.util.HashSet<String>();
    /** 当前列表里出现过的日期 key，供「全部收起」使用 */
    private final java.util.List<String> visibleDayKeys = new java.util.ArrayList<String>();

    /** 可折叠区块：body 显隐 + 箭头文字，原地切换不重建视图 */
    private static final class Fold {
        LinearLayout body;
        TextView chev;
        String key;
    }

    private final java.util.List<Fold> dayFolds = new java.util.ArrayList<Fold>();
    private final java.util.List<Fold> statFolds = new java.util.ArrayList<Fold>();
    private TextView foldAllBtn;
    private TextView statFoldAllBtn;

    private static final String[] TAB_NAMES = {"账单", "统计", "设置"};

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
        super.onCreate(savedInstanceState);
        Ui.applyTheme(getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(K_DARK, true));
        applyWindowTheme();
        db = Db.get(this);
        setContentView(buildShell());
        int tab = 0;
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", 0);
            monthOffset = savedInstanceState.getInt("monthOffset", 0);
            statsPeriod = savedInstanceState.getInt("statsPeriod", 0);
            listPeriod = savedInstanceState.getInt("listPeriod", 0);
        }
        switchTab(tab);
        askNotificationPermission();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tabIndex);
        out.putInt("monthOffset", monthOffset);
        out.putInt("statsPeriod", statsPeriod);
        out.putInt("listPeriod", listPeriod);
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
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        // 权限状态可能变了：先检测再渲染（设置页要显示断开时间）
        checkA11yDropped();
        renderTab();
    }

    /** 无障碍被系统关掉时提示一次（本应用没有任何自动关闭它的代码） */
    private void checkA11yDropped() {
        boolean on = accessibilityEnabled();
        android.content.SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        boolean was = sp.getBoolean("a11y_was_on", false);
        if (on) {
            if (was) {
                // 无障碍一直开着：清掉可能还挂着的「被关闭」提醒
                Notify.a11yBack(this);
            } else {
                sp.edit().putBoolean("a11y_was_on", true).remove("a11y_unbind_ts").apply();
                Notify.a11yBack(this);
            }
        } else if (was) {
            long recorded = sp.getLong("a11y_unbind_ts", 0);
            sp.edit().putBoolean("a11y_was_on", false)
                    .putLong("a11y_unbind_ts", recorded > 0 ? recorded : System.currentTimeMillis())
                    .apply();
            // 进程被杀期间被关掉的话，onUnbind 的通知发不出去；这里补一条（已提醒过不会重复）
            Notify.a11yOff(this);
            Toast.makeText(this, "无障碍读屏被系统关掉了，之后的支付可能漏记。设置里已显示时间，重新开启即可。",
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(refreshRx);
        } catch (Throwable ignored) {
        }
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    // ---------------- 外壳 ----------------

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(head, this, 20, 18, 20, 6);
        TextView title = Ui.tv(this, "小账", 26, Ui.TEXT, true);
        TextView sub = Ui.tv(this, "本地记账 · 数据不出手机", 12, Ui.HINT, false);
        LinearLayout.LayoutParams subLp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        head.addView(title);
        head.addView(sub, subLp);
        root.addView(head);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(bar, this, 12, 0, 12, 8);
        tabs = new TextView[TAB_NAMES.length];
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            TextView t = Ui.tv(this, TAB_NAMES[i], 14, Ui.SUB, false);
            t.setGravity(Gravity.CENTER);
            Ui.pad(t, this, 0, 10, 0, 10);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchTab(idx);
                }
            });
            tabs[i] = t;
            bar.addView(t);
        }
        root.addView(bar);

        content = new FrameLayout(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(content, clp);
        return root;
    }

    private void switchTab(int idx) {
        tabIndex = idx;
        lastScrollY = 0;
        pendingScrollY = -1;
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == idx;
            tabs[i].setTextColor(on ? Ui.TEXT : Ui.SUB);
            tabs[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            tabs[i].setBackground(on ? Ui.round(this, Ui.CARD2, 12) : null);
        }
        renderTab();
    }

    private void renderTab() {
        if (content == null) return;
        content.removeAllViews();
        View v;
        if (tabIndex == 0) v = buildList();
        else if (tabIndex == 1) v = buildStats();
        else v = buildSettings();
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

    private String monthLabel(int offset) {
        Calendar c = monthCal(offset);
        String m = new SimpleDateFormat("yyyy年M月", Locale.CHINA).format(c.getTime());
        if (offset == 0) m = m + " · 本月";
        return m;
    }

    private String dayLabel(long ts) {
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(ts);
        String base = new SimpleDateFormat("M月d日 EEE", Locale.CHINA).format(new Date(ts));
        if (now.get(Calendar.YEAR) != then.get(Calendar.YEAR)) {
            base = new SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(new Date(ts));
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

    private View monthBar() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 16, 4, 16, 8);

        TextView prev = Ui.tv(this, "‹", 22, Ui.SUB, false);
        prev.setGravity(Gravity.CENTER);
        prev.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                monthOffset--;
                renderTab();
            }
        });

        TextView label = Ui.tv(this, monthLabel(monthOffset), 15, Ui.TEXT, true);
        label.setGravity(Gravity.CENTER);
        label.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        label.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                monthOffset = 0;
                renderTab();
            }
        });

        TextView next = Ui.tv(this, "›", 22, Ui.SUB, false);
        next.setGravity(Gravity.CENTER);
        next.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (monthOffset < 0) {
                    monthOffset++;
                    renderTab();
                }
            }
        });

        foldAllBtn = Ui.tv(this, listCollapsedAll ? "展开全部" : "收起全部", 11, Ui.ACC, false);
        foldAllBtn.setGravity(Gravity.CENTER);
        Ui.pad(foldAllBtn, this, 8, 6, 2, 6);
        foldAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listCollapsedAll = !listCollapsedAll;
                if (listCollapsedAll) {
                    for (Fold f : dayFolds) collapsedDays.add(f.key);
                } else {
                    collapsedDays.clear();
                }
                applyDayFolds();
            }
        });
        TextView fold = foldAllBtn;

        row.addView(prev);
        row.addView(label);
        row.addView(next);
        // 账单页才需要「全部收起」；统计页顶部已经有自己的收起按钮
        if (tabIndex == 0) row.addView(fold);
        return row;
    }

    /** 记住滚动位置；重绘时若设置了 pendingScrollY 就还原回去 */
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

    // ---------------- 账单页 ----------------

    private View buildList() {
        FrameLayout wrap = new FrameLayout(this);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 0, 16, 110);
        col.addView(monthBar());
        col.addView(listPeriodBar());
        col.addView(summaryCard());

        long from = monthFrom(monthOffset);
        long to = monthTo(monthOffset);
        List<Txn> list = db.listRange(from, to);

        if (list.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            Ui.pad(empty, this, 0, 60, 0, 40);
            TextView e1 = Ui.tv(this, "这个月还没有记录", 15, Ui.SUB, false);
            e1.setGravity(Gravity.CENTER);
            TextView e2 = Ui.tv(this, "右下角 + 手动记一笔，或在设置里打开自动记账", 12, Ui.HINT, false);
            e2.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams e2lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            e2lp.topMargin = dp(8);
            empty.addView(e1);
            empty.addView(e2, e2lp);
            col.addView(empty);
        } else {
            buildGroups(col, list, listPeriod == 1);
        }

        sv.addView(col);
        attachScrollMemory(sv);
        wrap.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView fab = Ui.tv(this, "+", 30, 0xFFFFFFFF, false);
        fab.setGravity(Gravity.CENTER);
        fab.setBackground(Ui.round(this, Ui.ACC, 28));
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(dp(56), dp(56),
                Gravity.BOTTOM | Gravity.END);
        fp.setMargins(0, 0, dp(20), dp(24));
        fab.setLayoutParams(fp);
        fab.setElevation(dp(8));
        fab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddMenu();
            }
        });
        wrap.addView(fab);
        return wrap;
    }

    /** 右下角「+」：手动记账 / 截图识别 / 导入账单（Excel、CSV） */
    private void showAddMenu() {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(root, this, 18, 16, 18, 6);

        root.addView(Ui.tv(this, "记一笔 / 导入", 18, Ui.TEXT, true));
        TextView sub = Ui.tv(this, "选一种方式把账记下来", 11, Ui.HINT, false);
        Ui.pad(sub, this, 0, 2, 0, 12);
        root.addView(sub);

        root.addView(menuRow("＋", "手动记一笔", "自己填金额、分类、商户、时间",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        showTxnDialog(null);
                    }
                }, holder));
        root.addView(menuRow("▤", "截图识别", "支付成功页 / 微信、支付宝账单列表截图，逐笔识别后勾选导入",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        pickImage();
                    }
                }, holder));
        root.addView(menuRow("↓", "导入账单", "微信 Excel、支付宝 CSV 账单文件",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        doImport();
                    }
                }, holder));

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(root);
        b.setNegativeButton("取消", null);
        holder[0] = styledDialog(b);
    }

    /** 菜单里的一行：彩色图标 + 标题 + 说明 + 箭头 */
    private View menuRow(String glyph, String title, String desc,
                         final View.OnClickListener onClick, final AlertDialog[] holder) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 12, 12, 12, 12);
        row.setBackground(Ui.round(this, Ui.CARD2, 14));
        LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        TextView icon = Ui.tv(this, glyph, 16, Ui.ACC, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Ui.round(this, 0x267C9CFF, 12));
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        row.addView(icon);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = dp(12);
        mid.setLayoutParams(mlp);
        mid.addView(Ui.tv(this, title, 15, Ui.TEXT, true));
        mid.addView(Ui.tv(this, desc, 11, Ui.HINT, false));
        row.addView(mid);

        row.addView(Ui.tv(this, "›", 18, Ui.HINT, false));
        row.setOnClickListener(onClick);
        return row;
    }

    /** 账单列表分组：按天或按周 */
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

        dayFolds.clear();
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
                card.setBackground(Ui.round(this, Ui.CARD, 16));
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
                dayFolds.add(fold);

                header.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean visible = fold.body.getVisibility() == View.VISIBLE;
                        fold.body.setVisibility(visible ? View.GONE : View.VISIBLE);
                        setGroupChev(fold.chev, !visible);
                        if (visible) collapsedDays.add(fold.key);
                        else collapsedDays.remove(fold.key);
                        listCollapsedAll = false;
                        if (foldAllBtn != null) foldAllBtn.setText("收起全部");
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
    private View listPeriodBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(bar, this, 16, 0, 16, 6);
        String[] names = {"按天", "按周"};
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            boolean on = idx == listPeriod;
            TextView chip = Ui.tv(this, names[i], 12, on ? Ui.TEXT : Ui.SUB, on);
            chip.setGravity(Gravity.CENTER);
            Ui.pad(chip, this, 12, 5, 12, 5);
            chip.setBackground(on ? Ui.round(this, Ui.CARD2, 10) : null);
            LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    listPeriod = idx;
                    listCollapsedAll = false;
                    collapsedDays.clear();
                    renderKeepScroll();
                }
            });
            bar.addView(chip);
        }
        return bar;
    }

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

        row.addView(l);
        if (sums[0] > 0) {
            row.addView(Ui.tv(this, "-¥" + Ui.money(sums[0]), 12, Ui.EXP, false));
        }
        if (sums[1] > 0) {
            TextView sumInc = Ui.tv(this, "+¥" + Ui.money(sums[1]), 12, Ui.INC, false);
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
    private void applyDayFolds() {
        for (Fold f : dayFolds) {
            boolean folded = listCollapsedAll || collapsedDays.contains(f.key);
            f.body.setVisibility(folded ? View.GONE : View.VISIBLE);
            setGroupChev(f.chev, !folded);
        }
        if (foldAllBtn != null) foldAllBtn.setText(listCollapsedAll ? "展开全部" : "收起全部");
    }

    private View txnRow(final Txn t) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 14, 13, 14, 13);
        row.setBackground(null);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String primary;
        if (!t.merchant.isEmpty()) primary = t.merchant;
        else if (!t.note.isEmpty()) primary = t.note;
        else primary = t.category;
        TextView p = Ui.tv(this, primary, 15, Ui.TEXT, false);
        p.setSingleLine(true);
        p.setEllipsize(android.text.TextUtils.TruncateAt.END);

        StringBuilder sb = new StringBuilder();
        if (!t.note.isEmpty() && !primary.equals(t.note)) sb.append(t.note).append(" · ");
        if (!primary.equals(t.category)) sb.append(t.category).append(" · ");
        sb.append(timeLabel(t.ts)).append(" · ").append(Txn.sourceName(t.source));
        TextView s = Ui.tv(this, sb.toString(), 11, Ui.HINT, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout.LayoutParams slp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        left.addView(p);
        left.addView(s, slp);

        String sign = t.kind == 0 ? "-" : "+";
        TextView amt = Ui.tv(this, sign + "¥" + Ui.money(t.cents), 16, t.kind == 0 ? Ui.EXP : Ui.INC, true);

        row.addView(left);
        row.addView(amt);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTxnDialog(t);
            }
        });
        return row;
    }

    private View summaryCard() {
        long from = monthFrom(monthOffset);
        long to = monthTo(monthOffset);
        long[] s = db.sums(from, to);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        Ui.pad(card, this, 18, 16, 18, 16);
        LinearLayout.LayoutParams clp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(14);
        card.setLayoutParams(clp);

        TextView label = Ui.tv(this, "本月支出", 12, Ui.SUB, false);
        TextView amount = Ui.tv(this, "¥" + Ui.money(s[0]), 32, Ui.EXP, true);
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(6);

        LinearLayout statRow = new LinearLayout(this);
        statRow.setOrientation(LinearLayout.HORIZONTAL);
        statRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams slp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        TextView inc = Ui.tv(this, "收入 ¥" + Ui.money(s[1]), 12, Ui.INC, false);
        inc.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        long balance = s[1] - s[0];
        TextView bal = Ui.tv(this, "结余 " + (balance < 0 ? "-¥" : "¥") + Ui.money(balance),
                12, Ui.TEXT, false);
        statRow.addView(inc);
        statRow.addView(bal);
        long budget = budgetCents();
        long net = s[0] - s[1];              // 净支出 = 支出 − 收入
        boolean over = budget > 0 && net > budget;
        String budText;
        int budColor;
        if (budget <= 0) {
            budText = "预算未设置";
            budColor = Ui.HINT;
        } else if (over) {
            budText = "预算 ¥" + Ui.money(budget) + " · 您已超额 ¥" + Ui.money(net - budget);
            budColor = Ui.EXP;
        } else {
            budText = "预算 ¥" + Ui.money(budget);
            budColor = Ui.HINT;
        }
        TextView bud = Ui.tv(this, budText, 12, budColor, false);
        LinearLayout.LayoutParams blp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(6);

        card.addView(label);
        card.addView(amount, alp);
        card.addView(statRow, slp);
        card.addView(bud, blp);

        if (budget > 0) {
            LinearLayout track = new LinearLayout(this);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackground(Ui.round(this, Ui.CARD2, 3));
            LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            tlp.topMargin = dp(12);
            float frac = Math.min(1f, Math.max(0f, (float) net / (float) budget));
            if (frac > 0f) {
                View fill = new View(this);
                fill.setBackground(Ui.round(this, over ? Ui.EXP : Ui.ACC, 3));
                fill.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, frac)));
                track.addView(fill);
            }
            if (frac < 1f) {
                View rest = new View(this);
                rest.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, 1f - frac)));
                track.addView(rest);
            }
            card.addView(track, tlp);
        }
        return card;
    }

    // ---------------- 统计页 ----------------

    private View buildStats() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 0, 16, 40);

        statFolds.clear();
        // 周期切换：本月 / 本周 + 全部收起
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(bar, this, 16, 6, 16, 6);
        String[] names = {"本月", "本周"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            boolean on = idx == statsPeriod;
            TextView chip = Ui.tv(this, names[i], 13, on ? Ui.TEXT : Ui.SUB, on);
            chip.setGravity(Gravity.CENTER);
            Ui.pad(chip, this, 14, 7, 14, 7);
            chip.setBackground(on ? Ui.round(this, Ui.CARD2, 12) : null);
            LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    statsPeriod = idx;
                    renderTab();
                }
            });
            bar.addView(chip);
        }
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(spacer);
        statFoldAllBtn = Ui.tv(this, statsAllCollapsed() ? "展开全部" : "收起全部", 11, Ui.ACC, false);
        statFoldAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyStatFolds(!statsAllCollapsed());
            }
        });
        bar.addView(statFoldAllBtn);
        col.addView(bar);

        if (statsPeriod == 0) col.addView(monthBar());

        long from;
        long to;
        String range = null;
        if (statsPeriod == 0) {
            from = monthFrom(monthOffset);
            to = monthTo(monthOffset);
        } else {
            from = weekStartOf(System.currentTimeMillis());
            to = from + 7L * 86400000L;
            range = "本周 " + md(from) + " - " + md(to - 1);
        }
        long[] s = db.sums(from, to);
        int n = db.count(from, to);

        LinearLayout top = card();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(row, this, 16, 16, 16, 16);
        row.addView(statBox("支出", s[0], Ui.EXP));
        row.addView(statBox("收入", s[1], Ui.INC));
        long net = s[1] - s[0];
        row.addView(statBox("结余", net, Ui.TEXT));
        top.addView(row);
        TextView cnt = Ui.tv(this, range == null ? ("共 " + n + " 笔记录")
                : (range + " · 共 " + n + " 笔"), 11, Ui.HINT, false);
        Ui.pad(cnt, this, 16, 0, 16, 14);
        top.addView(cnt);
        col.addView(top);

        List<Object[]> cats = db.categoryTotals(from, to, 0);
        LinearLayout catsBody = statCardTo(col, "cats", "支出分类");
        if (cats.isEmpty()) {
            TextView e = Ui.tv(this, "这段时间还没有支出记录", 13, Ui.HINT, false);
            Ui.pad(e, this, 16, 6, 16, 18);
            catsBody.addView(e);
        } else {
            long max = 1;
            for (Object[] o : cats) max = Math.max(max, ((Long) o[1]).longValue());
            for (Object[] o : cats) {
                catsBody.addView(catRow((String) o[0], ((Long) o[1]).longValue(), max, s[0]));
            }
            addBottomPad(catsBody);
        }

        if (statsPeriod == 0) {
            LinearLayout wkBody = statCardTo(col, "trend", "每周支出分类");
            buildWeeklyRows(wkBody, from, to);
            addBottomPad(wkBody);
        } else {
            LinearLayout dyBody = statCardTo(col, "daily", "每日明细");
            buildDailyRows(dyBody, from, to);
            addBottomPad(dyBody);
        }

        List<Object[]> incomes = db.categoryTotals(from, to, 1);
        if (!incomes.isEmpty()) {
            LinearLayout incBody = statCardTo(col, "inc", "收入来源");
            long imax = 1;
            for (Object[] o : incomes) imax = Math.max(imax, ((Long) o[1]).longValue());
            for (Object[] o : incomes) {
                incBody.addView(catRow((String) o[0], ((Long) o[1]).longValue(), imax, s[1]));
            }
            addBottomPad(incBody);
        }

        sv.addView(col);
        attachScrollMemory(sv);
        return sv;
    }

    private boolean statsAllCollapsed() {
        return collapsedStats.contains("cats") && collapsedStats.contains("trend")
                && collapsedStats.contains("daily") && collapsedStats.contains("inc");
    }

    /** 可折叠卡片：返回内容容器，点标题行原地显隐（不重绘整个页面） */
    private LinearLayout statCardTo(LinearLayout col, final String key, String title) {
        LinearLayout card = card();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(head, this, 16, 12, 16, 4);
        TextView t = Ui.tv(this, title, 12, Ui.SUB, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean folded = collapsedStats.contains(key);
        final TextView chev = Ui.tv(this, folded ? "▸" : "▾", 12, Ui.HINT, false);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(folded ? View.GONE : View.VISIBLE);

        head.addView(t);
        head.addView(chev);
        head.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean visible = body.getVisibility() == View.VISIBLE;
                body.setVisibility(visible ? View.GONE : View.VISIBLE);
                chev.setText(visible ? "▸" : "▾");
                if (visible) collapsedStats.add(key);
                else collapsedStats.remove(key);
                if (statFoldAllBtn != null) {
                    statFoldAllBtn.setText(statsAllCollapsed() ? "展开全部" : "收起全部");
                }
            }
        });

        card.addView(head);
        card.addView(body);
        col.addView(card);

        Fold fold = new Fold();
        fold.key = key;
        fold.body = body;
        fold.chev = chev;
        statFolds.add(fold);
        return body;
    }

    /** 一次性把所有统计卡片显隐刷成目标状态（不重建视图） */
    private void applyStatFolds(boolean collapse) {
        for (Fold f : statFolds) {
            f.body.setVisibility(collapse ? View.GONE : View.VISIBLE);
            f.chev.setText(collapse ? "▸" : "▾");
            if (collapse) collapsedStats.add(f.key);
            else collapsedStats.remove(f.key);
        }
        if (statFoldAllBtn != null) {
            statFoldAllBtn.setText(collapse ? "展开全部" : "收起全部");
        }
    }

    private void addBottomPad(LinearLayout card) {
        View pad = new View(this);
        pad.setLayoutParams(Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
        card.addView(pad);
    }

    /** 本月各周：点一行原地展开该周的支出分类 */
    private void buildWeeklyRows(LinearLayout card, long from, long to) {
        long ws = weekStartOf(from);
        if (ws < from) ws = from;
        int idx = 1;
        boolean any = false;
        for (; ws < to; ws += 7L * 86400000L, idx++) {
            long we = Math.min(ws + 7L * 86400000L, to);
            long[] w = db.sums(ws, we);
            if (w[0] == 0 && w[1] == 0) continue;
            final String key = "wk" + ws;
            final boolean open = expandedWeeks.contains(key);
            LinearLayout row = weekRow("第" + idx + "周", md(ws) + " - " + md(we - 1), w[0], w[1], open);
            final LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.VERTICAL);
            buildWeekCategories(body, ws, we);
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            final TextView chev = (TextView) row.getTag();
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean visible = body.getVisibility() == View.VISIBLE;
                    body.setVisibility(visible ? View.GONE : View.VISIBLE);
                    setGroupChev(chev, !visible);
                    if (visible) expandedWeeks.remove(key);
                    else expandedWeeks.add(key);
                }
            });
            card.addView(row);
            card.addView(body);
            any = true;
        }
        if (!any) {
            TextView e = Ui.tv(this, "本月还没有可统计的记录", 13, Ui.HINT, false);
            Ui.pad(e, this, 16, 6, 16, 18);
            card.addView(e);
        }
    }

    private LinearLayout weekRow(String label, String sub, long exp, long inc, boolean open) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 16, 9, 16, 9);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView lab = Ui.tv(this, (open ? "▾ " : "▸ ") + label, 13, Ui.TEXT, false);
        lab.setTag(label);
        left.addView(lab);
        left.addView(Ui.tv(this, sub, 10, Ui.HINT, false));
        row.setTag(lab);

        row.addView(left);
        if (exp > 0) {
            row.addView(Ui.tv(this, "-¥" + Ui.money(exp), 13, Ui.EXP, false));
        }
        if (inc > 0) {
            TextView incView = Ui.tv(this, "+¥" + Ui.money(inc), 13, Ui.INC, false);
            Ui.pad(incView, this, 8, 0, 0, 0);
            row.addView(incView);
        }
        if (exp <= 0 && inc <= 0) {
            row.addView(Ui.tv(this, "—", 13, Ui.HINT, false));
        }
        return row;
    }

    /** 某一周的支出分类明细 */
    private void buildWeekCategories(LinearLayout card, long ws, long we) {
        List<Object[]> cats = db.categoryTotals(ws, we, 0);
        if (cats.isEmpty()) {
            TextView e = Ui.tv(this, "这一周没有支出", 11, Ui.HINT, false);
            Ui.pad(e, this, 16, 2, 16, 12);
            card.addView(e);
            return;
        }
        long total = 0;
        long max = 1;
        for (Object[] o : cats) {
            long v = ((Long) o[1]).longValue();
            total += v;
            max = Math.max(max, v);
        }
        for (Object[] o : cats) {
            card.addView(catRow((String) o[0], ((Long) o[1]).longValue(), max, total));
        }
    }

    /** 本周每一天 */
    private void buildDailyRows(LinearLayout card, long from, long to) {
        for (long d = from; d < to; d += 86400000L) {
            long de = d + 86400000L;
            long[] s = db.sums(d, de);
            String label = md(d) + " " + new SimpleDateFormat("EEE", Locale.CHINA).format(new Date(d));
            card.addView(periodRow(label, "", s[0], s[1]));
        }
    }

    private View periodRow(String label, String sub, long exp, long inc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 16, 8, 16, 8);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(Ui.tv(this, label, 13, Ui.TEXT, false));
        if (sub != null && !sub.isEmpty()) {
            left.addView(Ui.tv(this, sub, 10, Ui.HINT, false));
        }

        row.addView(left);
        if (exp > 0) {
            row.addView(Ui.tv(this, "-¥" + Ui.money(exp), 13, Ui.EXP, false));
        }
        if (inc > 0) {
            TextView incView = Ui.tv(this, "+¥" + Ui.money(inc), 13, Ui.INC, false);
            Ui.pad(incView, this, 8, 0, 0, 0);
            row.addView(incView);
        }
        if (exp <= 0 && inc <= 0) {
            row.addView(Ui.tv(this, "—", 13, Ui.HINT, false));
        }
        return row;
    }

    // ---------------- 时间工具 ----------------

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

    private View statBox(String label, long cents, int color) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView l = Ui.tv(this, label, 11, Ui.SUB, false);
        String text = (cents < 0 ? "-¥" : "¥") + Ui.money(cents);
        TextView a = Ui.tv(this, text, 18, color, true);
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(5);
        v.addView(l);
        v.addView(a, alp);
        return v;
    }

    private View catRow(String name, long cents, long max, long total) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(v, this, 16, 9, 16, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView l = Ui.tv(this, name, 13, Ui.TEXT, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int pct = total <= 0 ? 0 : (int) Math.round(cents * 100.0 / total);
        TextView r = Ui.tv(this, "¥" + Ui.money(cents) + "   " + pct + "%", 12, Ui.SUB, false);
        head.addView(l);
        head.addView(r);
        v.addView(head);

        float frac = max <= 0 ? 0f : (float) cents / (float) max;
        frac = Math.max(0.02f, Math.min(1f, frac));
        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(Ui.round(this, Ui.CARD2, 3));
        LinearLayout.LayoutParams tlp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        tlp.topMargin = dp(6);
        View fill = new View(this);
        fill.setBackground(Ui.round(this, Ui.ACC, 3));
        fill.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, frac));
        View rest = new View(this);
        rest.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, 1f - frac)));
        track.addView(fill);
        track.addView(rest);
        v.addView(track, tlp);
        return v;
    }

    // ---------------- 设置页 ----------------

    private View buildSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(col, this, 16, 4, 16, 40);

        // ---- 自动记账 ----
        LinearLayout auto = card();
        auto.addView(sectionTitle("自动记账"));

        boolean access = Notify.listenerEnabled(this);
        TextView status = Ui.tv(this, access ? "已开启" : "未开启", 14,
                access ? Ui.INC : Ui.EXP, true);
        auto.addView(settingRow("通知读取权限", status, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openListenerSettings();
            }
        }));
        auto.addView(Ui.divider(this));
        TextView hint = Ui.tv(this,
                "开启后，微信支付 / 支付宝 / 银行 App 的支付通知会自动记为账目。通知只在本机解析，不上传。"
                        + "注意：在系统里「强行停止」本应用会让监听失效，重新打开本应用即可恢复。",
                11, Ui.HINT, false);
        hint.setLineSpacing(dp(3), 1f);
        Ui.pad(hint, this, 16, 10, 16, 12);
        auto.addView(hint);

        auto.addView(Ui.divider(this));
        boolean a11y = accessibilityEnabled();
        auto.addView(settingRow("无障碍读屏（抓商户名）",
                Ui.tv(this, a11y ? "已开启" : "未开启", 14, a11y ? Ui.INC : Ui.EXP, true),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAccessibilitySettings();
                    }
                }));        TextView a11yHint = Ui.tv(this,
                "开启后，微信 / 支付宝 / 淘宝 / 京东 / 拼多多 / 美团等 App 的「支付成功」页会被读一次，"
                        + "抓金额和收款方，把通知里缺的商户补上。只在支付页面读取，内容不出本机。"
                        + "不开也不影响通知自动记账——它是一个可选的增强项。",
                11, Ui.HINT, false);
        a11yHint.setLineSpacing(dp(3), 1f);
        Ui.pad(a11yHint, this, 16, 10, 16, 12);
        auto.addView(a11yHint);

        // 无障碍是可选的：被关时要不要提醒，由用户决定
        boolean alertOn = Notify.a11yAlertEnabled(this);
        auto.addView(Ui.divider(this));
        Switch a11yAlertSw = new Switch(this);
        a11yAlertSw.setChecked(alertOn);
        a11yAlertSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(Notify.K_A11Y_ALERT, isChecked).apply();
                if (!isChecked) Notify.cancelA11yOff(MainActivity.this);   // 关掉时顺手撤掉已挂着的提醒
            }
        });
        auto.addView(settingRow("无障碍被关闭时提醒", a11yAlertSw, null));
        TextView a11yAlertHint = Ui.tv(this,
                "读屏被系统关掉时立刻发一条横幅通知，点它可直接去重新开启。"
                        + "无障碍本身是可选的：不开也能正常用通知自动记账，不想被提醒就把这个开关关掉。",
                11, Ui.HINT, false);
        a11yAlertHint.setLineSpacing(dp(3), 1f);
        Ui.pad(a11yAlertHint, this, 16, 10, 16, 12);
        auto.addView(a11yAlertHint);

        // 被系统/省电策略解绑过的，显示时间点，方便判断是谁关的
        if (!a11y) {
            long unboundAt = getSharedPreferences(PREF, MODE_PRIVATE).getLong("a11y_unbind_ts", 0);
            if (unboundAt > 0) {
                TextView last = Ui.tv(this, "上次发现被关闭：" + fullTime(unboundAt)
                                + "（多由系统或省电策略解除，重新打开即可恢复"
                                + (alertOn ? "；关闭时会立刻发通知提醒" : "") + "）",
                        11, Ui.EXP, false);
                Ui.pad(last, this, 16, 0, 16, 12);
                auto.addView(last);
            }
        }

        auto.addView(Ui.divider(this));
        final boolean batteryOk = ignoringBatteryOptimizations();
        auto.addView(settingRow("忽略电池优化",
                Ui.tv(this, batteryOk ? "已允许" : "未允许", 14, batteryOk ? Ui.INC : Ui.HINT, true),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestIgnoreBattery();
                    }
                }));
        TextView batHint = Ui.tv(this,
                "允许后系统更不容易清掉后台。国产系统还建议在「自启动 / 受保护应用」里放行「小账」。",
                11, Ui.HINT, false);
        batHint.setLineSpacing(dp(3), 1f);
        Ui.pad(batHint, this, 16, 10, 16, 12);
        auto.addView(batHint);

        auto.addView(Ui.divider(this));
        auto.addView(settingRow("最近抓到的通知（" + db.countRaw() + " 条）",
                Ui.tv(this, "查看 ›", 13, Ui.ACC, false), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showRawDialog();
                    }
                }));

        auto.addView(Ui.divider(this));
        Switch dedup = new Switch(this);
        dedup.setChecked(getSharedPreferences(PREF, MODE_PRIVATE)
                .getBoolean(LedgerService.K_DEDUP, true));
        dedup.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(LedgerService.K_DEDUP, isChecked).apply();
            }
        });
        auto.addView(settingRow("跨应用去重", dedup, null));
        TextView dedupHint = Ui.tv(this,
                "3 分钟内同金额只记一笔，避免微信和银行把同一笔消费各记一次",
                11, Ui.HINT, false);
        Ui.pad(dedupHint, this, 16, 0, 16, 12);
        auto.addView(dedupHint);

        auto.addView(Ui.divider(this));
        Switch confirm = new Switch(this);
        confirm.setChecked(Notify.confirmEnabled(this));
        confirm.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(Notify.K_CONFIRM, isChecked).apply();
            }
        });
        auto.addView(settingRow("记账后发通知提示", confirm, null));
        TextView confirmHint = Ui.tv(this,
                "自动识别到一笔支付后，在通知栏告诉你它被归到了哪个分类（静音，不打扰）",
                11, Ui.HINT, false);
        Ui.pad(confirmHint, this, 16, 0, 16, 12);
        auto.addView(confirmHint);
        col.addView(auto);

        // ---- 外观 ----
        LinearLayout look = card();
        look.addView(sectionTitle("外观"));
        Switch darkSw = new Switch(this);
        darkSw.setChecked(Ui.isDark());
        darkSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (isChecked == Ui.isDark()) return;
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putBoolean(K_DARK, isChecked).apply();
                Ui.applyTheme(isChecked);
                recreate();     // 整页重建一次，所有颜色才会跟上
            }
        });
        look.addView(settingRow("夜间模式", darkSw, null));
        TextView lookHint = Ui.tv(this,
                "关掉就是日间模式（浅色背景、深色文字）。切换后界面会重建一次，账本数据不受影响。",
                11, Ui.HINT, false);
        Ui.pad(lookHint, this, 16, 0, 16, 12);
        look.addView(lookHint);
        col.addView(look);

        // ---- 预算 ----
        LinearLayout bud = card();
        bud.addView(sectionTitle("预算"));
        long budCents = budgetCents();
        bud.addView(settingRow("月度预算",
                Ui.tv(this, budCents <= 0 ? "未设置 ›" : "¥" + Ui.money(budCents) + " ›", 13,
                        budCents <= 0 ? Ui.HINT : Ui.ACC, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showBudgetDialog();
                    }
                }));
        TextView budHint = Ui.tv(this, "当月净支出（支出 − 收入）超过预算时，会收到一条本地提醒", 11, Ui.HINT, false);
        Ui.pad(budHint, this, 16, 0, 16, 12);
        bud.addView(budHint);
        col.addView(bud);

        // ---- 数据 ----
        LinearLayout data = card();
        data.addView(sectionTitle("数据"));
        data.addView(settingRow("本机共 " + db.countAll() + " 条记录", null, null));
        data.addView(Ui.divider(this));
        data.addView(settingRow("商户记忆（" + db.countMerchantRules() + " 个商户）",
                Ui.tv(this, "清空", 13, Ui.HINT, false), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmClearMemory();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("导出 CSV（Excel 可直接打开）",
                Ui.tv(this, "导出 ›", 13, Ui.ACC, false), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        doExport();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("导入账单 / 截图识别",
                Ui.tv(this, "在首页 ›", 13, Ui.HINT, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        switchTab(0);
                        Toast.makeText(MainActivity.this, "点右下角「+」→ 导入账单或截图识别",
                                Toast.LENGTH_LONG).show();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("按当前规则重新分类",
                Ui.tv(this, "执行 ›", 13, Ui.ACC, false), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmReclassify();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("合并重复记录",
                Ui.tv(this, "执行 ›", 13, Ui.ACC, false), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmMergeDup();
                    }
                }));
        data.addView(Ui.divider(this));
        data.addView(settingRow("清空全部数据", Ui.tv(this, "清空", 13, Ui.EXP, false),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmClearAll();
                    }
                }));
        col.addView(data);

        TextView about = Ui.tv(this, "小账 v1.8.3 · 无网络权限 · 数据仅存本机", 11, Ui.HINT, false);
        about.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(20);
        col.addView(about, alp);

        sv.addView(col);
        return sv;
    }

    /** 统一深色圆角对话框（系统默认灰底跟深色界面不搭） */
    private AlertDialog styledDialog(AlertDialog.Builder b) {
        AlertDialog d = b.create();
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(Ui.round(this, Ui.CARD, 18));
        }
        d.show();
        return d;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Ui.CARD, 16));
        LinearLayout.LayoutParams lp = Ui.mp(this, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        l.setLayoutParams(lp);
        return l;
    }

    private TextView sectionTitle(String s) {
        TextView t = Ui.tv(this, s, 12, Ui.SUB, false);
        Ui.pad(t, this, 16, 14, 16, 2);
        return t;
    }

    private View settingRow(String label, View right, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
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

    private void showRawDialog() {
        List<Object[]> rows = db.listRaw(60);
        final StringBuilder sb = new StringBuilder();
        if (rows.isEmpty()) {
            sb.append("还没有抓到任何通知。\n\n开启通知读取权限后，用微信或支付宝付一次款试试。\n");
        }
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        int matched = 0;
        for (Object[] r : rows) {
            long ts = ((Long) r[0]).longValue();
            String pkg = (String) r[1];
            String title = (String) r[2];
            String body = (String) r[3];
            int m = ((Integer) r[4]).intValue();
            String reason = (String) r[5];
            if (m == 1) matched++;
            sb.append(m == 1 ? "✓ " : "× ").append(f.format(new Date(ts)))
                    .append("  ").append(pkg).append('\n');
            sb.append("   ").append(title.replace('\n', ' ')).append(" | ")
                    .append(body.replace('\n', ' ')).append('\n');
            if (!reason.isEmpty()) sb.append("   ↳ ").append(reason).append('\n');
            sb.append('\n');
        }
        String header = "共 " + rows.size() + " 条，命中 " + matched + " 条\n\n";

        TextView tv = Ui.tv(this, header + sb.toString(), 11, Ui.SUB, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(2), 1f);
        Ui.pad(tv, this, 16, 12, 16, 12);
        ScrollView sc = new ScrollView(this);
        sc.addView(tv);

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("抓到的通知（用于校准规则）");
        b.setView(sc);
        b.setPositiveButton("复制全部", null);
        b.setNegativeButton("关闭", null);
        b.setNeutralButton("清空日志", null);
        final AlertDialog d = styledDialog(b);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("小账抓取日志", sb.toString()));
                    Toast.makeText(MainActivity.this, "已复制，可以直接发给我", Toast.LENGTH_SHORT).show();
                }
            }
        });
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                db.clearRaw();
                d.dismiss();
                renderTab();
            }
        });
    }

    private void confirmClearAll() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("清空全部数据")
                .setMessage("账目和抓取日志都会被删除，且无法恢复。确定吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("确定清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        db.deleteAll();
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
            Bitmap bmp = BitmapFactory.decodeStream(is);
            if (is != null) is.close();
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
            com.google.mlkit.vision.text.TextRecognizer rec =
                    com.google.mlkit.vision.text.TextRecognition.getClient(
                            new com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build());
            rec.process(com.google.mlkit.vision.common.InputImage.fromBitmap(img, 0))
                    .addOnSuccessListener(new com.google.android.gms.tasks.OnSuccessListener<com.google.mlkit.vision.text.Text>() {
                        @Override
                        public void onSuccess(com.google.mlkit.vision.text.Text text) {
                            onOcrDone(text, img);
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

    private void onOcrDone(com.google.mlkit.vision.text.Text ot, final Bitmap img) {
        String text = ot.getText();
        java.util.List<OcrParser.Line> lines = ocrLines(ot);
        // 账单列表截图（一图多笔）：按每行坐标聚成视觉行再配对，绝不把「支出/收入」汇总当交易
        final OcrParser.Bill bill = OcrParser.parseBill(lines);
        if (bill.billLike && !bill.items.isEmpty()) {
            // 金额二次复核：右侧金额列放大再认一遍，两次不一致的行会标出来（3/5 容易认错）
            recheckAmountsAsync(img, bill, new Runnable() {
                @Override
                public void run() {
                    for (OcrParser.Hit h : bill.items) fixOcrMerchant(h);
                    showBillPreview(bill);
                }
            });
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
        pre.ts = h.ts > 0 ? h.ts : System.currentTimeMillis();
        pre.cents = h.cents;
        pre.kind = h.kind;
        pre.merchant = h.merchant;
        pre.category = db.resolveCategory(h.merchant, h.category);
        pre.note = "截图识别";
        String title = "截图识别结果";
        if (h.correctedFrom != null && !h.correctedFrom.isEmpty()) title += "（商户已按账本纠正）";
        if (h.uncertain) title += "（金额请核对）";
        if (h.kindUncertain) title += "（收支方向请核对）";
        showTxnDialog(pre, title, true);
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
                d.dismiss();
                int dups = 0;
                for (OcrParser.Hit h : chosen) {
                    long ts = h.ts > 0 ? h.ts : System.currentTimeMillis();
                    if (db.findNearbyTxn(h.cents, h.kind, ts - 180000L, ts + 180000L) != null) dups++;
                }
                if (dups > 0) {
                    final java.util.List<OcrParser.Hit> sel = chosen;
                    final int dcount = dups;
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("发现 " + dcount + " 条疑似重复")
                            .setMessage("勾选的交易里有 " + dcount + " 笔和账本已有记录同金额、时间相差不到 3 分钟。")
                            .setPositiveButton("跳过重复", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface x, int w) {
                                    importBillRows(sel, false);
                                }
                            })
                            .setNeutralButton("全部记入", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface x, int w) {
                                    importBillRows(sel, true);
                                }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                } else {
                    importBillRows(chosen, false);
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
        for (OcrParser.Hit h : items) {
            if (h.altCents > 0) anyAlt = true;
            if (h.uncertain) anyUncertain = true;
            if (h.kindUncertain) anyKind = true;
            if (h.correctedFrom != null && !h.correctedFrom.isEmpty()) anyFixed = true;
        }
        StringBuilder sb = new StringBuilder("勾选要导入的；点某一行可改商户 / 金额 / 分类，每笔单独入账");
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
                // 分类以用户在这张弹窗里选中的为准（改了商户也不会偷偷覆盖你的选择）
                h.category = db.resolveCategory(newMerchant, category[0]);
                // 用户确认过的商户/分类记进记忆表：下次识别直接套用
                db.rememberMerchant(h.merchant, h.category);
                d.dismiss();
                onDone.run();
            }
        });
    }
    /** 逐笔入账（来自账单截图）；forceAll=true 表示重复的也照样记 */
    private void importBillRows(java.util.List<OcrParser.Hit> rows, boolean forceAll) {
        int added = 0;
        int skipped = 0;
        java.util.Set<Long> batch = new java.util.HashSet<Long>();
        for (OcrParser.Hit h : rows) {
            long ts = h.ts > 0 ? h.ts : System.currentTimeMillis();
            if (!forceAll) {
                Txn near = db.findNearbyTxn(h.cents, h.kind, ts - 180000L, ts + 180000L);
                if (near != null && !batch.contains(near.id)) {
                    skipped++;
                    continue;
                }
            }
            Txn t = new Txn();
            t.ts = ts;
            t.cents = h.cents;
            t.kind = h.kind;
            t.merchant = h.merchant;
            t.category = db.resolveCategory(h.merchant, h.category);
            t.note = "截图识别";
            t.source = 2;
            t.raw = "ocr:bill";
            long id = db.insertForced(t);
            if (id > 0) {
                batch.add(id);
                added++;
            }
        }
        Notify.checkBudget(MainActivity.this, db);
        renderTab();
        Toast.makeText(this, "已导入 " + added + " 笔" + (skipped > 0 ? "，跳过重复 " + skipped + " 笔" : ""),
                Toast.LENGTH_LONG).show();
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
                        int dups = plan == null ? 0 : plan.duplicates;
                        if (dups > 0) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("发现 " + dups + " 条重复")
                                    .setMessage("这份账单里有 " + dups + " 条与账本已有记录相同（同时间、同金额、同方向），"
                                            + "或与账单里前面的行完全相同。\n\n"
                                            + "跳过重复：只导入新的；\n全部记入：重复的也照样各记一条。")
                                    .setPositiveButton("跳过重复（推荐）", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            runImportPlan(parsed, plan);
                                        }
                                    })
                                    .setNeutralButton("全部记入", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            runImport(parsed, true);
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                        } else {
                            runImportPlan(parsed, plan);
                        }
                    }
                });
            }
        }).start();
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
        int enriched = plan == null ? 0 : plan.enriched;
        if (plan != null) {
            for (ImportPlanner.Op op : plan.ops) {
                Txn t = op.row;
                t.category = db.resolveCategory(t.merchant, t.category);
                if (op.action == ImportPlanner.ADD) {
                    // 前缀必须保持 "csv|"——旧版本写入的指纹就是这个格式，
                    // 换了前缀会让老用户重导入时全部被当成新记录。
                    long id = plan.forceAll ? db.insertForced(t) : db.insert(t, importFingerprint(t));
                    if (id > 0) {
                        added++;
                    } else {
                        dup++;
                    }
                } else if (op.action == ImportPlanner.ENRICH) {
                    db.enrichImport(op.targetId, t.merchant, t.category, t.note, t.srcCat);
                }
            }
        }
        String extra = "";
        if (p.skippedRows > 0) extra = "，跳过 " + p.skippedRows + " 行（退款/关闭/无金额）";
        final String msg = "导入完成（" + p.format + "）：新增 " + added + " 条，重复跳过 " + dup + " 条"
                + (enriched > 0 ? "，补全 " + enriched + " 条" : "") + extra;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                renderTab();
            }
        });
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
        if (existing != null) cal.setTimeInMillis(existing.ts);
        final int[] kind = {existing == null ? 0 : existing.kind};
        final String[] category = {existing == null ? "餐饮" : existing.category};

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(root, this, 18, 16, 18, 4);

        // 预填的新记录（截图识别）id 还是 0，不算编辑已有记录
        final boolean editing = existing != null && existing.id > 0;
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
        final TextView time = Ui.tv(this, "时间  " + fullTime(cal.getTimeInMillis()), 13, Ui.SUB, false);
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
                                cal.set(Calendar.YEAR, y);
                                cal.set(Calendar.MONTH, m);
                                cal.set(Calendar.DAY_OF_MONTH, d);
                                new TimePickerDialog(MainActivity.this,
                                        new TimePickerDialog.OnTimeSetListener() {
                                            @Override
                                            public void onTimeSet(TimePicker view, int h, int mi) {
                                                cal.set(Calendar.HOUR_OF_DAY, h);
                                                cal.set(Calendar.MINUTE, mi);
                                                cal.set(Calendar.SECOND, 0);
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
                Txn t = existing != null ? existing : new Txn();
                if (!editing) t.id = 0;
                // 注意：t 与 existing 是同一个对象，必须先存下旧分类再赋值
                final String oldCategory = editing ? existing.category : "";
                t.ts = cal.getTimeInMillis();
                t.cents = cents;
                t.kind = kind[0];
                t.category = category[0];
                t.merchant = merchant.getText().toString().trim();
                t.note = note.getText().toString().trim();
                // 用户改过分类的商户记进记忆表，下次自动套用
                if (!editing || !oldCategory.equals(t.category)) {
                    db.rememberMerchant(t.merchant, t.category);
                }
                if (!editing) {
                    t.source = fromOcr ? 2 : 1;
                    // 明确区分截图来源与文件导入，导入配对时只把截图记录当候选。
                    if (fromOcr) t.raw = "ocr:single";
                    // 截图识别：同金额 + 3 分钟内已有记录 → 先问用户要不要去重
                    Txn near = fromOcr ? db.findNearbyTxn(cents, t.kind, t.ts - 180000L, t.ts + 180000L) : null;
                    if (near != null) {
                        final Txn cand = t;
                        final AlertDialog dlg = d;
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("疑似重复")
                                .setMessage("账本里已经有一笔：\n" + fullTime(near.ts) + "  ¥" + Ui.money(near.cents)
                                        + "  " + near.category
                                        + (near.merchant == null || near.merchant.isEmpty() ? "" : " · " + near.merchant)
                                        + "\n\n同金额、时间相差不到 3 分钟。要跳过这次吗？")
                                .setNegativeButton("仍然记入", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface x, int w) {
                                        db.insertForced(cand);
                                        Notify.checkBudget(MainActivity.this, db);
                                        dlg.dismiss();
                                        monthOffset = 0;
                                        renderTab();
                                        Toast.makeText(MainActivity.this, "已记入（未去重）", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setPositiveButton("跳过", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface x, int w) {
                                        dlg.dismiss();
                                        Toast.makeText(MainActivity.this, "已跳过，没有重复记账", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .show();
                        return;
                    }
                    db.insert(t, "");
                    Notify.checkBudget(MainActivity.this, db);
                } else {
                    db.update(t);
                }
                d.dismiss();
                monthOffset = 0;
                renderTab();
                Toast.makeText(MainActivity.this, "已保存", Toast.LENGTH_SHORT).show();
            }
        });
        if (editing) {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    db.delete(existing.id);
                    d.dismiss();
                    renderTab();
                }
            });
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
}

