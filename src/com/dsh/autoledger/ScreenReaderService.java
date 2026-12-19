package com.dsh.autoledger;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 读屏识别支付成功结果页（A04/A05/A02）。只在目标应用的支付结果页工作：
 *  - 已确认的支付成功结果页、金额节点未加载：首次识别后 250 / 600 / 1200ms 有限重读，最多 3 次；
 *  - 密码/安全键盘/验证码/待支付/失败/取消/旧订单详情/空窗口/其他应用：不启动重试、不自动入账；
 *  - 跳过 isPassword()/isEditable() 敏感输入节点；不缓存页面原文、不截屏、不录屏；
 *  - 结果走 AutoDedup + Db.applyAuto 统一去重/待确认；补全不刷新新增时间；
 *  - 与通知共用同一套事件身份/交易号/跨通道规则。
 */
public class ScreenReaderService extends AccessibilityService {

    public static final String WECHAT = "com.tencent.mm";
    public static final String ALIPAY = "com.eg.android.AlipayGphone";

    /** 只读这些 App 的页面（必须与 accessibility_service_config.xml 的 packageNames 保持一致）。 */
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
        if (pkg == null) return false;
        for (String p : WATCH) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /** 当前结果页新窗口事件的最短间隔：低于它视为同页事件风暴（不重置任务）。 */
    private static final long NEW_PAGE_MIN_GAP_MS = 200L;

    public static volatile boolean sConnected = false;
    public static volatile int sState = AutoStatus.STATE_UNKNOWN;

    private Db db;
    private SharedPreferences prefs;
    private Handler handler;
    private int retryGen = 0;

    private final RetryPolicy.Session retry = new RetryPolicy.Session();
    /** 当前结果页会话（用于事件身份与防重复处理；只存会话标识与商户，不存页面原文）。 */
    private String sessionKey = "";
    private long sessionStart = 0;
    /** 同一结果页会话的关联号：识别/重试/写入/待确认/耗尽共用，便于诊断对照。 */
    private String sessionCorr = "";
    private String sessionPkg = "";
    private int sessionWindow = -1;
    private String sessionMerchant = "";
    private String sessionDoneSig = "";
    private String sessionOrder = "";
    private boolean sessionRetryClosed = false;
    private String diagAmountKey = "";
    private String lastInsufficientKey = "";

    @Override
    public void onCreate() {
        super.onCreate();
        db = Db.get(this);
        prefs = getSharedPreferences(AutoStatus.PREF, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        sConnected = false;
        sState = AutoStatus.STATE_UNKNOWN;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sConnected = true;
        sState = AutoStatus.STATE_CONNECTED;
        db = Db.get(this);
        prefs = getSharedPreferences(AutoStatus.PREF, MODE_PRIVATE);
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        long now = System.currentTimeMillis();
        prefs.edit().putBoolean("a11y_bound_once", true).apply();
        Notify.recordConnChange(this, "读屏已连接", now);
        db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_CONNECTED, 0, Diag.newCorr());
        // A08：服务重新连上说明无障碍已恢复；撤销旧提醒并复位（不自动开关权限）。
        Notify.onA11yServiceConnected(this);
        AutoStatusPage.notifyChanged();
        android.util.Log.i("AutoLedger", "screen reader connected");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sConnected = false;
        sState = AutoStatus.STATE_DISCONNECTED;
        long now = System.currentTimeMillis();
        cancelRetry("SERVICE_DISCONNECTED", now, true);
        Notify.recordConnChange(this, "读屏断开", now);
        db.diag(Diag.CH_SERVICE, Diag.APP_SELF, Diag.SERVICE_DISCONNECTED, 0, Diag.newCorr());
        // A08：不立刻断言“被关闭”；有限复核 + 其他合法回调 + 下次执行机会再核对。
        try {
            Notify.onA11yUnbind(getApplicationContext());
        } catch (Throwable ignored) {
        }
        AutoStatusPage.notifyChanged();
        android.util.Log.i("AutoLedger", "screen reader unbound");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cancelRetry("SERVICE_DESTROYED", System.currentTimeMillis(), false);
        sConnected = false;
        if (sState == AutoStatus.STATE_CONNECTED) {
            sState = AutoStatus.STATE_DISCONNECTED;
            Notify.recordConnChange(this, "读屏断开", System.currentTimeMillis());
        }
        AutoStatusPage.notifyChanged();
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        // 系统打断反馈，不等于服务断开/无障碍关闭；不据此误报。
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            handle(event);
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "screen read failed");
        }
    }

    private boolean screenReadEnabled() {
        return prefs.getBoolean("screen_read", true);
    }

    private boolean isLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    private void handle(AccessibilityEvent event) {
        if (event == null) return;
        String pkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        long now = System.currentTimeMillis();

        // 其他应用的事件：取消进行中的结果页任务（不探测其他应用页面）。
        if (!watching(pkg)) {
            cancelRetry("LEFT_APP", now, true);
            return;
        }
        // A02：目标应用任意事件都更新时间；普通浏览不算失败。
        Notify.recordScreenTarget(this, now);

        if (!screenReadEnabled()) {
            cancelRetry("USER_CLOSED", now, true);
            clearSession();
            return;
        }

        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            root = null;
        }
        if (root == null) {
            // 窗口不可读：只有在结果页任务进行中/刚在结果页时才记诊断；普通浏览不记失败。
            if (retry.active || sessionStart > 0) {
                db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.WINDOW_UNREADABLE, 0, corr());
                if (retry.active) {
                    cancelRetry("WINDOW_UNREADABLE", now, false);
                    Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
                } else {
                    Notify.recordScreenResult(this, Diag.WINDOW_UNREADABLE, now);
                }
                clearSession();
            }
            return;
        }

        String rootPkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
        if (!rootPkg.isEmpty() && !watching(rootPkg)) {
            // 当前窗口已离开目标应用
            cancelRetry("LEFT_APP", now, true);
            clearSession();
            return;
        }

        List<String> texts = new ArrayList<String>();
        collect(root, texts, 0);
        long cents = 0;
        String merchant = "";
        ScreenParser.Hit hit = ScreenParser.analyze(texts);
        if (hit != null) {
            cents = hit.cents;
            merchant = hit.merchant == null ? "" : hit.merchant;
        }
        int pageKind = RetryPolicy.classify(texts);
        boolean windowState = event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        int windowId = event.getWindowId();
        if (windowId < 0 && root.getWindowId() >= 0) windowId = root.getWindowId();

        if (isLocked()) {
            cancelRetry("LOCKED", now, true);
            clearSession();
            return;
        }

        // 非成功结果页：不自动入账、不启动重试；取消已有任务；必要时记“成功页信号不足”。
        if (pageKind != RetryPolicy.PAGE_SUCCESS) {
            boolean hadTask = retry.active;
            if (hadTask || sessionStart > 0) {
                // 页面切换：任务取消；只记录原因，不猜测写账。
                RetryPolicy.Observation o = baseObservation(pkg, windowId, now, pageKind, 0, merchant);
                RetryPolicy.Result rr = RetryPolicy.observe(retry, o);
                if (rr.step == RetryPolicy.STEP_CANCELLED) {
                    db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.RETRY_CANCELLED,
                            rr.retries, corr());
                    Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
                }
                cancelRetryTicks();
            }
            clearSession();
            maybeLogInsufficientSignal(pkg, windowId, now, pageKind, windowState, hit, texts);
            return;
        }

        // 已确认的支付成功结果页：定位/建立当前页会话。
        boolean sameSession = sessionStart > 0
                && pkg.equals(sessionPkg)
                && (sessionWindow < 0 || windowId < 0 || sessionWindow == windowId)
                && !AutoDedup.merchantConflict(sessionMerchant, merchant);
        // A new reliable order in the same Android window is a new purchase.
        if (sameSession && hit != null && hit.tradeNo != null && !hit.tradeNo.isEmpty()
                && !sessionOrder.isEmpty() && !sessionOrder.equals(hit.tradeNo)) sameSession = false;
        boolean newPage = false;
        if (!sameSession) {
            newPage = sessionStart > 0;
        } else if (windowState && now - sessionStart >= NEW_PAGE_MIN_GAP_MS) {
            // 同一个目标应用又弹出一个新的成功结果页（例如连续两笔）：按新页处理，旧任务取消。
            // 但若窗口状态事件重复上报、页面内容与已处理结果完全一致，则仍视为同一页，避免重复入账。
            String curSig = sessionStart + "|" + cents + "|" + (hit == null ? 0 : hit.kind) + "|"
                    + AutoDedup.normMerchant(merchant) + "|"
                    + (hit == null || hit.tradeNo == null ? "" : hit.tradeNo);
            boolean sameDoneContent = !sessionDoneSig.isEmpty() && sessionDoneSig.equals(curSig);
            if (!sameDoneContent) newPage = true;
        }
        if (newPage && retry.active) {
            cancelRetry("PAGE_SWITCH", now, true);
            clearSession();
            sameSession = false;
        }
        if (!sameSession) {
            clearSession();
            sessionKey = pkg + "|" + windowId + "|" + now;
            sessionStart = now;
            sessionCorr = Diag.newCorr();
            sessionPkg = pkg;
            sessionWindow = windowId;
            sessionMerchant = merchant;
            sessionDoneSig = "";
            sessionRetryClosed = false;
            diagAmountKey = "";
            Notify.recordScreenSuccess(this, now);
            // 同一关联号串起：确认成功页 -> 金额未识别/重试/新增/补全/重复/待确认/失败。
            db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.SUCCESS_PAGE, 0, sessionCorr);
        } else if (sessionMerchant.isEmpty() && !merchant.isEmpty()) {
            sessionMerchant = merchant;
        }

        // 同一结果页已耗尽/取消过：事件风暴不重新开任务；出现金额或换页才继续。
        if (sameSession && sessionRetryClosed && cents <= 0) {
            return;
        }

        RetryPolicy.Observation o = baseObservation(pkg, windowId, now, pageKind, cents, merchant);
        o.pageKey = sessionKey;
        o.newPage = false; // 新页在调用前已取消旧任务并清空会话
        RetryPolicy.Result rr = RetryPolicy.observe(retry, o);

        if (rr.step == RetryPolicy.STEP_STARTED) {
            // 已确认成功页但金额未加载：记录原因；“最近读屏结果”= 金额未识别。
            if (!sessionKey.equals(diagAmountKey)) {
                diagAmountKey = sessionKey;
                db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.AMOUNT_UNRECOGNIZED, 0, corr());
                Notify.recordScreenResult(this, Diag.AMOUNT_UNRECOGNIZED, now);
            }
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_SCHEDULED, 0, corr());
            scheduleRetryTicks(rr.pageStartTs);
            return;
        }
        if (rr.step == RetryPolicy.STEP_RETRY_DUE) {
            // 事件恰好落在重试时刻：当前读取就是这次重读；次数已计入，等待下一次。
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_ATTEMPT, rr.retries, corr());
            return;
        }
        if (rr.step == RetryPolicy.STEP_WAIT) {
            return;
        }
        if (rr.step == RetryPolicy.STEP_SUCCESS) {
            cancelRetryTicks();
            processSuccessPage(pkg, hit, rr.pageStartTs, retry.retries > 0, now);
            return;
        }
        if (rr.step == RetryPolicy.STEP_EXHAUSTED) {
            sessionRetryClosed = true;
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_EXHAUSTED,
                    rr.retries, corr());
            Notify.recordScreenResult(this, Diag.RETRY_EXHAUSTED, now);
            cancelRetryTicks();
            return;
        }
        if (rr.step == RetryPolicy.STEP_CANCELLED) {
            sessionRetryClosed = true;
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_CANCELLED,
                    rr.retries, corr());
            Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
            cancelRetryTicks();
            clearSession();
            return;
        }
        // STEP_NONE：没有活动任务（例如金额已加载，或同页冷却中）。
        if (rr.step == RetryPolicy.STEP_NONE) {
            if (cents > 0) {
                processSuccessPage(pkg, hit, sessionStart, false, now);
            } else if (!sessionKey.equals(diagAmountKey)) {
                // 同页冷却/耗尽后不再重复记；新页才会记一次。
                diagAmountKey = sessionKey;
                db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.AMOUNT_UNRECOGNIZED, 0, corr());
                Notify.recordScreenResult(this, Diag.AMOUNT_UNRECOGNIZED, now);
            }
        }
    }

    private RetryPolicy.Observation baseObservation(String pkg, int windowId, long now,
                                                    int pageKind, long cents, String merchant) {
        RetryPolicy.Observation o = new RetryPolicy.Observation();
        o.pkg = pkg;
        o.windowId = windowId;
        o.now = now;
        o.pageKind = pageKind;
        o.cents = cents;
        o.merchant = merchant == null ? "" : merchant;
        o.targetApp = true;
        o.locked = false;
        o.serviceConnected = sConnected;
        o.newPage = false;
        o.pageKey = sessionKey;
        return o;
    }

    /** 已确认成功页且金额已加载：统一写入（读屏/重试共用事件身份）。 */
    private void processSuccessPage(String pkg, ScreenParser.Hit hit, long txnTs,
                                    boolean fromRetry, long now) {
        if (hit == null || hit.cents <= 0) return;
        String merchant = hit.merchant == null ? "" : hit.merchant;
        String tradeNo = hit.tradeNo == null ? "" : hit.tradeNo;
        String sig = txnTs + "|" + hit.cents + "|" + hit.kind + "|"
                + AutoDedup.normMerchant(merchant) + "|" + tradeNo;
        if (sig.equals(sessionDoneSig)) return;

        String category = db.resolveCategory(merchant,
                Rules.guessCategory(merchant, hit.page, hit.kind));
        String channel = fromRetry ? Diag.CH_RETRY : Diag.CH_SCREEN;
        String appCat = Diag.appCategory(pkg);

        AutoDedup.Event e = new AutoDedup.Event();
        e.channel = channel;
        e.origin = AutoDedup.ORIGIN_SCREEN;
        e.pkg = pkg;
        e.appCat = appCat;
        // 结果页会话身份：同页事件风暴/重试/重复回调共用；不同结果页（不同首次识别时间）各自独立。
        // 不把金额写进身份：同一页金额前后不一致时走 AUTO 的“同事件金额冲突 -> 待确认”，
        // 而不是当成两笔新账。
        e.eventId = "s|" + pkg + "|" + txnTs;
        e.tradeNo = tradeNo;
        e.merchant = merchant;
        e.category = category;
        e.ts = txnTs;
        e.cents = hit.cents;
        e.kind = hit.kind;
        e.source = 0;
        e.crossAppDedup = prefs.getBoolean(LedgerService.K_DEDUP, true);

        Txn t = new Txn();
        t.ts = txnTs;
        t.cents = hit.cents;
        t.kind = hit.kind;
        t.category = category;
        t.merchant = merchant;
        t.note = "";
        t.source = 0;
        t.raw = "screen:auto";           // 不保存页面原文
        t.origin = AutoDedup.ORIGIN_SCREEN;
        t.appCat = appCat;
        t.tradeNo = tradeNo;

        String fp = "screen|" + pkg + "|" + txnTs;
        AutoDedup.WriteResult w = db.applyAuto(e, t, fp);
        // 只有事务给出明确结果（新增/补全/重复/待确认）才标记本页已处理；
        // 写入失败不锁死，后续同页事件/重试仍可安全重试。
        if (!w.failed()) {
            sessionDoneSig = sig;
            if (!tradeNo.isEmpty()) sessionOrder = tradeNo;
        }
        String corr = corr();
        if (w.matchCode() != null) db.diag(channel, appCat, w.matchCode(), 0, corr);
        db.diag(channel, appCat, w.diagCode(), 0, corr);
        Notify.recordScreenResult(this, w.diagCode(), now);

        if (w.added()) {
            Notify.recordAutoAdd(this, txnTs, channel);
            Notify.checkBudget(this, db);
            Notify.confirmCapture(this, txnTs, hit.cents, hit.kind, merchant, category);
            broadcastRefresh();
        } else if (w.enriched() || w.pending()) {
            broadcastRefresh();
        }
        AutoStatusPage.notifyChanged();
    }

    /** 有限重试的定时器：在首次识别后 250/600/1200ms 各重读一次（+20ms 容差确保到期）。 */
    private void scheduleRetryTicks(long firstSeenAt) {
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        retryGen++;
        final int gen = retryGen;
        handler.removeCallbacksAndMessages(null);
        long now = System.currentTimeMillis();
        for (int i = 0; i < RetryPolicy.RETRY_DELAYS_MS.length; i++) {
            long at = firstSeenAt + RetryPolicy.RETRY_DELAYS_MS[i] + 20L;
            long delay = Math.max(0L, at - now);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    retryTick(gen);
                }
            }, delay);
        }
    }

    private void cancelRetryTicks() {
        retryGen++;
        if (handler != null) handler.removeCallbacksAndMessages(null);
    }

    /** 取消结果页任务（不写账）；notifyResult 表示是否把取消结果写到“最近读屏结果”。 */
    private void cancelRetry(String reason, long now, boolean notifyResult) {
        if (retry.active) {
            String oldCorr = corr();
            RetryPolicy.cancel(retry, reason, now);
            cancelRetryTicks();
            db.diag(Diag.CH_RETRY, Diag.APP_SELF, Diag.RETRY_CANCELLED, retry.retries, oldCorr);
            if (notifyResult) Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
            AutoStatusPage.notifyChanged();
        } else {
            cancelRetryTicks();
        }
    }

    /**
     * 一次定时重读：重新检查当前应用、窗口和结果页上下文，重新取节点。
     * 校验失败时取消；金额出现则按原结果页时间统一写入；仍缺失则记录次数/耗尽。
     */
    private void retryTick(int gen) {
        if (gen != retryGen || !retry.active) return;
        long now = System.currentTimeMillis();
        if (!sConnected) {
            cancelRetry("SERVICE_DISCONNECTED", now, true);
            clearSession();
            return;
        }
        if (!screenReadEnabled()) {
            cancelRetry("USER_CLOSED", now, true);
            clearSession();
            return;
        }
        if (isLocked()) {
            cancelRetry("LOCKED", now, true);
            clearSession();
            return;
        }
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            root = null;
        }
        if (root == null) {
            // 窗口不可读：取消任务，只记原因，不猜测写账。
            db.diag(Diag.CH_SCREEN, Diag.appCategory(retry.pkg), Diag.WINDOW_UNREADABLE, 0, corr());
            cancelRetry("WINDOW_UNREADABLE", now, false);
            Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
            clearSession();
            return;
        }
        String rootPkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
        String pkg = rootPkg.isEmpty() ? retry.pkg : rootPkg;
        if (!watching(pkg)) {
            cancelRetry("LEFT_APP", now, true);
            clearSession();
            return;
        }
        if (!pkg.equals(retry.pkg)) {
            // 当前窗口已切到另一个应用（或目标应用切换）
            cancelRetry("LEFT_APP", now, true);
            clearSession();
            return;
        }
        List<String> texts = new ArrayList<String>();
        collect(root, texts, 0);
        int pageKind = RetryPolicy.classify(texts);
        ScreenParser.Hit hit = ScreenParser.analyze(texts);
        long cents = hit == null ? 0 : hit.cents;
        String merchant = hit == null ? "" : (hit.merchant == null ? "" : hit.merchant);

        int windowId = root.getWindowId();
        if (windowId < 0) windowId = retry.windowId;
        RetryPolicy.Observation o = baseObservation(pkg, windowId, now, pageKind, cents, merchant);
        o.pageKey = retry.contextKey();
        RetryPolicy.Result rr = RetryPolicy.observe(retry, o);

        if (rr.step == RetryPolicy.STEP_SUCCESS) {
            // 金额已出现：使用原结果页首次识别时间，不刷新“新增时间”。
            cancelRetryTicks();
            processSuccessPage(pkg, hit, rr.pageStartTs, true, now);
            return;
        }
        if (rr.step == RetryPolicy.STEP_EXHAUSTED) {
            sessionRetryClosed = true;
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_EXHAUSTED,
                    rr.retries, corr());
            Notify.recordScreenResult(this, Diag.RETRY_EXHAUSTED, now);
            cancelRetryTicks();
            return;
        }
        if (rr.step == RetryPolicy.STEP_CANCELLED) {
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_CANCELLED,
                    rr.retries, corr());
            Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
            cancelRetryTicks();
            clearSession();
            return;
        }
        if (rr.step == RetryPolicy.STEP_RETRY_DUE) {
            db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_ATTEMPT,
                    rr.retries, corr());
            // 本次重读仍无金额：把这次重读结果反馈给状态机（次数已是最大值时会转耗尽）。
            RetryPolicy.Result rr2 = RetryPolicy.observe(retry, o);
            if (rr2.step == RetryPolicy.STEP_EXHAUSTED) {
                sessionRetryClosed = true;
                db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_EXHAUSTED,
                        rr2.retries, corr());
                Notify.recordScreenResult(this, Diag.RETRY_EXHAUSTED, now);
                cancelRetryTicks();
            } else if (rr2.step == RetryPolicy.STEP_CANCELLED) {
                sessionRetryClosed = true;
                db.diag(Diag.CH_RETRY, Diag.appCategory(pkg), Diag.RETRY_CANCELLED,
                        rr2.retries, corr());
                Notify.recordScreenResult(this, Diag.RETRY_CANCELLED, now);
                cancelRetryTicks();
                clearSession();
            }
            return;
        }
        // WAIT / NONE：等下一个定时点。
    }

    /**
     * 采集页面文字：跳过敏感输入节点（密码/可编辑输入框）及其子树；
     * 只做内存识别，不写日志/文件/缓存。
     */
    private void collect(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 30 || out.size() > 400) return;
        try {
            if (node.isPassword() || node.isEditable()) return;
        } catch (Throwable ignored) {
        }
        try {
            CharSequence t = node.getText();
            if (t != null && t.length() > 0) out.add(t.toString());
            CharSequence d = node.getContentDescription();
            if (d != null && d.length() > 0 && (t == null || !d.toString().equals(t.toString()))) {
                out.add(d.toString());
            }
        } catch (Throwable ignored) {
        }
        int n;
        try {
            n = node.getChildCount();
        } catch (Throwable t) {
            return;
        }
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo child;
            try {
                child = node.getChild(i);
            } catch (Throwable t) {
                continue;
            }
            collect(child, out, depth + 1);
        }
    }

    /**
     * “成功页信号不足”：只在新窗口、页面有金额且有支付动词和“成功/完成”但未被
     * 识别为成功页时记一次；普通浏览不记失败、不刷屏。
     */
    private void maybeLogInsufficientSignal(String pkg, int windowId, long now, int pageKind,
                                            boolean windowState, ScreenParser.Hit hit,
                                            List<String> texts) {
        if (!windowState || pageKind != RetryPolicy.PAGE_OTHER) return;
        if (hit == null || hit.cents <= 0) return;
        StringBuilder sb = new StringBuilder();
        for (String t : texts) {
            if (t != null) sb.append(t).append('\n');
        }
        String all = sb.toString();
        if (!Rules.looksPaymentRelated("", all)) return;
        if (!all.contains("成功") && !all.contains("完成")) return;
        String key = pkg + "|" + windowId + "|" + now;
        if (key.equals(lastInsufficientKey)) return;
        lastInsufficientKey = key;
        db.diag(Diag.CH_SCREEN, Diag.appCategory(pkg), Diag.SUCCESS_SIGNAL_INSUFFICIENT, 0, Diag.newCorr());
        Notify.recordScreenResult(this, Diag.SUCCESS_SIGNAL_INSUFFICIENT, now);
        AutoStatusPage.notifyChanged();
    }

    private void clearSession() {
        sessionKey = "";
        sessionStart = 0;
        sessionCorr = "";
        sessionPkg = "";
        sessionWindow = -1;
        sessionOrder = "";
        sessionMerchant = "";
        sessionDoneSig = "";
        sessionRetryClosed = false;
        diagAmountKey = "";
    }

    private String corr() {
        return sessionCorr == null || sessionCorr.isEmpty() ? Diag.newCorr() : sessionCorr;
    }

    private void broadcastRefresh() {
        try {
            Intent i = new Intent(LedgerService.ACTION_REFRESH);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
