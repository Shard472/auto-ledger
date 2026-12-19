package com.dsh.autoledger.recon;

import com.dsh.autoledger.LedgerSounds;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Db;
import com.dsh.autoledger.LedgerService;
import com.dsh.autoledger.Notify;
import com.dsh.autoledger.R;
import com.dsh.autoledger.Txn;
import com.dsh.autoledger.Ui;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A09 智能对账界面（独立 Activity，由「＋ → 导入账单 → 智能对账」启动）：
 * 用户自选微信/支付宝导出的 CSV/XLSX → 后台解析与匹配 → 预览范围与四组差异 → 逐行查看文件/账本两侧并处理
 * → 二次确认 → 提交（复核预览后自动入账/编辑/删除/并发/部分失败）→ 结果与仅重试失败项。
 *
 * 全部本地离线：不联网、不登录、不上传、不新增权限；预览/返回/取消不写账；不把账单正文或交易号写日志/诊断。
 * 账本写入全部走 ReconEngine + DbLedger（包装现有 Db 公共方法）；关联映射存独立 recon.db（ReconStore）。
 */
public class ReconcileActivity extends Activity {
    private final LedgerSounds sounds=new LedgerSounds();
    @Override protected void onResume(){ super.onResume(); sounds.resume(this); }
    @Override protected void onPause(){ sounds.pause(); super.onPause(); }


    private static final int REQ_PICK = 501;
    private static final String PREF = "app";
    private static final String K_DARK = "dark_mode";
    private static final String K_THEME_MODE = "theme_mode";
    private static final String STATE_URI = "recon_uri";
    private static final int PAGE = 50;
    private static final int MAX_FILE_BYTES = 30 * 1024 * 1024;
    private static final int LEDGER_PICK_LIMIT = 300;

    private Db db;
    private ReconStore store;
    private LinearLayout box;
    private Uri currentUri;
    private String currentName = "";
    private String landingError = "";
    private String loadingText = "正在解析并匹配…";
    private ReconFile file;
    private ReconResult preview;
    private final Map<String, ReconAction.Decision> decisions = new HashMap<String, ReconAction.Decision>();
    private ReconCommit.Result lastResult;
    private Map<String, ReconAction.Decision> lastDecisions;
    private boolean loading;
    private boolean submitting;
    private int loadSeq;
    private int groupFilter = -1;
    private int groupShown = PAGE;
    private TextView decisionSummary;
    private TextView submitBtn;
    private TextView retryBtn;

    // =====================================================================
    // 生命周期 / 主题
    // =====================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        boolean dark = resolveDarkTheme();
        Ui.applyTheme(dark);
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        applyWindowTheme();
        db = Db.get(this);
        store = ReconStore.get(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Ui.BG);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(28));
        scroll.addView(box, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        renderLanding();
        if (savedInstanceState != null) {
            String uri = savedInstanceState.getString(STATE_URI, "");
            if (!uri.isEmpty()) {
                try {
                    currentUri = Uri.parse(uri);
                    loadFile(currentUri);
                } catch (Throwable ignored) {
                    currentUri = null;
                }
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        try {
            out.putString(STATE_URI, currentUri == null ? "" : currentUri.toString());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (submitting) {
            toast("正在提交对账，请稍候…");
            return;
        }
        if (loading) {
            // 解析/匹配中：直接退出即取消，后台结果不再落屏、更不会写账
            loadSeq++;
            loading = false;
            finish();
            return;
        }
        if (groupFilter >= 0) {
            groupFilter = -1;
            renderPreview();
            return;
        }
        super.onBackPressed();
    }

    private boolean systemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private String themeMode() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String mode = sp.getString(K_THEME_MODE, null);
        if ("dark".equals(mode) || "light".equals(mode) || "system".equals(mode)) return mode;
        if (sp.contains(K_DARK)) return sp.getBoolean(K_DARK, true) ? "dark" : "light";
        return "system";
    }

    private boolean resolveDarkTheme() {
        String mode = themeMode();
        if ("dark".equals(mode)) return true;
        if ("light".equals(mode)) return false;
        return systemDark();
    }

    private void applyWindowTheme() {
        try {
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(Ui.BG);
            if (Build.VERSION.SDK_INT >= 26) {
                getWindow().setNavigationBarDividerColor(Ui.BG);
            }
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            int lightStatus = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            int lightNav = 0x00000010;
            if (Ui.isDark()) {
                flags &= ~lightStatus;
                flags &= ~lightNav;
            } else {
                flags |= lightStatus;
                flags |= lightNav;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().getDecorView().setBackgroundColor(Ui.BG);
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    // 文件选择 / 读取 / 后台解析匹配
    // =====================================================================

    private void pickFile() {
        if (loading || submitting) return;
        landingError = "";
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Throwable t) {
            toast("打不开文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            loadFile(data.getData());
        }
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        String p = uri.getLastPathSegment();
        return p == null ? "账单文件" : p;
    }

    /** 后台读取文件 → ReconFile.parse（复用 Csv/Xlsx）→ 账本快照 → ReconEngine.analyze（只读）。 */
    private void loadFile(final Uri uri) {
        if (loading || submitting) return;
        loading = true;
        loadingText = "正在解析并匹配…";
        currentUri = uri;
        landingError = "";
        final int seq = ++loadSeq;
        renderLoading();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String name = displayName(uri);
                ReconFile f = null;
                String err = "";
                try {
                    InputStream is = getContentResolver().openInputStream(uri);
                    if (is == null) {
                        err = "文件读不出来，请换一个文件";
                    } else {
                        byte[] data = Csv.readAll(is);
                        try {
                            is.close();
                        } catch (Throwable ignored) {
                        }
                        if (data.length > MAX_FILE_BYTES) {
                            err = "文件过大（超过 30MB），请导出较小期间的账单";
                        } else {
                            f = ReconFile.parse(data, name);
                        }
                    }
                } catch (Throwable t) {
                    err = "读取文件失败（" + t.getClass().getSimpleName() + "）";
                }
                final ReconFile ff = f;
                final String ferr = err;
                ReconResult r = null;
                if (ff != null && (ff.error == null || ff.error.isEmpty()) && ferr.isEmpty()) {
                    try {
                        r = ReconEngine.analyze(ff, db.listAll(), store);
                    } catch (Throwable t) {
                        r = null;
                    }
                }
                final ReconResult rr = r;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != loadSeq || dead()) return;
                        loading = false;
                        if (!ferr.isEmpty()) {
                            renderError(ferr);
                            return;
                        }
                        if (ff == null) {
                            renderError("文件无法解析");
                            return;
                        }
                        if (ff.error != null && !ff.error.isEmpty()) {
                            renderError(ff.error);
                            return;
                        }
                        if (rr == null) {
                            renderError("读取账本或匹配时出错，请重试");
                            return;
                        }
                        file = ff;
                        currentName = ff.fileName;
                        preview = rr;
                        decisions.clear();
                        lastResult = null;
                        lastDecisions = null;
                        groupFilter = -1;
                        groupShown = PAGE;
                        renderPreview();
                    }
                });
            }
        }).start();
    }

    private void reloadCurrent() {
        if (loading || submitting) return;
        if (currentUri != null) loadFile(currentUri);
        else renderLanding();
    }

    // =====================================================================
    // 通用 UI 构件
    // =====================================================================

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lpTop(int w, int h, float topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        return p;
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    /** Activity 已结束或因配置变化被销毁：后台线程的结果不再落屏。 */
    private boolean dead() {
        try {
            return isFinishing() || isDestroyed();
        } catch (Throwable t) {
            return isFinishing();
        }
    }

    private void sendRefresh() {
        try {
            Intent i = new Intent(LedgerService.ACTION_REFRESH);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = Ui.tv(this, s, sp, color, bold);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.stroke(this, Ui.CARD, Ui.LINE, 16));
        Ui.pad(c, this, 14, 12, 14, 12);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(10);
        c.setLayoutParams(p);
        return c;
    }

    private LinearLayout topBar(String left, View.OnClickListener leftClick, String title,
                                String right, View.OnClickListener rightClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.pad(row, this, 0, 2, 0, 10);
        TextView l = text(left == null ? "" : left, 14, Ui.ACC, true);
        Ui.pad(l, this, 4, 8, 10, 8);
        l.setClickable(left != null);
        if (leftClick != null) l.setOnClickListener(leftClick);
        if (left == null) l.setVisibility(View.INVISIBLE);
        row.addView(l);
        TextView t = text(title, 19, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        TextView r = text(right == null ? "" : right, 14, Ui.ACC, true);
        Ui.pad(r, this, 10, 8, 4, 8);
        r.setClickable(right != null);
        if (rightClick != null) r.setOnClickListener(rightClick);
        if (right == null) r.setVisibility(View.INVISIBLE);
        row.addView(r);
        return row;
    }

    private View kv(String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(row, this, 0, 3, 0, 3);
        TextView l = text(label, 12, Ui.SUB, false);
        l.setMinWidth(dp(58));
        row.addView(l);
        TextView v = text(value == null ? "" : value, 13, Ui.TEXT, false);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(v);
        return row;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 15, Ui.TEXT, true);
        Ui.pad(t, this, 0, 0, 0, 6);
        return t;
    }

    private TextView note(String s) {
        TextView t = text(s, 12, Ui.SUB, false);
        Ui.pad(t, this, 0, 4, 0, 2);
        return t;
    }

    private TextView button(String s, boolean primary) {
        TextView t = primary ? Ui.primaryButton(this, s) : text(s, 14, Ui.PRIMARY, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(46));
        if (!primary) {
            Ui.pad(t, this, 14, 11, 14, 11);
            t.setBackground(Ui.stroke(this, 0x00000000, Ui.LINE, 14));
        }
        t.setClickable(true);
        return t;
    }

    private TextView chip(String s, boolean selected) {
        TextView t = text(s, 12, selected ? Ui.ON_PRIMARY : Ui.ACC, true);
        t.setGravity(Gravity.CENTER);
        Ui.pad(t, this, 10, 7, 10, 7);
        t.setBackground(selected ? Ui.round(this, Ui.PRIMARY, 12) : Ui.stroke(this, Ui.CARD2, Ui.LINE, 12));
        t.setClickable(true);
        return t;
    }

    private void addFull(LinearLayout parent, View v, float topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        parent.addView(v, p);
    }

    private int groupColor(int group) {
        switch (group) {
            case ReconRow.GROUP_MATCHED: return Ui.INC;
            case ReconRow.GROUP_MISSING: return Ui.EXP;
            case ReconRow.GROUP_DUP: return Ui.isDark() ? Ui.GOLD : 0xFFB7791F;
            default: return Ui.ACC;
        }
    }

    // =====================================================================
    // 首页 / 加载 / 错误
    // =====================================================================

    private void renderLanding() {
        box.removeAllViews();
        box.addView(topBar(null, null, "智能对账", "关闭", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }));

        LinearLayout intro = card();
        intro.addView(sectionTitle("本地离线对账"));
        com.dsh.autoledger.LanCompanion.audit(this,intro);
        intro.addView(text("选择微信或支付宝导出的 CSV / XLSX 账单，与账本逐笔核对，找出漏记、重复和需要你确认的记录。", 14, Ui.TEXT, false));
        intro.addView(note("不登录、不上传、不新增权限；全程在本机处理。预览、返回、取消都不写账，只有确认提交才会写入。"));
        TextView pick = button("选择账单文件", true);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile();
            }
        });
        addFull(intro, pick, 10);
        box.addView(intro);

        LinearLayout tips = card();
        tips.addView(sectionTitle("开始前请知道"));
        tips.addView(bullet("来源与账期从文件说明行读取；若文件不是完整月账单或缺少账期，会标注「无法充分比较」。"));
        tips.addView(bullet("缺日期、无金额、整笔退款、关闭订单、转账、不计收支会单独排除并说明原因；部分退款与方向不明单列核对，不会直接落成支出。"));
        tips.addView(bullet("同额同时间只作为候选；跨渠道同笔只作候选；疑似重复默认不新增、不删除；每条账本记录最多分配一条文件交易。"));
        tips.addView(bullet("提交前会显示将新增/关联/补全/跳过的笔数；提交时会重新核对账本，预览后被自动入账、编辑或删除的记录会回到待核对。"));
        tips.addView(bullet("交易号与账单内容只在本机使用；不会写入诊断或日志。演示与测试请使用虚构账单。"));
        box.addView(tips);

        if (landingError != null && !landingError.isEmpty()) {
            LinearLayout err = card();
            err.setBackground(Ui.stroke(this, Ui.CARD, Ui.EXP, 16));
            err.addView(sectionTitle("无法开始对账"));
            err.addView(text(landingError, 13, Ui.EXP, true));
            err.addView(note("请确认文件是微信/支付宝导出的 CSV 或 XLSX 账单，并重新选择。"));
            TextView retry = button("重新选择文件", false);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pickFile();
                }
            });
            addFull(err, retry, 8);
            box.addView(err);
        }

        LinearLayout foot = card();
        foot.addView(note("入口：＋ → 导入账单 → 智能对账。普通导入仍保留在「＋ → 导入账单」，两者互不影响。"));
        box.addView(foot);
    }

    private View bullet(String s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(row, this, 0, 4, 0, 4);
        TextView dot = text("·", 15, Ui.ACC, true);
        dot.setMinWidth(dp(12));
        row.addView(dot);
        TextView t = text(s, 13, Ui.TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        return row;
    }

    private void renderError(String msg) {
        landingError = msg == null ? "操作失败" : msg;
        loading = false;
        renderLanding();
    }

    private void renderLoading() {
        box.removeAllViews();
        box.addView(topBar("‹ 返回", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onBackPressed();
            }
        }, "智能对账", null, null));
        LinearLayout c = card();
        c.setGravity(Gravity.CENTER);
        Ui.pad(c, this, 14, 28, 14, 28);
        ProgressBar pb = new ProgressBar(this);
        pb.setIndeterminate(true);
        c.addView(pb);
        TextView t = text(loadingText, 14, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        Ui.pad(t, this, 0, 14, 0, 0);
        c.addView(t);
        TextView sub = text("解析与匹配在后台进行，大文件也不会卡住界面；可点左上角返回取消，取消不会写账。", 12, Ui.SUB, false);
        sub.setGravity(Gravity.CENTER);
        Ui.pad(sub, this, 0, 8, 0, 0);
        c.addView(sub);
        box.addView(c);
    }

    // =====================================================================
    // 预览
    // =====================================================================

    private void renderPreview() {
        if (preview == null || file == null) {
            renderLanding();
            return;
        }
        if (groupFilter >= 0) {
            renderGroup();
            return;
        }
        box.removeAllViews();
        final ReconFile f = file;
        final ReconResult r = preview;
        box.addView(topBar("‹ 返回", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }, "智能对账", "重新选择", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile();
            }
        }));

        // ---- 文件与范围 ----
        LinearLayout fc = card();
        fc.addView(sectionTitle("文件与范围"));
        fc.addView(kv("文件", f.fileName));
        fc.addView(kv("来源", f.channelLabel() + " · " + f.format));
        fc.addView(kv("账期", f.periodExplicit ? f.periodText : "未注明（无法充分比较）"));
        fc.addView(kv("可比范围", r.scopeText));
        fc.addView(kv("有效记录", f.validCount + " 笔 · 支出合计 " + ReconText.yuan(f.expenseCents)
                + " · 收入合计 " + ReconText.yuan(f.incomeCents)));
        fc.addView(kv("数据行", f.totalRows + " 行：有效 " + f.validCount + " · 排除 " + f.excludedCount
                + " · 待核对（不确定）" + f.uncertainCount + " · 忽略空白/说明 " + f.ignoredRows));
        if (r.scopeWarning != null && !r.scopeWarning.isEmpty()) {
            TextView w = text("⚠ " + r.scopeWarning, 13, Ui.EXP, true);
            Ui.pad(w, this, 0, 8, 0, 0);
            fc.addView(w);
        }
        fc.addView(note(f.periodExplicit
                ? "账期与来源以文件说明行为准，请先核对再提交。仅与该来源和期间比较；其他平台、现金和文件未覆盖的部分不视为错误。"
                : "文件未注明账期：只能按文件记录时间范围参考，无法与整月账本充分比较；账本独有项仅供参考，不视为错误。"));
        box.addView(fc);

        // ---- 排除行（按原因分组） ----
        if (f.excludedCount > 0) {
            LinearLayout ec = card();
            ec.addView(sectionTitle("排除行（" + f.excludedCount + " 行，不参与匹配与合计）"));
            LinkedHashMap<Integer, List<Integer>> byReason = new LinkedHashMap<Integer, List<Integer>>();
            for (ReconRow row : f.excluded) {
                List<Integer> lines = byReason.get(Integer.valueOf(row.reconCode));
                if (lines == null) {
                    lines = new ArrayList<Integer>();
                    byReason.put(Integer.valueOf(row.reconCode), lines);
                }
                lines.add(Integer.valueOf(row.lineNo));
            }
            for (Map.Entry<Integer, List<Integer>> e : byReason.entrySet()) {
                int code = e.getKey().intValue();
                List<Integer> lines = e.getValue();
                StringBuilder lb = new StringBuilder();
                for (int i = 0; i < lines.size() && i < 8; i++) {
                    if (i > 0) lb.append("、");
                    lb.append(lines.get(i));
                }
                if (lines.size() > 8) lb.append(" 等");
                TextView t = text(ReconText.reasonLabel(code) + "  " + lines.size() + " 行（第 " + lb + " 行）",
                        13, Ui.TEXT, true);
                Ui.pad(t, this, 0, 7, 0, 0);
                ec.addView(t);
                ec.addView(note(ReconText.reasonExplain(code)));
            }
            ec.addView(note("排除行不会被写入账本；转账等如需记账请用普通导入或手动记账。"));
            box.addView(ec);
        }

        // ---- 待核对（不确定，单列） ----
        if (f.uncertainCount > 0) {
            LinearLayout uc = card();
            uc.addView(sectionTitle("待核对（不确定，单列）" + f.uncertainCount + " 行"));
            uc.addView(note(r.uncertainNote));
            int shown = 0;
            for (ReconRow row : f.uncertain) {
                if (shown >= 30) break;
                shown++;
                String line = "第 " + row.lineNo + " 行 · " + ReconText.time(row.txn.ts) + " · "
                        + safe(row.txn.merchant) + " · " + ReconText.signedAmount(row.txn.cents, row.txn.kind)
                        + " · " + row.reasonLabel();
                TextView t = text(line, 13, Ui.TEXT, false);
                Ui.pad(t, this, 0, 5, 0, 0);
                uc.addView(t);
                uc.addView(note(row.reasonExplain()));
            }
            if (f.uncertainCount > shown) uc.addView(note("另有 " + (f.uncertainCount - shown) + " 行未展开。"));
            box.addView(uc);
        }

        // ---- 四组差异清单 ----
        LinearLayout gc = card();
        gc.addView(sectionTitle("差异清单"));
        gc.addView(note("四组之和 " + r.groupSum() + " = 参与对账行数 " + r.validCount()
                + "；每条文件行只计一次，补全不重复计数。默认全部暂不处理，需你逐行选择。"));
        int[] groups = {ReconRow.GROUP_MATCHED, ReconRow.GROUP_MISSING, ReconRow.GROUP_DUP, ReconRow.GROUP_REVIEW};
        for (final int g : groups) {
            int count = groupCount(r, g);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(row, this, 10, 10, 10, 10);
            row.setBackground(Ui.stroke(this, Ui.BG, Ui.LINE, 14));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(7);
            row.setLayoutParams(rp);
            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.VERTICAL);
            mid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView name = text(ReconText.groupLabel(g), 15, groupColor(g), true);
            mid.addView(name);
            mid.addView(text(ReconText.groupHint(g), 11, Ui.SUB, false));
            row.addView(mid);
            TextView num = text(String.valueOf(count), 22, groupColor(g), true);
            Ui.pad(num, this, 10, 0, 8, 0);
            row.addView(num);
            row.addView(text("›", 20, Ui.SUB, false));
            row.setClickable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openGroup(g);
                }
            });
            gc.addView(row);
        }
        box.addView(gc);

        // ---- 账本独有项 ----
        LinearLayout lc = card();
        lc.addView(sectionTitle("账本独有项（另列，不计入文件合计）"));
        lc.addView(text("可比范围内账本有、但未与任何文件行匹配或候选的 " + r.ledgerOnly.size() + " 笔。", 13, Ui.TEXT, false));
        lc.addView(note(r.ledgerOnlyNote));
        if (!r.ledgerOnly.isEmpty()) {
            TextView b = button("查看账本独有项（" + r.ledgerOnly.size() + " 笔）", false);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showLedgerOnlyDialog();
                }
            });
            addFull(lc, b, 6);
        }
        box.addView(lc);

        addDecisionFooter();
    }

    private String safe(String s) {
        return s == null || s.isEmpty() ? "（无商户）" : s;
    }

    private int groupCount(ReconResult r, int group) {
        switch (group) {
            case ReconRow.GROUP_MATCHED: return r.matchedCount;
            case ReconRow.GROUP_MISSING: return r.missingCount;
            case ReconRow.GROUP_DUP: return r.duplicateCount;
            default: return r.reviewCount;
        }
    }

    private List<ReconResult.RowResult> groupRows(int group) {
        List<ReconResult.RowResult> out = new ArrayList<ReconResult.RowResult>();
        if (preview == null) return out;
        for (ReconResult.RowResult rr : preview.rows) {
            if (rr.group == group) out.add(rr);
        }
        return out;
    }

    private void addDecisionFooter() {
        LinearLayout dc = card();
        dc.addView(sectionTitle("下一步"));
        decisionSummary = text("", 13, Ui.TEXT, false);
        dc.addView(decisionSummary);
        dc.addView(note("提交前会再次显示将新增/关联/补全/跳过的笔数；提交时重新核对账本，冲突回到待核对。"));
        submitBtn = button("提交对账…", true);
        submitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitClicked();
            }
        });
        addFull(dc, submitBtn, 8);
        TextView back = button("返回（不写账）", false);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        addFull(dc, back, 6);
        box.addView(dc);
        updateDecisionSummary();
    }

    private void updateDecisionSummary() {
        if (decisionSummary == null || preview == null) return;
        ReconEngine.PlanCounts pc = ReconEngine.planCounts(preview, decisions);
        int writes = pc.newCount + pc.linkCount + pc.enrichCount;
        StringBuilder sb = new StringBuilder();
        sb.append("已选：补记 ").append(pc.newCount).append(" 笔（新增支出 ")
                .append(ReconText.yuan(pc.addExpenseCents)).append("、新增收入 ")
                .append(ReconText.yuan(pc.addIncomeCents)).append("）\n");
        sb.append("关联已有 ").append(pc.linkCount).append(" 笔 · 仅补空白字段 ")
                .append(pc.enrichCount).append(" 笔 · 跳过/暂不处理 ").append(pc.skipCount).append(" 笔");
        decisionSummary.setText(sb.toString());
        if (submitBtn != null) {
            submitBtn.setText(writes > 0 ? "提交对账（将写入 " + writes + " 笔）" : "提交对账（当前无需写入）");
            submitBtn.setAlpha(writes > 0 ? 1f : 0.55f);
        }
    }

    private void submitClicked() {
        if (loading || submitting || preview == null || file == null) return;
        ReconEngine.PlanCounts pc = ReconEngine.planCounts(preview, decisions);
        if (pc.newCount + pc.linkCount + pc.enrichCount == 0) {
            toast("当前都是暂不处理，没有要写入的改动；直接返回不会写账");
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append("将新增 ").append(pc.newCount).append(" 笔（支出 ")
                .append(ReconText.yuan(pc.addExpenseCents)).append("、收入 ")
                .append(ReconText.yuan(pc.addIncomeCents)).append("）\n");
        msg.append("关联已有记录 ").append(pc.linkCount).append(" 笔\n");
        msg.append("仅补空白字段 ").append(pc.enrichCount).append(" 笔\n");
        msg.append("跳过 / 暂不处理 ").append(pc.skipCount).append(" 笔\n\n");
        msg.append("提交时会重新查询账本复核：预览后新增的自动流水、被编辑或删除的记录、并发提交冲突都会回到待核对，不会覆盖你的修改。\n");
        msg.append("不会清空账本；完成后再刷新首页、明细、统计和预算。");
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("确认提交对账");
        b.setMessage(msg.toString());
        b.setNegativeButton("取消", null);
        b.setPositiveButton("确认提交", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                doCommit();
            }
        });
        b.show();
    }

    // =====================================================================
    // 提交 / 重试 / 刷新
    // =====================================================================

    private void doCommit() {
        if (submitting || loading || preview == null || file == null) return;
        submitting = true;
        final ReconFile f = file;
        final ReconResult p = preview;
        final Map<String, ReconAction.Decision> d = new HashMap<String, ReconAction.Decision>();
        for (Map.Entry<String, ReconAction.Decision> e : decisions.entrySet()) {
            d.put(e.getKey(), e.getValue().copy());
        }
        if (submitBtn != null) {
            submitBtn.setAlpha(0.55f);
            submitBtn.setText("正在提交…");
        }
        toast("正在提交对账…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                ReconCommit.Result res = null;
                String err = "";
                try {
                    ReconCommit.Request req = new ReconCommit.Request();
                    req.file = f;
                    req.preview = p;
                    req.decisions = d;
                    res = store.commit(req);
                    afterWriteBatch(res);
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName();
                }
                final ReconCommit.Result rr = res;
                final String ee = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        submitting = false;
                        if (dead()) return;
                        if (rr == null) sounds.play(LedgerSounds.ERROR);
                        else sounds.batch(rr.added + rr.linked + rr.enriched, rr.failed);
                        if (rr == null) {
                            AlertDialog.Builder b = new AlertDialog.Builder(ReconcileActivity.this);
                            b.setTitle("提交出现异常");
                            b.setMessage("LinkRollback".equals(ee)
                                    ? "保存关联失败，本批已回滚，没有新增或修改流水。请重新对账。"
                                    : "未能确认写入结果（" + ee + "）。请重新对账核对最新差异后再操作，不会清空账本。");
                            b.setNegativeButton("关闭", null);
                            b.setPositiveButton("重新对账", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    reloadCurrent();
                                }
                            });
                            b.show();
                            if (submitBtn != null) updateDecisionSummary();
                            return;
                        }
                        lastDecisions = d;
                        lastResult = rr;
                        // 提交后不在旧预览/旧分组上返回，避免看到过期差异
                        groupFilter = -1;
                        renderResult();
                    }
                });
            }
        }).start();
    }

    /** 一批写入后：预算检查至多一次；发刷新广播。 */
    private void afterWriteBatch(ReconCommit.Result r) {
        if (r == null) return;
        if (r.added > 0) {
            try {
                Notify.checkBudget(this, db);
            } catch (Throwable ignored) {
            }
        }
        sendRefresh();
    }

    private void doRetry() {
        if (submitting || loading || lastResult == null || lastResult.failedRows.isEmpty()
                || preview == null || file == null) return;
        final Set<String> fps = new HashSet<String>();
        for (ReconCommit.Outcome o : lastResult.failedRows) fps.add(o.row.rowFp);
        final Map<String, ReconAction.Decision> d = lastDecisions == null
                ? new HashMap<String, ReconAction.Decision>() : lastDecisions;
        final ReconFile f = file;
        final ReconResult p = preview;
        submitting = true;
        toast("正在仅重试失败项…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                ReconCommit.Result res = null;
                String err = "";
                try {
                    ReconCommit.Request req = new ReconCommit.Request();
                    req.file = f;
                    req.preview = p;
                    req.decisions = d;
                    req.retryRowFps = fps;
                    res = store.commit(req);
                    afterWriteBatch(res);
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName();
                }
                final ReconCommit.Result rr = res;
                final String ee = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        submitting = false;
                        if (dead()) return;
                        if (rr == null) sounds.play(LedgerSounds.ERROR);
                        else sounds.batch(rr.added + rr.linked + rr.enriched, rr.failed);
                        if (rr == null) {
                            toast("重试出现异常（" + ee + "），请重新对账核对");
                            renderResult();
                            return;
                        }
                        if (lastResult != null) lastResult.accumulateRetry(rr);
                        renderResult();
                    }
                });
            }
        }).start();
    }

    // =====================================================================
    // 结果页
    // =====================================================================

    private void renderResult() {
        if (lastResult == null) {
            renderLanding();
            return;
        }
        final ReconCommit.Result res = lastResult;
        box.removeAllViews();
        box.addView(topBar("‹ 返回首页", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }, "对账结果", "重新对账", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadCurrent();
            }
        }));

        LinearLayout sc = card();
        sc.addView(sectionTitle("本次提交结果（按实际成功行数）"));
        TextView big = text("新增 " + res.added + " · 补全 " + res.enriched + " · 关联 " + res.linked
                + "\n跳过 " + res.skipped + " · 待处理 " + res.pending + " · 失败 " + res.failed, 16, Ui.TEXT, true);
        Ui.pad(big, this, 0, 2, 0, 6);
        sc.addView(big);
        sc.addView(text("新增支出 " + ReconText.yuan(res.addedExpenseCents) + " · 新增收入 "
                + ReconText.yuan(res.addedIncomeCents), 14, Ui.ACC, true));
        sc.addView(note("跳过 = 忽略 " + res.ignored + " + 暂不处理 " + res.leftForLater + " + 已匹配/无需写入；"
                + "待处理 = 提交复核发现的冲突（已回到待核对，未写入）；失败 = 写入失败，可仅重试失败项。"));
        if (res.skipped > 0) {
            int already = res.skipped - res.ignored - res.leftForLater;
            sc.addView(note("跳过构成：忽略 " + res.ignored + " 笔 · 暂不处理 " + res.leftForLater
                    + " 笔 · 已匹配或无需写入 " + Math.max(0, already) + " 笔。"));
        }
        box.addView(sc);

        if (res.failed > 0 && !res.failedRows.isEmpty()) {
            LinearLayout fc = card();
            fc.setBackground(Ui.stroke(this, Ui.CARD, Ui.EXP, 16));
            fc.addView(sectionTitle("失败 " + res.failed + " 笔（可仅重试失败项）"));
            fc.addView(note("失败项未写入账本，也没有成功标记；重试只处理这些行，不会重复处理已成功的行。"));
            int shown = 0;
            for (ReconCommit.Outcome o : res.failedRows) {
                if (shown >= 40) break;
                shown++;
                fc.addView(outcomeLine(o, Ui.EXP));
            }
            if (res.failedRows.size() > shown) fc.addView(note("另有 " + (res.failedRows.size() - shown) + " 笔未展开。"));
            TextView rb = button("仅重试失败项（" + res.failed + " 笔）", true);
            rb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    doRetry();
                }
            });
            addFull(fc, rb, 8);
            box.addView(fc);
        }

        if (res.pending > 0 && !res.pendingRows.isEmpty()) {
            LinearLayout pc = card();
            pc.setBackground(Ui.stroke(this, Ui.CARD, Ui.GOLD, 16));
            pc.addView(sectionTitle("待处理 " + res.pending + " 笔（冲突，回到待核对，未写入）"));
            pc.addView(note("预览后账本出现新记录、目标被编辑/删除、或该行已被其他提交处理。未覆盖任何用户修改；请重新对账查看最新差异。"));
            int shown = 0;
            for (ReconCommit.Outcome o : res.pendingRows) {
                if (shown >= 40) break;
                shown++;
                pc.addView(outcomeLine(o, Ui.TEXT));
            }
            if (res.pendingRows.size() > shown) pc.addView(note("另有 " + (res.pendingRows.size() - shown) + " 笔未展开。"));
            TextView rb = button("重新对账，查看最新差异", true);
            rb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    reloadCurrent();
                }
            });
            addFull(pc, rb, 8);
            box.addView(pc);
        }

        // 成功写入明细
        List<ReconCommit.Outcome> ok = new ArrayList<ReconCommit.Outcome>();
        for (ReconCommit.Outcome o : res.outcomes) {
            if (o.state == ReconCommit.ST_ADDED || o.state == ReconCommit.ST_ENRICHED
                    || o.state == ReconCommit.ST_LINKED) ok.add(o);
        }
        if (!ok.isEmpty()) {
            LinearLayout wc = card();
            wc.addView(sectionTitle("已写入 " + ok.size() + " 笔"));
            int shown = 0;
            for (ReconCommit.Outcome o : ok) {
                if (shown >= 60) break;
                shown++;
                wc.addView(outcomeLine(o, Ui.TEXT));
            }
            if (ok.size() > shown) wc.addView(note("另有 " + (ok.size() - shown) + " 笔未展开。"));
            box.addView(wc);
        }

        LinearLayout foot = card();
        foot.addView(note("首页、明细、统计和预算已发出刷新（预算提醒一批至多一次）；如未刷新，返回首页即可看到最新数据。再次对账同一文件默认新增 0 笔。"));
        TextView again = button("重新对账（查看最新差异）", false);
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadCurrent();
            }
        });
        addFull(foot, again, 2);
        TextView done = button("完成，返回首页", true);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        addFull(foot, done, 6);
        box.addView(foot);
    }

    private View outcomeLine(ReconCommit.Outcome o, int color) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(v, this, 0, 6, 0, 4);
        String head = "第 " + o.row.lineNo + " 行 · " + safe(o.row.txn.merchant) + " · "
                + ReconText.signedAmount(o.row.txn.cents, o.row.txn.kind) + " [" + ReconText.actionLabel(o.action) + "] → " + o.stateLabel();
        v.addView(text(head, 13, color, true));
        String detail = o.detail == null ? "" : o.detail;
        if (!detail.isEmpty()) v.addView(text(detail, 12, Ui.SUB, false));
        return v;
    }

    // =====================================================================
    // 分组列表
    // =====================================================================

    private void openGroup(int group) {
        groupFilter = group;
        groupShown = PAGE;
        renderGroup();
    }

    private void renderGroup() {
        if (preview == null || file == null || groupFilter < 0) {
            renderPreview();
            return;
        }
        final int g = groupFilter;
        final List<ReconResult.RowResult> rows = groupRows(g);
        box.removeAllViews();
        box.addView(topBar("‹ 返回预览", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                groupFilter = -1;
                renderPreview();
            }
        }, ReconText.groupLabel(g) + "（" + rows.size() + "）", "重新选择", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile();
            }
        }));

        LinearLayout hc = card();
        hc.addView(text(ReconText.groupHint(g), 13, Ui.TEXT, false));
        String extra;
        if (g == ReconRow.GROUP_MATCHED) {
            extra = "点任一行可看文件/账本两侧与匹配依据；有空白字段时可点「补全空白字段」（只补空，不覆盖已有分类/备注/金额）。如自动匹配有误，可逐行选择「保留为独立交易」。";
        } else if (g == ReconRow.GROUP_MISSING) {
            extra = "这些是文件有、账本没有的记录，默认不勾选。确认漏记后可点「补记」，或逐行查看详情后选择补记/关联已有/忽略/暂不处理。";
        } else if (g == ReconRow.GROUP_DUP) {
            extra = "这些行与文件内前面的行内容相同，默认不新增、不删除。如确认是另一笔真实交易，请逐行打开详情选择「保留为独立交易」；否则忽略或暂不处理。";
        } else {
            extra = "有候选或存在冲突，证据不足不自动落账。请逐行打开详情：选一条账本记录后「关联已有记录」或「仅补空白字段」，也可「补记」为新记录、忽略或暂不处理。";
        }
        hc.addView(note(extra));
        if (rows.isEmpty()) {
            hc.addView(text("这一组没有记录。", 13, Ui.SUB, false));
            box.addView(hc);
        } else {
            addBulkButtons(hc, g, rows);
            box.addView(hc);
            int shown = Math.min(groupShown, rows.size());
            for (int i = 0; i < shown; i++) {
                box.addView(rowCard(rows.get(i)));
            }
            if (shown < rows.size()) {
                TextView more = button("加载更多（已显示 " + shown + " / 共 " + rows.size() + " 行）", false);
                more.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        groupShown = Math.min(rows.size(), groupShown + PAGE);
                        renderGroup();
                    }
                });
                addFull(box, more, 4);
            }
        }
        addDecisionFooter();
    }

    private void addBulkButtons(LinearLayout parent, final int group, final List<ReconResult.RowResult> rows) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(bar, this, 0, 8, 0, 0);
        if (group == ReconRow.GROUP_MISSING) {
            final List<ReconResult.RowResult> list = rows;
            final long sum = sumExpense(list);
            addBarChip(bar, chip("全部补记（" + list.size() + " 笔）", false));
            bar.getChildAt(bar.getChildCount() - 1).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AlertDialog.Builder b = new AlertDialog.Builder(ReconcileActivity.this);
                    b.setTitle("把这组全部设为补记？");
                    b.setMessage("将把 " + list.size() + " 笔疑似漏记设为「补记」（新增支出约 " + ReconText.yuan(sum)
                            + "）。提交前还会再显示一次确认；提交时会复核账本，期间新出现的记录会回到待核对。");
                    b.setNegativeButton("取消", null);
                    b.setPositiveButton("设为补记", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            for (ReconResult.RowResult rr : list) {
                                decisions.put(rr.row.rowFp, ReconAction.Decision.of(ReconAction.ADD));
                            }
                            renderGroup();
                        }
                    });
                    b.show();
                }
            });
        } else if (group == ReconRow.GROUP_MATCHED) {
            final List<ReconResult.RowResult> enrichable = new ArrayList<ReconResult.RowResult>();
            for (ReconResult.RowResult rr : rows) {
                if (rr.enrichable && rr.ledger != null && !"IGNORE".equals(rr.handledAction)) enrichable.add(rr);
            }
            if (!enrichable.isEmpty()) {
                addBarChip(bar, chip("全部补全空白字段（" + enrichable.size() + " 笔）", false));
                bar.getChildAt(bar.getChildCount() - 1).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        AlertDialog.Builder b = new AlertDialog.Builder(ReconcileActivity.this);
                        b.setTitle("补全这组的空白字段？");
                        b.setMessage("将对 " + enrichable.size() + " 笔已匹配记录「仅补空白字段」：只补空白的商户/分类/备注/来源分类/交易单号，"
                                + "不覆盖已有分类、备注、金额和时间。提交时会复核，期间被改动的记录会回到待核对。");
                        b.setNegativeButton("取消", null);
                        b.setPositiveButton("设为补全", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                for (ReconResult.RowResult rr : enrichable) {
                                    decisions.put(rr.row.rowFp, ReconAction.Decision.enrich(rr.ledger.id));
                                }
                                renderGroup();
                            }
                        });
                        b.show();
                    }
                });
            }
        } else if (group == ReconRow.GROUP_DUP) {
            final List<ReconResult.RowResult> list = rows;
            addBarChip(bar, chip("全部忽略（" + list.size() + " 笔）", false));
            bar.getChildAt(bar.getChildCount() - 1).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AlertDialog.Builder b = new AlertDialog.Builder(ReconcileActivity.this);
                    b.setTitle("忽略这组疑似重复？");
                    b.setMessage("将把 " + list.size() + " 笔疑似重复标记为「忽略」：不新增、不删除账本；下次对账不再提示。"
                            + "如其中有真实独立交易，请不要批量忽略，改为逐行「保留为独立交易」。");
                    b.setNegativeButton("取消", null);
                    b.setPositiveButton("设为忽略", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            for (ReconResult.RowResult rr : list) {
                                decisions.put(rr.row.rowFp, ReconAction.Decision.of(ReconAction.IGNORE));
                            }
                            renderGroup();
                        }
                    });
                    b.show();
                }
            });
        }
        // 全部暂不处理（所有分组通用）
        addBarChip(bar, chip("全部暂不处理", false));
        bar.getChildAt(bar.getChildCount() - 1).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                for (ReconResult.RowResult rr : rows) decisions.remove(rr.row.rowFp);
                renderGroup();
            }
        });
        parent.addView(bar);
    }

    private void addBarChip(LinearLayout bar, TextView chip) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        bar.addView(chip, p);
    }

    private long sumExpense(List<ReconResult.RowResult> rows) {
        long s = 0;
        for (ReconResult.RowResult rr : rows) if (rr.row.txn.kind == 0) s += rr.row.txn.cents;
        return s;
    }

    private ReconResult.RowResult findRow(String rowFp) {
        return preview == null ? null : preview.resultFor(rowFp);
    }

    private ReconAction.Decision decisionOf(ReconResult.RowResult rr) {
        ReconAction.Decision d = decisions.get(rr.row.rowFp);
        return d == null ? ReconAction.Decision.of(ReconAction.SKIP) : d;
    }

    private String decisionText(ReconResult.RowResult rr) {
        ReconAction.Decision d = decisionOf(rr);
        if (d.action == ReconAction.SKIP) return "暂不处理";
        if (d.action == ReconAction.LINK || d.action == ReconAction.ENRICH) {
            return ReconText.actionLabel(d.action) + " → 账本 #" + d.targetId;
        }
        return ReconText.actionLabel(d.action);
    }

    private void setDecision(ReconResult.RowResult rr, ReconAction.Decision d) {
        if (d == null || d.action == ReconAction.SKIP) decisions.remove(rr.row.rowFp);
        else decisions.put(rr.row.rowFp, d);
    }

    private void onDecisionChanged() {
        if (groupFilter >= 0) renderGroup();
        else renderPreview();
    }

    private View rowCard(final ReconResult.RowResult rr) {
        LinearLayout c = card();
        c.setClickable(true);
        c.setFocusable(true);
        final ReconRow row = rr.row;
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView left = text("第 " + row.lineNo + " 行 · " + ReconText.groupLabel(rr.group), 12, groupColor(rr.group), true);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(left);
        head.addView(text(ReconText.signedAmount(row.txn.cents, row.txn.kind), 16,
                row.txn.kind == 1 ? Ui.INC : Ui.EXP, true));
        c.addView(head);

        String sub = ReconText.time(row.txn.ts) + " · " + safe(row.txn.merchant) + " · "
                + ReconText.channelLabel(rr.row.channel);
        if (row.txn.note != null && !row.txn.note.isEmpty()) sub += " · " + row.txn.note;
        c.addView(text(sub, 13, Ui.TEXT, false));
        c.addView(text("依据：" + rr.basis, 12, Ui.SUB, false));

        if (rr.ledger != null) {
            c.addView(text("账本 #" + rr.ledger.id + " · " + ReconText.time(rr.ledger.ts) + " · "
                    + safe(rr.ledger.merchant) + " · " + ReconText.signedAmount(rr.ledger.cents, rr.ledger.kind)
                    + " · " + ReconText.ledgerSourceNote(rr.ledger, rr.row.channel), 12, Ui.SUB, false));
        } else if (!rr.candidates.isEmpty()) {
            StringBuilder cb = new StringBuilder("候选 " + rr.candidates.size() + " 条：");
            for (int i = 0; i < rr.candidates.size() && i < 3; i++) {
                Txn t = rr.candidates.get(i);
                if (i > 0) cb.append("；");
                cb.append("#").append(t.id).append(" ").append(ReconText.time(t.ts)).append(" ")
                        .append(safe(t.merchant)).append(" ").append(ReconText.signedAmount(t.cents, t.kind));
            }
            if (rr.candidates.size() > 3) cb.append(" …");
            c.addView(text(cb.toString(), 12, Ui.SUB, false));
        }
        if (rr.enrichable) {
            c.addView(text("可补空白字段：" + join(rr.fillFields, "、"), 12, Ui.ACC, false));
        }

        TextView cur = text("当前：" + decisionText(rr), 13, Ui.ACC, true);
        Ui.pad(cur, this, 0, 6, 0, 0);
        c.addView(cur);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(chips, this, 0, 7, 0, 0);
        final ReconAction.Decision curD = decisionOf(rr);
        if (rr.group == ReconRow.GROUP_MATCHED && rr.enrichable && rr.ledger != null
                && !"IGNORE".equals(rr.handledAction)) {
            boolean on = curD.action == ReconAction.ENRICH;
            TextView ch = chip(on ? "✓ 补全空白字段" : "补全空白字段", on);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (curD.action == ReconAction.ENRICH) setDecision(rr, ReconAction.Decision.of(ReconAction.SKIP));
                    else setDecision(rr, ReconAction.Decision.enrich(rr.ledger.id));
                    onDecisionChanged();
                }
            });
            chips.addView(ch);
        } else if (rr.group == ReconRow.GROUP_MISSING) {
            boolean on = curD.action == ReconAction.ADD;
            TextView ch = chip(on ? "✓ 补记" : "补记", on);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (curD.action == ReconAction.ADD) setDecision(rr, ReconAction.Decision.of(ReconAction.SKIP));
                    else setDecision(rr, ReconAction.Decision.of(ReconAction.ADD));
                    onDecisionChanged();
                }
            });
            chips.addView(ch);
        }
        TextView more = text("查看两侧/调整动作 ›", 12, Ui.ACC, true);
        Ui.pad(more, this, 10, 7, 0, 7);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRowDialog(rr);
            }
        });
        chips.addView(more);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        c.addView(chips);

        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRowDialog(rr);
            }
        });
        return c;
    }

    private String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (s == null || s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    // =====================================================================
    // 逐行详情 + 六种动作
    // =====================================================================

    private int[] availableActions(ReconResult.RowResult rr) {
        if (rr.group == ReconRow.GROUP_MATCHED) {
            if (rr.handled) {
                if ("IGNORE".equals(rr.handledAction)) {
                    return new int[]{ReconAction.SKIP, ReconAction.KEEP, ReconAction.LINK, ReconAction.ENRICH};
                }
                if (rr.enrichable) return new int[]{ReconAction.SKIP, ReconAction.ENRICH};
                return new int[]{ReconAction.SKIP};
            }
            if (rr.enrichable) return new int[]{ReconAction.SKIP, ReconAction.ENRICH, ReconAction.KEEP};
            return new int[]{ReconAction.SKIP, ReconAction.KEEP};
        }
        if (rr.group == ReconRow.GROUP_MISSING) {
            return new int[]{ReconAction.SKIP, ReconAction.ADD, ReconAction.LINK, ReconAction.ENRICH, ReconAction.IGNORE};
        }
        if (rr.group == ReconRow.GROUP_DUP) {
            return new int[]{ReconAction.SKIP, ReconAction.KEEP, ReconAction.LINK, ReconAction.ENRICH, ReconAction.IGNORE};
        }
        return new int[]{ReconAction.SKIP, ReconAction.ADD, ReconAction.LINK, ReconAction.ENRICH, ReconAction.IGNORE};
    }

    private String actionHint(int action, ReconResult.RowResult rr) {
        switch (action) {
            case ReconAction.ADD:
                return "补记：按文件行新增一笔账本记录（疑似漏记/待核对时）";
            case ReconAction.KEEP:
                return "保留为独立交易：即便看起来像重复也另记一笔；原账本记录保留不删";
            case ReconAction.LINK:
                return "关联已有记录：把文件行关联到选中的账本记录，不改账本内容";
            case ReconAction.ENRICH:
                return "仅补空白字段：把选中的账本记录空白的商户/分类/备注/来源分类/交易单号补上，不覆盖已有内容";
            case ReconAction.IGNORE:
                return "忽略：不写账，记住决定，下次对账不再提示";
            default:
                return "暂不处理：不写账、不记决定，下次对账仍会列出";
        }
    }

    private void showRowDialog(final ReconResult.RowResult rr) {
        final ReconResult.RowResult pr = rr;
        final ReconRow row = rr.row;
        final long[] picked = {rr.ledger != null ? rr.ledger.id : 0L};
        final AlertDialog[] holder = new AlertDialog[1];

        ScrollView sv = new ScrollView(this);
        final LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(18), dp(14), dp(18), dp(8));
        sv.addView(v);

        v.addView(sectionTitle("文件行 · 第 " + row.lineNo + " 行 · " + ReconText.groupLabel(rr.group)));
        v.addView(kv("时间", ReconText.time(row.txn.ts)));
        v.addView(kv("商户", safe(row.txn.merchant)));
        v.addView(kv("方向金额", (row.txn.kind == 1 ? "收入 " : "支出 ") + ReconText.signedAmount(row.txn.cents, row.txn.kind)));
        v.addView(kv("来源", ReconText.channelLabel(row.channel) + (row.txn.srcCat != null && !row.txn.srcCat.isEmpty()
                ? " · " + row.txn.srcCat : "")));
        v.addView(kv("分类", safe(row.txn.category)));
        if (row.txn.note != null && !row.txn.note.isEmpty()) v.addView(kv("商品/备注", row.txn.note));
        if (row.txn.tradeNo != null && !row.txn.tradeNo.isEmpty()) v.addView(kv("交易单号", row.txn.tradeNo));
        if (row.reasonLabel() != null && !row.reasonLabel().isEmpty()) {
            v.addView(kv("原因", row.reasonLabel() + "：" + row.reasonExplain()));
        }
        TextView basis = text("匹配依据：" + rr.basis, 12, Ui.SUB, false);
        Ui.pad(basis, this, 0, 6, 0, 2);
        v.addView(basis);
        if (rr.handled) {
            v.addView(text("此前已处理：" + ReconText.actionLabel(handledActionCode(rr.handledAction)), 12, Ui.ACC, true));
        }

        // ---- 账本侧 ----
        if (rr.ledger != null) {
            v.addView(sectionTitle("账本侧（已匹配）"));
            v.addView(ledgerLine(rr.ledger, rr.row.channel));
            if (rr.enrichable) {
                v.addView(text("可补空白字段：" + join(rr.fillFields, "、") + "（只补空，不覆盖已有内容）", 12, Ui.ACC, false));
            } else {
                v.addView(text("没有可补的空白字段（已有商户/分类/备注/金额不会被覆盖）", 12, Ui.SUB, false));
            }
        }

        // ---- 候选 / 账本记录选择 ----
        final List<Long> ids = new ArrayList<Long>();
        final List<TextView> views = new ArrayList<TextView>();
        final TextView pickedLabel = text("", 12, Ui.ACC, true);
        Ui.pad(pickedLabel, this, 0, 6, 0, 2);

        final Runnable applyPicked = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < views.size(); i++) {
                    boolean sel = picked[0] > 0 && ids.get(i).longValue() == picked[0];
                    TextView tv = views.get(i);
                    tv.setBackground(sel ? Ui.stroke(ReconcileActivity.this, Ui.SELECTED, Ui.PRIMARY, 12)
                            : Ui.stroke(ReconcileActivity.this, Ui.CARD2, Ui.LINE, 12));
                    tv.setTextColor(sel ? Ui.TEXT : Ui.SUB);
                }
                if (picked[0] > 0) {
                    Txn t = preview == null ? null : preview.findLedger(picked[0]);
                    if (t != null) {
                        pickedLabel.setText("已选账本记录：#" + t.id + " · " + ReconText.time(t.ts) + " · "
                                + safe(t.merchant) + " · " + ReconText.signedAmount(t.cents, t.kind)
                                + " · " + ReconText.ledgerSourceNote(t, row.channel));
                    } else {
                        pickedLabel.setText("已选账本记录：#" + picked[0]);
                    }
                } else {
                    pickedLabel.setText("尚未选择账本记录（「关联已有/仅补空白」前请先选择）");
                }
            }
        };

        if (rr.ledger == null && !rr.candidates.isEmpty()) {
            v.addView(sectionTitle("候选账本记录（" + rr.candidates.size() + " 条）"));
            v.addView(note("候选只是时间/金额相近或同单号，证据不足不自动落账；请选一条后再点「关联已有记录」或「仅补空白字段」，也可以改为补记新记录。"));
            for (final Txn t : rr.candidates) {
                final long id = t.id;
                TextView line = pickLine(t, row.channel);
                line.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        picked[0] = id;
                        applyPicked.run();
                    }
                });
                ids.add(Long.valueOf(id));
                views.add(line);
                addFull(v, line, 5);
            }
        }
        if (rr.ledger == null) {
            LinearLayout pickRow = new LinearLayout(this);
            pickRow.setOrientation(LinearLayout.HORIZONTAL);
            Ui.pad(pickRow, this, 0, 8, 0, 0);
            TextView pickBtn = chip("从账本记录中选择…", false);
            pickBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    showPicker(picked, applyPicked, rr);
                }
            });
            pickRow.addView(pickBtn);
            v.addView(pickRow);
            v.addView(pickedLabel);
            applyPicked.run();
        }

        // ---- 动作 ----
        v.addView(sectionTitle("处理方式"));
        int[] actions = availableActions(rr);
        final ReconAction.Decision cur = decisionOf(rr);
        for (final int act : actions) {
            boolean on = cur.action == act && (act != ReconAction.LINK && act != ReconAction.ENRICH
                    || cur.targetId == picked[0] || cur.targetId == 0);
            TextView btn = chip(ReconText.actionLabel(act), on);
            btn.setGravity(Gravity.CENTER);
            btn.setLayoutParams(lpTop(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    if (act == ReconAction.LINK || act == ReconAction.ENRICH) {
                        long target = picked[0];
                        if (target <= 0) {
                            toast("请先在上方选择一条账本记录");
                            return;
                        }
                        setDecision(pr, new ReconAction.Decision(act, target));
                    } else {
                        setDecision(pr, ReconAction.Decision.of(act));
                    }
                    if (holder[0] != null) holder[0].dismiss();
                    onDecisionChanged();
                }
            });
            addFull(v, btn, 0);
            v.addView(note(actionHint(act, rr)));
        }
        if (rr.group == ReconRow.GROUP_MATCHED && cur.action == ReconAction.KEEP) {
            v.addView(note("已选「保留为独立交易」：提交时会另记一笔，原账本记录保留；仅当自动匹配有误、确实想保留两笔时使用。"));
        }

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(sv);
        b.setNegativeButton("取消", null);
        holder[0] = b.create();
        try {
            holder[0].show();
        } catch (Throwable ignored) {
        }
    }

    private int handledActionCode(String key) {
        if ("ADD".equals(key)) return ReconAction.ADD;
        if ("KEEP".equals(key)) return ReconAction.KEEP;
        if ("LINK".equals(key)) return ReconAction.LINK;
        if ("ENRICH".equals(key)) return ReconAction.ENRICH;
        if ("IGNORE".equals(key)) return ReconAction.IGNORE;
        return ReconAction.SKIP;
    }

    private View ledgerLine(Txn t, String fileChannel) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        Ui.pad(v, this, 10, 8, 10, 8);
        v.setBackground(Ui.round(this, Ui.CARD2, 12));
        v.addView(text("#" + t.id + " · " + ReconText.time(t.ts) + " · " + safe(t.merchant) + " · "
                + ReconText.signedAmount(t.cents, t.kind), 13, Ui.TEXT, true));
        String s = "来源：" + ReconText.ledgerSourceNote(t, fileChannel) + " · 分类：" + safe(t.category);
        if (t.note != null && !t.note.isEmpty()) s += " · 备注：" + t.note;
        if (t.tradeNo != null && !t.tradeNo.isEmpty()) s += " · 单号：" + t.tradeNo;
        v.addView(text(s, 12, Ui.SUB, false));
        return v;
    }

    private TextView pickLine(Txn t, String fileChannel) {
        TextView tv = text("#" + t.id + " · " + ReconText.time(t.ts) + " · " + safe(t.merchant) + " · "
                + ReconText.signedAmount(t.cents, t.kind) + " · " + ReconText.ledgerSourceNote(t, fileChannel),
                12, Ui.SUB, false);
        tv.setBackground(Ui.stroke(this, Ui.CARD2, Ui.LINE, 12));
        Ui.pad(tv, this, 10, 9, 10, 9);
        tv.setClickable(true);
        return tv;
    }

    /** 从全部账本快照里选一条记录（用于没有候选的疑似漏记/疑似重复/待核对）。 */
    private void showPicker(final long[] picked, final Runnable applyPicked, final ReconResult.RowResult rr) {
        if (preview == null) return;
        List<Txn> all = new ArrayList<Txn>(preview.ledgerSnapshot);
        Collections.sort(all, new Comparator<Txn>() {
            @Override
            public int compare(Txn a, Txn b) {
                if (a.ts != b.ts) return a.ts < b.ts ? 1 : -1;
                return a.id < b.id ? 1 : (a.id == b.id ? 0 : -1);
            }
        });
        ScrollView sv = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(18), dp(12), dp(18), dp(8));
        sv.addView(v);
        v.addView(note("按时间倒序显示最近 " + Math.min(all.size(), LEDGER_PICK_LIMIT) + " / 共 " + all.size()
                + " 笔账本记录。每行账本记录最多分配给一条文件交易；已匹配/已关联给其他行的记录在提交时会被拒绝。"));
        final AlertDialog[] dlg = new AlertDialog[1];
        int n = Math.min(all.size(), LEDGER_PICK_LIMIT);
        for (int i = 0; i < n; i++) {
            final Txn t = all.get(i);
            final long id = t.id;
            TextView line = pickLine(t, rr.row.channel);
            line.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    picked[0] = id;
                    applyPicked.run();
                    if (dlg[0] != null) dlg[0].dismiss();
                }
            });
            addFull(v, line, 5);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("选择要关联的账本记录");
        b.setView(sv);
        b.setNegativeButton("取消", null);
        dlg[0] = b.create();
        dlg[0].show();
    }

    private void showLedgerOnlyDialog() {
        if (preview == null) return;
        ScrollView sv = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(18), dp(12), dp(18), dp(8));
        sv.addView(v);
        v.addView(note(preview.ledgerOnlyNote));
        int shown = 0;
        for (Txn t : preview.ledgerOnly) {
            if (shown >= 120) break;
            shown++;
            v.addView(ledgerLine(t, preview.file.channel));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(5);
            v.getChildAt(v.getChildCount() - 1).setLayoutParams(p);
        }
        if (preview.ledgerOnly.size() > shown) {
            v.addView(note("另有 " + (preview.ledgerOnly.size() - shown) + " 笔未展开。"));
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("账本独有项（" + preview.ledgerOnly.size() + " 笔）");
        b.setView(sv);
        b.setPositiveButton("知道了", null);
        b.show();
    }
}
