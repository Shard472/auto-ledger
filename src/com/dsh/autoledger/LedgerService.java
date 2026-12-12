package com.dsh.autoledger;

import android.app.Notification;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

/**
 * 监听系统通知，把微信支付 / 支付宝 / 银行的支付通知解析成账目。
 * 只读通知内容，不上传、不联网。
 */
public class LedgerService extends NotificationListenerService {

    public static final String ACTION_REFRESH = "com.dsh.autoledger.refresh";
    public static final String PREF = "app";
    public static final String K_LAST_TS = "last_capture_ts";
    public static final String K_DEDUP = "dedup_cross_app";

    /** 跨应用去重窗口：3 分钟内同金额视为同一笔（避免微信 + 银行重复记两笔） */
    private static final long DEDUP_WINDOW_MS = 180000L;

    /** 装好/重装后第一次绑定监听时，只认这几分钟内的通知；更早的通知栏旧消息一律忽略 */
    private static final long FIRST_BIND_WINDOW_MS = 300000L;   // 5 分钟
    public static final String K_BIND_DONE = "first_bind_done";

    /** 服务是否已连上（系统可能因省电把它停掉） */
    public static volatile boolean sConnected = false;

    /** 首次绑定的时间窗：通知 postTime 早于它就跳过（0 = 不做限制） */
    private long skipBefore = 0;

    private Db db;
    private SharedPreferences prefs;

    @Override
    public void onCreate() {
        super.onCreate();
        db = Db.get(this);
        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
    }

    @Override
    public void onListenerConnected() {
        sConnected = true;
        // 重装/首次授权时，系统会把通知栏里还在的旧通知再投一遍。
        // 只认最近 5 分钟内发出的通知，避免把几天前的旧消息补记成账。
        if (!prefs.getBoolean(K_BIND_DONE, false)) {
            prefs.edit().putBoolean(K_BIND_DONE, true).apply();
            skipBefore = System.currentTimeMillis() - FIRST_BIND_WINDOW_MS;
        }
    }

    @Override
    public void onListenerDisconnected() {
        sConnected = false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            handle(sbn);
        } catch (Throwable t) {
            // 通知监听里绝不能抛出去，否则系统会解绑
            android.util.Log.e("AutoLedger", "handle failed: " + t, t);
        }
    }

    private static String s(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private void handle(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        Bundle ex = n.extras;
        if (ex == null) return;

        String title = s(ex.getCharSequence(Notification.EXTRA_TITLE));
        String text = s(ex.getCharSequence(Notification.EXTRA_TEXT));
        CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence sub = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);
        CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);

        StringBuilder body = new StringBuilder(text);
        if (big != null && !TextUtils.equals(big, text)) {
            if (body.length() > 0) body.append('\n');
            body.append(big.toString());
        }
        if (lines != null) {
            for (CharSequence ln : lines) {
                if (ln == null) continue;
                if (body.length() > 0) body.append('\n');
                body.append(ln.toString());
            }
        }
        if (sub != null && sub.length() > 0) {
            if (body.length() > 0) body.append('\n');
            body.append(sub.toString());
        }

        long ts = sbn.getPostTime();

        // 首次绑定：通知栏里的旧消息不补记
        if (skipBefore > 0 && ts < skipBefore) {
            android.util.Log.d("AutoLedger", "skip stale notification ts=" + ts);
            return;
        }

        Rules.Result r = Rules.parse(pkg, title, body.toString());
        android.util.Log.d("AutoLedger", "posted pkg=" + pkg + " len=" + body.length());
        if (r == null) {
            // 只把"可能相关"的通知写进日志，方便校准规则，不污染存储
            if (looksRelevant(title, body.toString())) {
                db.logRaw(ts, pkg, title, body.toString(), false, "未命中规则");
            }
            return;
        }

        // 商户记忆优先于关键词表：你改过一次分类的商户，以后都按你的来
        r.category = db.resolveCategory(r.merchant, r.category);

        // 1) 跨应用去重（微信 + 银行可能对同一笔各推一条）
        //    但两笔同额同向、商户不同的消费是真实存在的，能不能判重要看商户：
        //    只有「有一方没有商户」或「商户相同」才当成同一笔。
        if (prefs.getBoolean(K_DEDUP, true)) {
            Txn near = db.findNearbyTxn(r.cents, r.kind, ts - DEDUP_WINDOW_MS, ts + DEDUP_WINDOW_MS);
            if (near != null) {
                String a = near.merchant == null ? "" : near.merchant;
                String b = r.merchant == null ? "" : r.merchant;
                boolean sameMerchant = a.isEmpty() || b.isEmpty() || a.equals(b);
                if (sameMerchant) {
                    db.logRaw(ts, pkg, title, body.toString(), true, "疑似重复，已跳过");
                    return;
                }
            }
        }

        // 2) 账单里已经导入过同一笔（导入后通知才到），不再重复记
        if (db.existsOtherSource(r.cents, r.kind, ts - DEDUP_WINDOW_MS, ts + DEDUP_WINDOW_MS, 2)) {
            db.logRaw(ts, pkg, title, body.toString(), true, "账单已导入同一笔，已跳过");
            return;
        }

        // 2) 同一 App 同一条通知重复投递
        String fp = Rules.fingerprint(pkg, ts, r.cents, r.kind);
        Txn t = new Txn();
        t.ts = ts;
        t.cents = r.cents;
        t.kind = r.kind;
        t.category = r.category;
        t.merchant = r.merchant;
        t.note = "";
        t.source = 0;
        t.raw = title + " | " + body;

        long id = db.insertAuto(t, fp, DEDUP_WINDOW_MS);
        if (id < 0) {
            db.logRaw(ts, pkg, title, body.toString(), true, "重复（同额同向已有记录），已跳过");
            return;
        }

        db.logRaw(ts, pkg, title, body.toString(), true, r.rule + " · " + r.category);
        prefs.edit().putLong(K_LAST_TS, ts).apply();

        Notify.checkBudget(this, db);
        // 给用户一个确认：这笔被记为哪个分类
        Notify.confirmCapture(this, ts, r.cents, r.kind, r.merchant, r.category);
        Intent i = new Intent(ACTION_REFRESH);
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    /** 粗筛：含金额符号、元、或支付类关键词的通知才值得记录。 */
    private static boolean looksRelevant(String title, String body) {
        String t = (title == null ? "" : title) + " " + (body == null ? "" : body);
        if (t.contains("\u00a5") || t.contains("\uffe5") || t.contains("元")) return true;
        String[] keys = {"支付", "收款", "消费", "账单", "到账", "扣款", "转账", "退款"};
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }
}
