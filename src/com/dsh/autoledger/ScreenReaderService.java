package com.dsh.autoledger;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 读屏补商户：只在微信/支付宝的「支付成功」页面上读文字，
 * 抓到收款方名称后，去补全通知刚才记下的那一笔（或直接新记一笔）。
 * 只在页面停留期间工作，离开页面不再读任何东西。
 */
public class ScreenReaderService extends AccessibilityService {

    public static final String WECHAT = "com.tencent.mm";
    public static final String ALIPAY = "com.eg.android.AlipayGphone";

    /**
     * 只读这些 App 的页面（必须与 accessibility_service_config.xml 的 packageNames 保持一致）。
     * 购物/外卖类 App 的「支付成功」页在自己的进程里，不读就抓不到。
     */
    private static final String[] WATCH = {
            WECHAT, ALIPAY,
            "com.taobao.taobao",          // 淘宝
            "com.tmall.wireless",         // 天猫
            "com.jingdong.app.mall",      // 京东
            "com.xunmeng.pinduoduo",      // 拼多多
            "com.taobao.idlefish",        // 闲鱼
            "com.sankuai.meituan",        // 美团
            "com.ss.android.ugc.aweme",   // 抖音
            "com.achievo.vipshop",        // 唯品会
            "com.suning.mobile.ebuy",     // 苏宁
            "com.taobao.trip"             // 飞猪
    };

    private static boolean watching(String pkg) {
        for (String p : WATCH) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    private static final long DEBOUNCE_MS = 2500L;      // 同一页面重复回调的间隔
    private static final long MATCH_WINDOW_MS = 180000L; // 找通知那笔的时间窗

    public static volatile boolean sConnected = false;

    private String lastSig = "";
    private long lastAt = 0;
    private Db db;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sConnected = true;
        db = Db.get(this);
        getSharedPreferences("app", MODE_PRIVATE).edit()
                .putBoolean("a11y_bound_once", true)
                .putBoolean("a11y_was_on", true)
                .apply();
        // 重新开启成功：把「被关闭」的提醒清掉，也允许下次再提醒
        Notify.a11yBack(this);
        android.util.Log.i("AutoLedger", "screen reader connected");
    }

    /** 系统「设置 → 无障碍」里本应用当前是否还勾着 */
    private boolean a11yStillEnabled() {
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

    @Override
    public boolean onUnbind(Intent intent) {
        sConnected = false;
        final Context ctx = getApplicationContext();
        // 记下被解绑的时间：设置页会显示，用来判断是系统/省电策略关的
        try {
            getSharedPreferences("app", MODE_PRIVATE).edit()
                    .putLong("a11y_unbind_ts", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
        android.util.Log.i("AutoLedger", "screen reader unbound");
        // 被关闭时立刻发横幅通知，别等用户下次打开 App 才发现。
        // 系统可能先改设置再回调、也可能反过来，所以先查一次，1 秒后再确认一次。
        try {
            if (!a11yStillEnabled()) {
                Notify.a11yOff(ctx);
            } else {
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (!a11yStillEnabled()) Notify.a11yOff(ctx);
                        } catch (Throwable ignored) {
                        }
                    }
                }, 1200L);
            }
        } catch (Throwable ignored) {
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            handle(event);
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "screen read failed: " + t, t);
        }
    }

    private void handle(AccessibilityEvent event) {
        if (event == null) return;
        String pkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        if (!watching(pkg)) return;
        if (db == null) db = Db.get(this);
        if (!getSharedPreferences("app", MODE_PRIVATE).getBoolean("screen_read", true)) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        List<String> texts = new ArrayList<String>();
        collect(root, texts, 0);
        String joined = join(texts);
        if (!looksLikePaid(joined)) return;

        ScreenParser.Hit hit = ScreenParser.parse(texts);
        if (hit == null || hit.cents <= 0) return;

        long now = System.currentTimeMillis();
        String sig = pkg + "|" + hit.cents + "|" + hit.merchant;
        if (sig.equals(lastSig) && now - lastAt < DEBOUNCE_MS) return;
        lastSig = sig;
        lastAt = now;

        apply(pkg, hit, now);
    }

    private void apply(String pkg, ScreenParser.Hit hit, long now) {
        String merchant = hit.merchant == null ? "" : hit.merchant;
        // 分类要看整页文字：商户名可能只是「××管理有限公司」，食堂/餐饮这些词在页面正文里
        String category = db.resolveCategory(merchant,
                Rules.guessCategory(merchant, hit.page, 0));

        long matchId = db.findNearbyAny(hit.cents, 0,
                now - MATCH_WINDOW_MS, now + MATCH_WINDOW_MS);

        if (matchId > 0) {
            // 通知（或另一条读屏）已经记下这笔，用读屏结果补全，绝不重复插入
            db.enrich(matchId, merchant, category, "", "");
            db.logRaw(now, pkg, "读屏补全", brief(hit.page), true,
                    "screen: " + merchant + " / " + hit.cents);
        } else {
            Txn t = new Txn();
            t.ts = now;
            t.cents = hit.cents;
            t.kind = 0;
            t.category = category;
            t.merchant = merchant;
            t.source = 0;
            t.raw = "screen: " + brief(hit.page);
            long id = db.insertScreen(t, "screen|" + now + "|" + hit.cents, MATCH_WINDOW_MS);
            if (id > 0) {
                db.logRaw(now, pkg, "读屏记账", brief(hit.page), true,
                        "screen: " + merchant + " / " + hit.cents);
                Notify.confirmCapture(this, now, hit.cents, 0, merchant, category);
                Notify.checkBudget(this, db);
            } else {
                db.logRaw(now, pkg, "读屏记账", brief(hit.page), true, "疑似重复，已跳过");
            }
        }

        Intent i = new Intent(LedgerService.ACTION_REFRESH);
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    private void collect(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 30 || out.size() > 400) return;
        CharSequence t = node.getText();
        if (t != null && t.length() > 0) out.add(t.toString());
        CharSequence d = node.getContentDescription();
        if (d != null && d.length() > 0 && (t == null || !d.toString().equals(t.toString()))) {
            out.add(d.toString());
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            collect(node.getChild(i), out, depth + 1);
        }
    }

    private static String join(List<String> texts) {
        StringBuilder sb = new StringBuilder();
        for (String t : texts) {
            if (t == null || t.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t.trim());
        }
        return sb.toString();
    }

    private static String brief(String page) {
        String s = page.replace('\n', '|');
        return s.length() > 320 ? s.substring(0, 320) : s;
    }

    private static boolean looksLikePaid(String s) {
        String[] k = {"支付成功", "付款成功", "支付完成", "付款完成", "交易成功"};
        for (String w : k) {
            if (s.contains(w)) return true;
        }
        return false;
    }
}
