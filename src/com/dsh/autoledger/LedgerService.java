package com.dsh.autoledger;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

/**
 * 监听系统通知，把微信支付 / 支付宝 / 银行等支付通知解析成账目（只在本机，不联网）。
 *
 * v4 要点：
 *  - A01/A02：sConnected + sState 真实反映生命周期；外部通知先记录回调时间再过滤；
 *    普通通知不覆盖支付候选结果；诊断脱敏（最多 100 条），不再写通知原文 rawlog。
 *  - A03：断连后（有授权且系统支持）requestRebind，2/10/30 秒最多 3 次，以 onListenerConnected
 *    确认；重连后只对可信断线窗口内、仍可见、来源与时间可靠的支付候选做一次补查；
 *    沿用原通知时间与统一去重；不会自动重开无障碍。
 *  - A05/A06：统一走 Db.applyAuto(AutoDedup.Event, Txn, fp)，不吞真实同额消费；
 *    只有事务成功后更新“最近自动新增”和预算提醒。
 */
public class LedgerService extends NotificationListenerService {

    public static final String ACTION_REFRESH = "com.dsh.autoledger.refresh";
    public static final String PREF = "app";
    public static final String K_LAST_TS = "last_capture_ts";
    public static final String K_DEDUP = "dedup_cross_app";
    public static final String K_BIND_DONE = "first_bind_done";

    // 断连重连策略（2s / +10s / +30s，最多 3 次）在纯 Java 的 RebindPolicy 中定义并单测。

    /** 服务是否已连上（兼容旧字段）；sState 提供 待确认/已连接/未连接 三态。 */
    public static volatile boolean sConnected = false;
    public static volatile int sState = AutoStatus.STATE_UNKNOWN;

    /** 首次绑定的时间窗：通知 postTime 早于它就跳过（0 = 不做限制） */
    private long skipBefore = 0;

    private Db db;
    private SharedPreferences prefs;
    private Handler handler;

    // 断连/重连 episode（都在主线程回调里读写）
    private long disconnectAt = 0;          // 本次进程内可信断线起点；无可靠起点则不补查
    private int rebindAttempts = 0;
    private int rebindGeneration = 0;
    private boolean rebindScheduled = false;
    private String rebindCorr = "";
    private boolean everConnected = false;

    @Override
    public void onCreate() {
        super.onCreate();
        db = Db.get(this);
        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        // 进程/服务重建：不沿用历史“已连接”，等生命周期回调确认。
        sConnected = false;
        sState = AutoStatus.STATE_UNKNOWN;
    }

    @Override
    public void onListenerConnected() {
        long now = System.currentTimeMillis();
        boolean firstBind = !prefs.getBoolean(K_BIND_DONE, false);
        boolean hadTrustedWindow = disconnectAt > 0;
        long windowStart = disconnectAt;
        int attempts = rebindAttempts;
        String corr = rebindCorr.isEmpty() ? Diag.newCorr() : rebindCorr;

        cancelRebind();
        sConnected = true;
        sState = AutoStatus.STATE_CONNECTED;
        everConnected = true;

        if (firstBind) {
            // 首次授权：只认授权之后新到的通知（postTime >= 绑定时刻），
            // 不把通知栏里的旧消息（即使几秒前刚发布）回灌成账。
            prefs.edit().putBoolean(K_BIND_DONE, true).apply();
            skipBefore = now;
            disconnectAt = 0;
            rebindAttempts = 0;
            Notify.recordConnChange(this, "通知已连接", now);
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_CONNECTED, 0, corr);
        } else {
            disconnectAt = 0;
            rebindAttempts = 0;
            Notify.recordConnChange(this, "通知已连接", now);
            if (attempts > 0) {
                db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_SUCCESS, attempts, corr);
            } else {
                db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_CONNECTED, 0, corr);
            }
        }

        // A08：其他合法回调也是核对无障碍状态的机会（不自动开启权限）。
        try {
            Notify.onA11yOpportunity(this, "listener-connected");
        } catch (Throwable ignored) {
        }

        if (firstBind) {
            // 首次授权不自动回灌（即使通知栏有旧支付通知）。
            rebindCorr = "";
            return;
        }
        if (hadTrustedWindow) {
            // 可信断线窗口只使用一次：重复 onListenerConnected 不重复补查。
            backfill(windowStart, now);
        } else {
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_SKIPPED_NO_WINDOW, 0, Diag.newCorr());
        }
        rebindCorr = "";
    }

    @Override
    public void onListenerDisconnected() {
        long now = System.currentTimeMillis();
        boolean wasConnected = sState == AutoStatus.STATE_CONNECTED;
        boolean newEpisode = sState != AutoStatus.STATE_DISCONNECTED || disconnectAt == 0;
        sConnected = false;
        sState = AutoStatus.STATE_DISCONNECTED;
        if (newEpisode) {
            disconnectAt = now;
            rebindGeneration++;
            rebindAttempts = 0;
            rebindScheduled = false;
            rebindCorr = Diag.newCorr();
            Notify.recordConnChange(this, "通知断开", now);
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_DISCONNECTED, 0, rebindCorr);
            // 每次断连最多 3 次重连请求；先等 2 秒。
            if (Notify.listenerEnabled(this)) {
                scheduleRebind(RebindPolicy.delayBeforeAttempt(1), rebindGeneration);
            } else {
                db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_SKIPPED_UNAUTHORIZED, 0, rebindCorr);
            }
        } else if (!rebindScheduled && !RebindPolicy.exhausted(rebindAttempts)
                && Notify.listenerEnabled(this)) {
            // 重复断连回调不重置次数，但若当前没有待执行任务，补排一次。
            scheduleRebind(RebindPolicy.delayBeforeAttempt(rebindAttempts + 1), rebindGeneration);
        }
        // 其他合法回调（A08 机会）：不自动重开无障碍。
        try {
            Notify.onA11yOpportunity(this, "listener-disconnected");
        } catch (Throwable ignored) {
        }
        AutoStatusPage.notifyChanged();
    }

    private void scheduleRebind(long delayMs, final int gen) {
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        rebindScheduled = true;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != rebindGeneration) return;
                rebindScheduled = false;
                attemptRebind(gen);
            }
        }, Math.max(0L, delayMs));
    }

    private void attemptRebind(int gen) {
        if (gen != rebindGeneration) return;
        if (sState == AutoStatus.STATE_CONNECTED) return;
        if (!Notify.listenerEnabled(this)) {
            // 撤权即停：不再请求，也不留残留重试。
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_SKIPPED_UNAUTHORIZED,
                    rebindAttempts, rebindCorr);
            rebindAttempts = RebindPolicy.MAX_ATTEMPTS;
            AutoStatusPage.notifyChanged();
            return;
        }
        if (!RebindPolicy.canRequest(true, rebindAttempts, sState == AutoStatus.STATE_CONNECTED)) return;
        rebindAttempts++;
        db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_REQUEST, rebindAttempts, rebindCorr);
        try {
            requestRebind(new ComponentName(this, LedgerService.class));
        } catch (Throwable t) {
            // 系统不支持/不允许 requestRebind：不能死循环，记录原因后停止。
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_UNSUPPORTED,
                    rebindAttempts, rebindCorr);
            rebindAttempts = RebindPolicy.MAX_ATTEMPTS;
            AutoStatusPage.notifyChanged();
            return;
        }
        if (gen != rebindGeneration || sState == AutoStatus.STATE_CONNECTED) return;
        if (rebindAttempts < RebindPolicy.MAX_ATTEMPTS) {
            long next = RebindPolicy.delayBeforeAttempt(rebindAttempts + 1);
            if (next > 0) scheduleRebind(next, gen);
        } else {
            // 3 次请求已用完；仍以 onListenerConnected 为成功确认（若随后到达会记 REBIND_SUCCESS）。
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.REBIND_EXHAUSTED,
                    rebindAttempts, rebindCorr);
        }
        AutoStatusPage.notifyChanged();
    }

    private void cancelRebind() {
        rebindGeneration++;
        rebindScheduled = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
    }

    @Override
    public void onDestroy() {
        cancelRebind();
        if (sState == AutoStatus.STATE_CONNECTED) {
            Notify.recordConnChange(this, "通知断开", System.currentTimeMillis());
            db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_DISCONNECTED, 0, Diag.newCorr());
        }
        sConnected = false;
        sState = AutoStatus.STATE_DISCONNECTED;
        AutoStatusPage.notifyChanged();
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        boolean external = false;
        try {
            if (sbn == null) return;
            String pkg = sbn.getPackageName();
            if (pkg == null || pkg.equals(getPackageName())) return;
            external = true;
            long now = System.currentTimeMillis();
            // A02：外部通知先更新时间，再过滤；普通通知不能覆盖最后支付候选结果。
            Notify.recordNotifyCallback(this, now);
            handle(sbn);
        } catch (Throwable t) {
            // 通知监听里绝不能抛出去，否则系统会解绑
            android.util.Log.e("AutoLedger", "handle failed");
        } finally {
            // A08：通知回调也是合法核对机会（内部节流；不会自动开启无障碍）。
            if (external) {
                try {
                    Notify.onA11yOpportunity(this, "notify-callback");
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String s(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    /** 取通知标题/正文（含展开文本）；extras 不可读返回 null。 */
    private static String[] extract(StatusBarNotification sbn) {
        if (sbn == null) return null;
        Notification n = sbn.getNotification();
        if (n == null) return null;
        Bundle ex = n.extras;
        if (ex == null) return null;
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
        return new String[]{title, body.toString()};
    }

    private static boolean paymentContext(StatusBarNotification sbn, String title) {
        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return false;
        if (n.extras != null && n.extras.containsKey(Notification.EXTRA_MESSAGES)) return false;
        boolean chat = Notification.CATEGORY_MESSAGE.equals(n.category);
        return PaymentSource.acceptsTitle(sbn.getPackageName(), title, chat);
    }

    /** 实时通知回调。 */
    private void handle(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        long ts = sbn.getPostTime();
        // 首次绑定：通知栏里的旧消息不补记
        if (skipBefore > 0 && ts < skipBefore) return;
        if (!PaymentSource.acceptsPackage(pkg)) return;

        String[] tb = extract(sbn);
        if (tb == null) return; // 不可读：实时不猜测、不落原文
        String title = tb[0];
        String body = tb[1];

        if (!paymentContext(sbn, title)) return;
        Rules.Result r = Rules.parse(pkg, title, body);
        if (r == null) {
            // 只有“像支付但未命中”的通知才更新最近处理结果；普通通知只更新回调时间。
            if (Rules.looksPaymentRelated(title, body)) {
                Notify.recordNotifyResult(this, Diag.RULE_MISS, System.currentTimeMillis());
                db.diag(Diag.CH_NOTIFY, Diag.appCategory(pkg), Diag.RULE_MISS, 0, Diag.newCorr());
            }
            return;
        }
        Notify.recordPayCandidate(this, ts);
        // 同一通知从回调到写入/补全/待确认/失败共用同一关联号，便于诊断对照。
        processCandidate(pkg, ts, r, Diag.CH_NOTIFY, Diag.APP_SELF, Diag.newCorr());
    }

    /**
     * 统一写入：AutoDedup 去重 + Db.applyAuto 事务。通知与补查复用同一实现。
     */
    private AutoDedup.WriteResult processCandidate(String pkg, long ts, Rules.Result r,
                                                   String channel, String appCat, String corr) {
        String merchant = r.merchant == null ? "" : r.merchant;
        String category = db.resolveCategory(merchant, r.category);
        AutoDedup.Event e = eventOf(pkg, ts, r, channel, category);
        Txn t = txnOf(e, channel);

        String fp = Rules.fingerprint(pkg, ts, r.cents, r.kind);
        String c = corr == null || corr.isEmpty() ? Diag.newCorr() : corr;
        // 同一关联号串起：支付候选 -> 写入结果（新增/补全/重复/待确认/失败）。
        db.diag(channel, e.appCat, Diag.CANDIDATE, 0, c);
        AutoDedup.WriteResult w = db.applyAuto(e, t, fp);
        if (w.matchCode() != null) db.diag(channel, e.appCat, w.matchCode(), 0, c);
        db.diag(channel, e.appCat, w.diagCode(), 0, c);
        Notify.recordNotifyResult(this, w.diagCode(), System.currentTimeMillis());

        if (w.added()) {
            prefs.edit().putLong(K_LAST_TS, ts).apply();
            // “最近自动新增”只在自动新增事务成功后更新（补全/重复/待确认/失败不更新）。
            Notify.recordAutoAdd(this, ts, channel);
            // 预算提醒只依据已提交结果；重复回调由预算状态机保证不重复提醒。
            Notify.checkBudget(this, db);
            Notify.confirmCapture(this, ts, r.cents, r.kind, merchant, category);
            broadcastRefresh();
        } else if (w.enriched() || w.pending()) {
            broadcastRefresh();
        }
        AutoStatusPage.notifyChanged();
        return w;
    }

    private AutoDedup.Event eventOf(String pkg, long ts, Rules.Result r, String channel, String category) {
        AutoDedup.Event e = new AutoDedup.Event();
        e.channel = channel;
        e.origin = AutoDedup.ORIGIN_NOTIFY;
        e.pkg = pkg;
        e.appCat = Diag.appCategory(pkg);
        // 原始事件身份：同一通知（原 postTime/金额/方向）重投、补查沿用同一身份。
        e.eventId = "n|" + pkg + "|" + ts + "|" + r.cents + "|" + r.kind;
        e.tradeNo = r.tradeNo == null ? "" : r.tradeNo;
        e.merchant = r.merchant == null ? "" : r.merchant;
        e.category = category;
        e.ts = ts;
        e.cents = r.cents;
        e.kind = r.kind;
        e.source = 0;
        // 旧“跨应用去重”开关：开启时，不同应用（微信↔银行）同额同向且商户兼容只作待确认候选，
        // 不静默合并/丢弃；关闭时不同应用同额记录各自保留为新账。
        e.crossAppDedup = prefs.getBoolean(K_DEDUP, true);
        return e;
    }

    private Txn txnOf(AutoDedup.Event e, String channel) {
        Txn t = new Txn();
        t.ts = e.ts;
        t.cents = e.cents;
        t.kind = e.kind;
        t.category = e.category;
        t.merchant = e.merchant;
        t.note = "";
        t.source = 0;
        t.raw = "auto:notify";           // 不保存通知正文原文
        t.origin = AutoDedup.ORIGIN_NOTIFY;
        t.appCat = e.appCat;
        t.tradeNo = e.tradeNo;
        return t;
    }

    /**
     * A03：补查时通知时间有歧义（例如旧通知被更新）的支付候选：不自动回灌，
     * 转为待确认交用户核对；同一事件不重复建待确认。
     */
    private void queueBackfillAmbiguous(String pkg, long ts, Rules.Result r, String corr) {
        try {
            String merchant = r.merchant == null ? "" : r.merchant;
            String category = db.resolveCategory(merchant, r.category);
            AutoDedup.Event e = eventOf(pkg, ts, r, Diag.CH_BACKFILL, category);
            Txn t = txnOf(e, Diag.CH_BACKFILL);
            String c = corr == null || corr.isEmpty() ? Diag.newCorr() : corr;
            db.diag(Diag.CH_BACKFILL, e.appCat, Diag.CANDIDATE, 0, c);
            AutoDedup.WriteResult w = db.pendingForReview(e, t, AutoDedup.R_BACKFILL_AMBIGUOUS);
            db.diag(Diag.CH_BACKFILL, e.appCat, w.diagCode(), 0, c);
            Notify.recordNotifyResult(this, w.diagCode(), System.currentTimeMillis());
            AutoStatusPage.notifyChanged();
        } catch (Throwable ignored) {
        }
    }

    private void broadcastRefresh() {
        try {
            Intent i = new Intent(ACTION_REFRESH);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /**
     * A03 重连后有限补查：只处理可信断线窗口 [windowStart, now] 内、仍可见、
     * 来源与交易时间可靠的支付候选；沿用原 postTime 与统一去重。
     * 已清除/从未发布/不可读的通知无法补回（只能记录原因）；旧通知时间有歧义则跳过。
     */
    private void backfill(long windowStart, long now) {
        String corr = Diag.newCorr();
        db.diag(Diag.CH_BACKFILL, Diag.APP_SELF, Diag.BACKFILL_START, 0, corr);
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (Throwable t) {
            // 补查失败要有可解释诊断，不伪造恢复成功。
            db.diag(Diag.CH_BACKFILL, Diag.APP_SELF, Diag.BACKFILL_FAILED, 0, corr);
            AutoStatusPage.notifyChanged();
            return;
        }
        if (active == null) {
            db.diag(Diag.CH_BACKFILL, Diag.APP_SELF, Diag.BACKFILL_FAILED, 0, corr);
            AutoStatusPage.notifyChanged();
            return;
        }
        int candidates = 0;
        for (StatusBarNotification sbn : active) {
            try {
                if (sbn == null) continue;
                String pkg = sbn.getPackageName();
                if (pkg == null || pkg.equals(getPackageName())) continue;
                if (!PaymentSource.acceptsPackage(pkg)) continue;
                long ts = sbn.getPostTime();
                // 更新旧通知的时间有歧义：postTime 非法/明显超前 -> 不自动回灌。
                if (ts <= 0 || ts > now + 5000L) {
                    db.diag(Diag.CH_BACKFILL, Diag.appCategory(pkg), Diag.BACKFILL_AMBIGUOUS_TIME, 0, corr);
                    continue;
                }
                // 仅可信断线窗口内；窗口外（断线前/重连后新到）不补。
                if (ts < windowStart || ts > now) continue;
                // 通知被更新过时，postTime 可能被刷新成新时间，而 when 仍是旧交易时间；
                // 两者跨度明显超过断线窗口 -> 无法确认是“断线期间新发布”，不自动回灌。
                Notification nn = sbn.getNotification();
                long when = nn == null ? 0 : nn.when;
                boolean ambiguousWhen = when > 0
                        && (when < windowStart - 60000L || when > now + 5000L);

                String[] tb = extract(sbn);
                if (tb == null) {
                    db.diag(Diag.CH_BACKFILL, Diag.appCategory(pkg), Diag.BACKFILL_UNREADABLE, 0, corr);
                    continue;
                }
                String title = tb[0];
                String body = tb[1];
                if (title.trim().isEmpty() && body.trim().isEmpty()) {
                    db.diag(Diag.CH_BACKFILL, Diag.appCategory(pkg), Diag.BACKFILL_UNREADABLE, 0, corr);
                    continue;
                }
                if (!paymentContext(sbn, title)) continue;
                Rules.Result r = Rules.parse(pkg, title, body);
                if (r == null) {
                    if (Rules.looksPaymentRelated(title, body)) {
                        db.diag(Diag.CH_BACKFILL, Diag.appCategory(pkg), Diag.RULE_MISS, 0, corr);
                    }
                    continue;
                }
                candidates++;
                if (ambiguousWhen) {
                    // 时间有歧义：不自动回灌；解析为支付候选后转待确认，交给用户核对。
                    db.diag(Diag.CH_BACKFILL, Diag.appCategory(pkg), Diag.BACKFILL_AMBIGUOUS_TIME, 0, corr);
                    Notify.recordPayCandidate(this, ts);
                    queueBackfillAmbiguous(pkg, ts, r, corr);
                    continue;
                }
                // 沿用原通知时间 ts；统一去重/写入；只新增一次。
                Notify.recordPayCandidate(this, ts);
                // 补查的 START/DONE 与各候选共用同一关联号，补查次数（retry）可追溯。
                processCandidate(pkg, ts, r, Diag.CH_BACKFILL, Diag.APP_SELF, corr);
            } catch (Throwable t) {
                android.util.Log.e("AutoLedger", "backfill item failed");
            }
        }
        if (candidates == 0) {
            db.diag(Diag.CH_BACKFILL, Diag.APP_SELF, Diag.BACKFILL_EMPTY, 0, corr);
        } else {
            // retry 字段记录本次补查处理的候选数量，便于追溯（T04/T05）。
            db.diag(Diag.CH_BACKFILL, Diag.APP_SELF, Diag.BACKFILL_DONE, candidates, corr);
        }
        AutoStatusPage.notifyChanged();
    }
}
