package com.dsh.autoledger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A05 统一去重决策（纯 Java，可桌面单测）。
 *
 * 通知、读屏、结果页重试、断线补查都走这一套：
 *  1. 同一事件身份（eventId，如通知原 postTime / 结果页会话）最强，重投只补全不新增；
 *  2. 可靠交易标识 tradeNo 次强，同来源同交易号优先补全/去重；
 *  3. 时间接近 + 同额 + 同向只是“候选”，只有跨通道（通知↔读屏↔补查↔导入等）
 *     且商户兼容、候选唯一时才自动补全/去重；
 *  4. 不同明确商户不得仅凭同额合并（跨通道冲突 -> 待确认）；
 *  5. 同一钱包的时间戳变化不能证明第二笔支付，信息不足时待确认；
 *  6. 弱匹配/冲突不静默丢弃、不改写原账，进入待确认，由用户选择
 *     保留为新账 / 关联已有账 / 暂不处理。
 */
public final class AutoDedup {

    private AutoDedup() {
    }

    public static final long NEAR_WINDOW_MS = 180000L;

    // ---------- 事件来源（物理通道，用于判断“同通道/跨通道”） ----------
    public static final String ORIGIN_NOTIFY = "通知";
    public static final String ORIGIN_SCREEN = "读屏";
    public static final String ORIGIN_IMPORT = "导入";
    public static final String ORIGIN_MANUAL = "手动";
    public static final String ORIGIN_OCR = "截图";

    // ---------- 裁决动作 ----------
    public static final int ACTION_NEW = 1;
    public static final int ACTION_ENRICH = 2;
    public static final int ACTION_DUPLICATE = 3;
    public static final int ACTION_PENDING = 4;

    // ---------- 规则原因（用于待确认页展示；不进诊断原文） ----------
    public static final String R_NO_MATCH = "NO_MATCH";
    public static final String R_SAME_EVENT = "SAME_EVENT";
    public static final String R_SAME_EVENT_ENRICH = "SAME_EVENT_ENRICH";
    public static final String R_SAME_EVENT_CONFLICT = "SAME_EVENT_CONFLICT";
    public static final String R_SAME_TRADE = "SAME_TRADE_NO";
    public static final String R_SAME_TRADE_ENRICH = "SAME_TRADE_ENRICH";
    public static final String R_TRADE_CONFLICT = "TRADE_NO_CONFLICT";
    public static final String R_MULTI_TRADE = "MULTI_TRADE_NO";
    public static final String R_MERCHANT_CONFLICT = "MERCHANT_CONFLICT";
    public static final String R_MULTI_CANDIDATE = "MULTI_CANDIDATE";
    public static final String R_NEAR_UNIQUE = "NEAR_UNIQUE";
    public static final String R_NEAR_UNIQUE_ENRICH = "NEAR_UNIQUE_ENRICH";
    public static final String R_CROSS_APP = "CROSS_APP_CANDIDATE";
    public static final String R_BACKFILL_AMBIGUOUS = "BACKFILL_TIME_AMBIGUOUS";
    public static final String R_REPEAT = "WALLET_REPEAT";
    public static final String R_WEAK = "WALLET_WEAK";
    public static final String R_DISTINCT_EVENT = "DISTINCT_EVENT";
    public static final String R_INVALID = "INVALID_EVENT";

    // ---------- 待确认状态 ----------
    public static final int PENDING_OPEN = 0;
    public static final int PENDING_DEFERRED = 3;
    public static final int PENDING_RESOLVED_NEW = 1;
    public static final int PENDING_RESOLVED_LINK = 2;

    // ---------- 数据层写入结果（A06：新增/补全/重复/待确认/失败必须可区分） ----------
    public static final int WRITE_ADDED = 1;
    public static final int WRITE_ENRICHED = 2;
    public static final int WRITE_DUPLICATE = 3;
    public static final int WRITE_PENDING = 4;
    public static final int WRITE_FAILED = 5;

    /** 一次自动写入/待确认处理的结果；失败不会伪装成重复或成功。 */
    public static final class WriteResult {
        public int status = WRITE_FAILED;
        public long txnId = 0;
        public long pendingId = 0;
        public String reason = "";
        public String conflict = "";

        public boolean added() {
            return status == WRITE_ADDED;
        }

        public boolean enriched() {
            return status == WRITE_ENRICHED;
        }

        public boolean duplicate() {
            return status == WRITE_DUPLICATE;
        }

        public boolean pending() {
            return status == WRITE_PENDING;
        }

        public boolean failed() {
            return status == WRITE_FAILED;
        }

        /** Only fixed decision categories may enter diagnostics. */
        public String matchCode() {
            if (failed()) return null;
            if (R_REPEAT.equals(reason)) return Diag.REPEAT_REVIEW;
            if (R_WEAK.equals(reason)) return Diag.WEAK_REVIEW;
            if (R_SAME_EVENT.equals(reason) || R_SAME_EVENT_ENRICH.equals(reason)) return Diag.EVENT_MATCH;
            if (R_SAME_TRADE.equals(reason) || R_SAME_TRADE_ENRICH.equals(reason)) return Diag.ORDER_MATCH;
            if (R_NEAR_UNIQUE.equals(reason) || R_NEAR_UNIQUE_ENRICH.equals(reason)) return Diag.NEAR_MATCH;
            return null;
        }

        /** 写入诊断/状态页的固定结果码。 */
        public String diagCode() {
            if (status == WRITE_ADDED) return Diag.ADDED;
            if (status == WRITE_ENRICHED) return Diag.ENRICHED;
            if (status == WRITE_DUPLICATE) return Diag.SUSPECT_DUPLICATE;
            if (status == WRITE_PENDING) return Diag.PENDING;
            return Diag.WRITE_FAILED;
        }
    }

    /** 一次自动捕获事件。 */
    public static final class Event {
        /** 诊断/展示通道：通知 / 读屏 / 重试 / 补查。 */
        public String channel = "通知";
        /** 物理来源：通知 / 读屏 / 导入 / 手动 / 截图。 */
        public String origin = ORIGIN_NOTIFY;
        /** 原始事件身份（本机匹配用；不写诊断）。 */
        public String eventId = "";
        public String pkg = "";
        public String appCat = "";
        public String tradeNo = "";
        public String merchant = "";
        public String category = "其他";
        public long ts;
        public long cents;
        public int kind;
        public int source = 0;
        /**
         * 是否启用“跨应用同额候选”规则（对应旧“跨应用去重”开关）：
         * 同一通知通道、不同应用（如微信 + 银行）同额同向且时间接近、商户兼容时，
         * 不静默合并/丢弃，而是交给用户待确认（保留为新账 / 关联已有账 / 暂不处理）。
         * 此开关不影响同一钱包内的疑似重复判断。
         */
        public boolean crossAppDedup = true;

        public Event() {
        }
    }

    /** 账本里用于匹配的既有行（由 Db 提供）。 */
    public static final class Row {
        public long id;
        public long ts;
        public long cents;
        public int kind;
        public String origin = "";
        public String merchant = "";
        public String tradeNo = "";
        public String eventId = "";
        public String category = "";
        public String appCat = "";
        public int source;

        public Row() {
        }
    }

    /** 去重裁决。 */
    public static final class Decision {
        public int action = ACTION_NEW;
        public long targetId = 0;
        public String reason = R_NO_MATCH;
        public String conflict = "";
        public final List<Long> candidateIds = new ArrayList<Long>();

        public boolean isPending() {
            return action == ACTION_PENDING;
        }

        public boolean isAdded() {
            return action == ACTION_NEW;
        }

        public boolean isEnriched() {
            return action == ACTION_ENRICH;
        }

        public boolean isDuplicate() {
            return action == ACTION_DUPLICATE;
        }
    }

    /** 待确认记录（Db.auto_pending 的内存模型）。 */
    public static final class Pending {
        public long id;
        public long ts;
        public long cents;
        public int kind;
        public int source = 0;
        public String channel = "";
        public String origin = "";
        public String appCat = "";
        public String eventId = "";
        public String merchant = "";
        public String category = "其他";
        public String tradeNo = "";
        public String reason = "";
        public String conflict = "";
        public int status = PENDING_OPEN;
        public long created;
        public long updated;

        public boolean open() {
            return status == PENDING_OPEN;
        }

        public boolean deferred() {
            return status == PENDING_DEFERRED;
        }
    }

    public static String pendingReasonLabel(String reason) {
        if (R_MERCHANT_CONFLICT.equals(reason)) return "不同明确商户但同额同向，证据不足";
        if (R_MULTI_CANDIDATE.equals(reason)) return "同额同向有多个候选，无法确定对应哪一笔";
        if (R_CROSS_APP.equals(reason)) return "不同应用同额同向且时间接近，可能是同一笔也可能是两笔";
        if (R_BACKFILL_AMBIGUOUS.equals(reason)) return "断线期间补查到的通知时间有歧义（可能被更新过），需核对";
        if (R_TRADE_CONFLICT.equals(reason)) return "交易号相同但金额/方向/商户不一致";
        if (R_SAME_EVENT_CONFLICT.equals(reason)) return "同一事件身份但金额/方向/商户不一致";
        if (R_MULTI_TRADE.equals(reason)) return "同一交易号对应多条记录，需人工确认";
        if (R_REPEAT.equals(reason)) return "同一钱包短时间内重复识别，无法确认是否又付了一笔";
        if (R_WEAK.equals(reason)) return "两次识别相距较久或缺少商户，请核对是否为同一笔";
        if (R_INVALID.equals(reason)) return "事件信息不完整";
        return "证据不足，需人工确认";
    }

    // ---------- 归一化工具 ----------

    public static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** 商户归一化：去首尾/内部空白并小写；只用于匹配，不写回账本。 */
    public static String normMerchant(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String t = s.trim().toLowerCase(Locale.US);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!Character.isWhitespace(c)) sb.append(c);
        }
        return sb.toString();
    }

    public static boolean merchantCompatible(String a, String b) {
        String x = normMerchant(a);
        String y = normMerchant(b);
        return x.isEmpty() || y.isEmpty() || x.equals(y);
    }

    /** 双方都有明确商户且不同。 */
    public static boolean merchantConflict(String a, String b) {
        String x = normMerchant(a);
        String y = normMerchant(b);
        return !x.isEmpty() && !y.isEmpty() && !x.equals(y);
    }

    public static String originOf(Event e) {
        if (e == null) return ORIGIN_NOTIFY;
        if (!trim(e.origin).isEmpty()) return e.origin.trim();
        return inferOrigin(e.channel, e.source, 0);
    }

    public static String originOf(Row r) {
        if (r == null) return ORIGIN_NOTIFY;
        if (!trim(r.origin).isEmpty()) return r.origin.trim();
        return inferOrigin("", r.source, 0);
    }

    /** 旧行没有显式 origin 时按 source 推断：0 自动→通知（旧读屏 raw 以 screen: 开头）。 */
    public static String inferOrigin(String channel, int source, int rawKind) {
        if (source == 1) return ORIGIN_MANUAL;
        if (source == 2) return ORIGIN_IMPORT;
        if (rawKind == 2) return ORIGIN_SCREEN;
        if (rawKind == 3) return ORIGIN_OCR;
        if (Diag.CH_SCREEN.equals(channel) || Diag.CH_RETRY.equals(channel)) return ORIGIN_SCREEN;
        if (Diag.CH_BACKFILL.equals(channel) || Diag.CH_NOTIFY.equals(channel)) return ORIGIN_NOTIFY;
        return ORIGIN_NOTIFY;
    }

    /** raw 前缀 -> 旧行来源（0 未知，1 通知，2 读屏，3 截图）。 */
    public static int rawKind(String raw) {
        if (raw == null) return 0;
        if (raw.startsWith("screen:")) return 2;
        if (raw.startsWith("ocr:")) return 3;
        return 1;
    }

    private static boolean wallet(String app) {
        return Diag.APP_ALIPAY.equals(app) || Diag.APP_WECHAT.equals(app);
    }

    private static boolean sameOrigin(Event e, Row r) {
        return originOf(e).equals(originOf(r));
    }

    /** e 是否给已有行带来可补全的新字段（不覆盖已有值、不改时间/金额/方向/来源）。 */
    public static boolean addsInfo(Event e, Row r) {
        if (e == null || r == null) return false;
        if (!trim(e.merchant).isEmpty() && trim(r.merchant).isEmpty()
                && merchantCompatible(e.merchant, r.merchant)) {
            return true;
        }
        if (!trim(e.tradeNo).isEmpty() && trim(r.tradeNo).isEmpty()) return true;
        String nc = trim(e.category);
        String oc = trim(r.category);
        boolean newSpecific = !nc.isEmpty() && !"其他".equals(nc) && !"收入".equals(nc);
        boolean oldWeak = oc.isEmpty() || "其他".equals(oc) || "收入".equals(oc);
        if (newSpecific && oldWeak) return true;
        if (!trim(e.appCat).isEmpty() && trim(r.appCat).isEmpty()) return true;
        return false;
    }

    private static Decision newDecision(int action, long targetId, String reason) {
        Decision d = new Decision();
        d.action = action;
        d.targetId = targetId;
        d.reason = reason;
        return d;
    }

    private static Decision pending(String reason, List<Row> rows) {
        Decision d = new Decision();
        d.action = ACTION_PENDING;
        d.reason = reason;
        d.conflict = reason;
        if (rows != null) {
            for (Row r : rows) {
                if (r != null) d.candidateIds.add(Long.valueOf(r.id));
            }
        }
        return d;
    }

    private static Decision merge(Event e, Row r, String dupReason, String enrichReason) {
        String reason = addsInfo(e, r) ? enrichReason : dupReason;
        return newDecision(addsInfo(e, r) ? ACTION_ENRICH : ACTION_DUPLICATE, r.id, reason);
    }

    private static List<Row> ids(List<Row> rows) {
        return rows == null ? Collections.<Row>emptyList() : rows;
    }

    /**
     * 统一裁决。
     *
     * @param e          本次事件
     * @param eventRows  同一事件身份/旧指纹命中的既有行（最多一条为正常）
     * @param tradeRows  同一非空 tradeNo 的既有行（不限时间）
     * @param nearRows   同额同向、时间窗内的既有行
     */
    public static Decision decide(Event e, List<Row> eventRows, List<Row> tradeRows, List<Row> nearRows) {
        if (e == null || e.cents <= 0 || e.kind < 0 || e.kind > 1) {
            return newDecision(ACTION_PENDING, 0, R_INVALID);
        }
        List<Row> ev = ids(eventRows);
        List<Row> tr = ids(tradeRows);
        List<Row> near = ids(nearRows);

        // 1) 原始事件身份：同一通知/同一结果页会话重投、重试、补查。
        if (!trim(e.eventId).isEmpty() && !ev.isEmpty()) {
            if (ev.size() > 1) return pending(R_MULTI_CANDIDATE, ev);
            Row r = ev.get(0);
            if (r.cents != e.cents || r.kind != e.kind) return pending(R_SAME_EVENT_CONFLICT, ev);
            if (merchantConflict(e.merchant, r.merchant)) return pending(R_SAME_EVENT_CONFLICT, ev);
            if (!trim(e.tradeNo).isEmpty() && !trim(r.tradeNo).isEmpty()
                    && !trim(e.tradeNo).equals(trim(r.tradeNo))) {
                return pending(R_SAME_EVENT_CONFLICT, ev);
            }
            return merge(e, r, R_SAME_EVENT, R_SAME_EVENT_ENRICH);
        }

        // 2) 可靠交易标识（tradeNo）：同号且金额/方向/商户不冲突 -> 补全或重复。
        if (!trim(e.tradeNo).isEmpty() && !tr.isEmpty()) {
            List<Row> conflicting = new ArrayList<Row>();
            for (Row r : tr) {
                if (r.cents != e.cents || r.kind != e.kind
                        || merchantConflict(e.merchant, r.merchant)) {
                    conflicting.add(r);
                }
            }
            if (!conflicting.isEmpty()) return pending(R_TRADE_CONFLICT, tr);
            if (tr.size() > 1) return pending(R_MULTI_TRADE, tr);
            return merge(e, tr.get(0), R_SAME_TRADE, R_SAME_TRADE_ENRICH);
        }

        // 3) 同额同向时间窗：只作为候选，不能由时间戳变化推断交易次数。
        List<Row> nearFit = new ArrayList<Row>();
        for (Row r : near) {
            if (r == null) continue;
            if (r.cents != e.cents || r.kind != e.kind) continue;
            if (Math.abs(r.ts - e.ts) > NEAR_WINDOW_MS) continue;
            // 不同可靠交易标识：明确不是同一笔。
            if (!trim(e.tradeNo).isEmpty() && !trim(r.tradeNo).isEmpty()
                    && !trim(e.tradeNo).equals(trim(r.tradeNo))) {
                continue;
            }
            // 同一事件身份已在第 1 步处理（这里避免重复）。
            if (!trim(e.eventId).isEmpty() && e.eventId.equals(trim(r.eventId))) continue;
            nearFit.add(r);
        }
        if (nearFit.isEmpty()) return newDecision(ACTION_NEW, 0, R_NO_MATCH);

        List<Row> exact = new ArrayList<Row>();
        List<Row> unknown = new ArrayList<Row>();
        List<Row> diff = new ArrayList<Row>();
        List<Row> crossApp = new ArrayList<Row>();
        List<Row> repeat = new ArrayList<Row>();
        List<Row> weak = new ArrayList<Row>();
        for (Row r : nearFit) {
            boolean same = sameOrigin(e, r);
            boolean automatic = ORIGIN_NOTIFY.equals(originOf(r)) || ORIGIN_SCREEN.equals(originOf(r));
            if (automatic && wallet(e.appCat) && wallet(r.appCat)) {
                boolean compatible = merchantCompatible(e.merchant, r.merchant);
                if (!e.appCat.equals(r.appCat)) {
                    if (e.crossAppDedup && compatible) crossApp.add(r);
                    continue;
                }
                if (same) {
                    if (compatible) repeat.add(r);
                    continue;
                }
                // Missing both merchants, or a delayed independent result, is weak evidence.
                if (compatible && (Math.abs(r.ts-e.ts)>15000L ||
                        (normMerchant(e.merchant).isEmpty() && normMerchant(r.merchant).isEmpty()))) {
                    weak.add(r);
                    continue;
                }
            }
            // 旧“跨应用去重”开关：同一通道但不同应用（微信↔银行等）的同额候选。
            // 只有开关开启、双方来源类别都已知且不同才成立；只作为待确认候选，不自动合并。
            boolean crossAppCandidate = same && e.crossAppDedup
                    && !trim(e.appCat).isEmpty() && !trim(r.appCat).isEmpty()
                    && !trim(e.appCat).equals(trim(r.appCat));
            if (crossAppCandidate) {
                // 跨应用候选：同商户或一方无商户 -> 待确认；双方明确不同商户 -> 视为不同交易（保留新账）。
                if (!trim(e.merchant).isEmpty() && !trim(r.merchant).isEmpty()
                        && !normMerchant(e.merchant).equals(normMerchant(r.merchant))) {
                    // 不自动合并，也不误报待确认
                } else {
                    crossApp.add(r);
                }
            } else if (!same) {
                if (!trim(e.merchant).isEmpty() && !trim(r.merchant).isEmpty()) {
                    if (normMerchant(e.merchant).equals(normMerchant(r.merchant))) exact.add(r);
                    else diff.add(r);
                } else {
                    unknown.add(r);
                }
            }

        }

        if (!repeat.isEmpty() || !weak.isEmpty()) {
            List<Row> possible = new ArrayList<Row>(repeat);
            possible.addAll(weak);
            possible.addAll(exact);
            possible.addAll(unknown);
            if (possible.size()>1) return pending(R_MULTI_CANDIDATE,possible);
            return pending(repeat.isEmpty() ? R_WEAK : R_REPEAT,possible);
        }
        // 3a) 跨通道 + 明确同商户：唯一候选才自动补全/去重；多个候选交给用户。
        if (!exact.isEmpty()) {
            if (exact.size() > 1) return pending(R_MULTI_CANDIDATE, exact);
            return merge(e, exact.get(0), R_NEAR_UNIQUE, R_NEAR_UNIQUE_ENRICH);
        }
        // 3b) 跨通道 + 一方无商户：唯一候选才自动补全/去重；多个候选交给用户。
        if (!unknown.isEmpty()) {
            if (unknown.size() > 1) return pending(R_MULTI_CANDIDATE, unknown);
            return merge(e, unknown.get(0), R_NEAR_UNIQUE, R_NEAR_UNIQUE_ENRICH);
        }
        // 3b2) 跨应用同额同向（如微信 + 银行）：弱匹配，只作为候选交用户确认，不静默合并/丢弃。
        if (!crossApp.isEmpty()) {
            if (crossApp.size() > 1) return pending(R_MULTI_CANDIDATE, crossApp);
            return pending(R_CROSS_APP, crossApp);
        }
        // 3c) 跨通道但双方商户明确不同：不得合并，交给用户决定。
        if (!diff.isEmpty()) {
            return pending(R_MERCHANT_CONFLICT, diff);
        }
        // 只有同通道候选：视为不同事件，保留为新账（同商户短时间两次真实同额消费）。
        return newDecision(ACTION_NEW, 0, R_DISTINCT_EVENT);
    }
}
