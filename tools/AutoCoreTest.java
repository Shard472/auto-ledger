import com.dsh.autoledger.A11yAlertLogic;
import com.dsh.autoledger.AutoDedup;
import com.dsh.autoledger.AutoStatus;
import com.dsh.autoledger.BalanceMath;
import com.dsh.autoledger.BudgetAlertLogic;
import com.dsh.autoledger.Diag;
import com.dsh.autoledger.RetryPolicy;
import com.dsh.autoledger.RebindPolicy;
import com.dsh.autoledger.Rules;
import com.dsh.autoledger.ScreenParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * v4 自动记账核心纯 Java 自测（不依赖 Android/设备）。
 * 覆盖：A02 诊断环形与脱敏、A01 状态文案、A05 统一去重决策（T10/T11/T04 事件身份）、
 * A04 重试状态机（T07/T08/T09）、A08 状态机（T16/T17/T18 逻辑）、A11 预算状态机（T26/T27）、
 * Rules/ScreenParser 的 tradeNo 与“金额未加载”分析。
 *
 * 说明：这是决策层/状态机层模拟；SQLite 事务与系统通知/无障碍回调需在设备上验证。
 */
public class AutoCoreTest {

    static int pass = 0;
    static int fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static void checkTrue(String name, boolean ok) {
        check(name, Boolean.valueOf(ok), Boolean.TRUE);
    }

    static void checkFalse(String name, boolean ok) {
        check(name, Boolean.valueOf(ok), Boolean.FALSE);
    }

    static void section(String s) {
        System.out.println("\n== " + s);
    }

    // ======================= AutoDedup 决策模拟 =======================

    /** 内存模拟 Db.applyAuto 的查重/写入/补全/待确认决策（用于验证 AutoDedup 规则组合）。 */
    static final class Sim {
        final List<AutoDedup.Row> rows = new ArrayList<AutoDedup.Row>();
        final Map<String, Long> events = new HashMap<String, Long>();
        final List<String> pendingReasons = new ArrayList<String>();
        final List<AutoDedup.Pending> pendings = new ArrayList<AutoDedup.Pending>();
        int autoAdds = 0;
        long nextId = 1;
        int pendingSeq = 1;

        AutoDedup.Row row(long id) {
            for (AutoDedup.Row r : rows) if (r.id == id) return r;
            return null;
        }

        AutoDedup.Decision apply(AutoDedup.Event e) {
            List<AutoDedup.Row> ev = new ArrayList<AutoDedup.Row>();
            Long mapped = events.get(e.eventId);
            if (mapped != null) {
                AutoDedup.Row r = row(mapped.longValue());
                if (r != null) ev.add(r);
            }
            List<AutoDedup.Row> tr = new ArrayList<AutoDedup.Row>();
            if (e.tradeNo != null && !e.tradeNo.isEmpty()) {
                for (AutoDedup.Row r : rows) {
                    if (e.tradeNo.equals(r.tradeNo)) tr.add(r);
                }
            }
            List<AutoDedup.Row> nr = new ArrayList<AutoDedup.Row>();
            for (AutoDedup.Row r : rows) {
                if (r.cents == e.cents && r.kind == e.kind
                        && Math.abs(r.ts - e.ts) <= AutoDedup.NEAR_WINDOW_MS) {
                    nr.add(r);
                }
            }
            AutoDedup.Decision d = AutoDedup.decide(e, ev, tr, nr);
            if (d.action == AutoDedup.ACTION_NEW) {
                AutoDedup.Row r = new AutoDedup.Row();
                r.id = nextId++;
                r.ts = e.ts;
                r.cents = e.cents;
                r.kind = e.kind;
                r.origin = AutoDedup.originOf(e);
                r.merchant = e.merchant == null ? "" : e.merchant;
                r.tradeNo = e.tradeNo == null ? "" : e.tradeNo;
                r.category = e.category == null ? "其他" : e.category;
                r.appCat = e.appCat == null ? "" : e.appCat;
                r.source = e.source;
                rows.add(r);
                if (e.eventId != null && !e.eventId.isEmpty()) events.put(e.eventId, Long.valueOf(r.id));
                autoAdds++;
            } else if (d.action == AutoDedup.ACTION_ENRICH) {
                AutoDedup.Row r = row(d.targetId);
                if (r != null) {
                    if ((r.merchant == null || r.merchant.isEmpty())
                            && e.merchant != null && !e.merchant.isEmpty()) r.merchant = e.merchant;
                    String oldCat = r.category == null ? "" : r.category;
                    if (e.category != null && !"其他".equals(e.category) && !"收入".equals(e.category)
                            && (oldCat.isEmpty() || "其他".equals(oldCat) || "收入".equals(oldCat))) {
                        r.category = e.category;
                    }
                    if ((r.tradeNo == null || r.tradeNo.isEmpty())
                            && e.tradeNo != null && !e.tradeNo.isEmpty()) r.tradeNo = e.tradeNo;
                    if ((r.appCat == null || r.appCat.isEmpty())
                            && e.appCat != null && !e.appCat.isEmpty()) r.appCat = e.appCat;
                }
                if (e.eventId != null && !e.eventId.isEmpty()) events.put(e.eventId, Long.valueOf(d.targetId));
            } else if (d.action == AutoDedup.ACTION_DUPLICATE) {
                if (e.eventId != null && !e.eventId.isEmpty()) {
                    events.put(e.eventId, Long.valueOf(d.targetId));
                }
            } else if (d.action == AutoDedup.ACTION_PENDING) {
                pendingReasons.add(d.reason);
                AutoDedup.Pending p = new AutoDedup.Pending();
                p.id = pendingSeq++;
                p.eventId = e.eventId;
                p.reason = d.reason;
                p.cents = e.cents;
                p.kind = e.kind;
                p.merchant = e.merchant;
                p.ts = e.ts;
                pendings.add(p);
            }
            return d;
        }
    }

    static AutoDedup.Event notifyEvent(String eventId, long ts, long cents, String merchant,
                                       String tradeNo, String category) {
        AutoDedup.Event e = new AutoDedup.Event();
        e.channel = Diag.CH_NOTIFY;
        e.origin = AutoDedup.ORIGIN_NOTIFY;
        e.eventId = eventId;
        e.pkg = "com.tencent.mm";
        e.appCat = Diag.APP_WECHAT;
        e.ts = ts;
        e.cents = cents;
        e.kind = 0;
        e.merchant = merchant == null ? "" : merchant;
        e.tradeNo = tradeNo == null ? "" : tradeNo;
        e.category = category == null ? "其他" : category;
        e.source = 0;
        return e;
    }

    static AutoDedup.Event screenEvent(String eventId, long ts, long cents, String merchant,
                                       String tradeNo, String category) {
        AutoDedup.Event e = new AutoDedup.Event();
        e.channel = Diag.CH_SCREEN;
        e.origin = AutoDedup.ORIGIN_SCREEN;
        e.eventId = eventId;
        e.pkg = "com.tencent.mm";
        e.appCat = Diag.APP_WECHAT;
        e.ts = ts;
        e.cents = cents;
        e.kind = 0;
        e.merchant = merchant == null ? "" : merchant;
        e.tradeNo = tradeNo == null ? "" : tradeNo;
        e.category = category == null ? "其他" : category;
        e.source = 0;
        return e;
    }

    static void testDedup() {
        section("A05/T10 通知先到：新增 1 笔，读屏只补全，不刷新新增时间");
        {
            Sim s = new Sim();
            AutoDedup.Event n = notifyEvent("n|wx|1000|1900|0", 1000L, 1900L, "示例咖啡", "", "其他");
            AutoDedup.Decision d1 = s.apply(n);
            check("notify NEW", Integer.valueOf(d1.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("rows=1", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            long ts0 = s.rows.get(0).ts;
            AutoDedup.Event sc = screenEvent("s|wx|1200|1900|0", 1200L, 1900L, "示例咖啡", "T-1001", "餐饮");
            AutoDedup.Decision d2 = s.apply(sc);
            check("screen ENRICH", Integer.valueOf(d2.action), Integer.valueOf(AutoDedup.ACTION_ENRICH));
            check("still 1 row", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("auto adds stays 1", Integer.valueOf(s.autoAdds), Integer.valueOf(1));
            check("ts not refreshed", Long.valueOf(s.rows.get(0).ts), Long.valueOf(ts0));
            check("merchant/category/tradeNo enriched", s.rows.get(0).merchant + "|"
                    + s.rows.get(0).category + "|" + s.rows.get(0).tradeNo, "示例咖啡|餐饮|T-1001");
            AutoDedup.Decision d3 = s.apply(notifyEvent("n|wx|1000|1900|0", 1000L, 1900L, "示例咖啡", "", "其他"));
            check("notify redelivery DUPLICATE", Integer.valueOf(d3.action), Integer.valueOf(AutoDedup.ACTION_DUPLICATE));
            AutoDedup.Decision d4 = s.apply(screenEvent("s|wx|1200|1900|0", 1200L, 1900L, "示例咖啡", "T-1001", "餐饮"));
            check("screen redelivery ENRICH/DUPLICATE no add",
                    Boolean.valueOf(s.rows.size() == 1 && s.autoAdds == 1), Boolean.TRUE);
            check("screen redelivery action", Integer.valueOf(d4.action),
                    Integer.valueOf(AutoDedup.ACTION_DUPLICATE));
        }

        section("A05/T10 读屏先到：新增 1 笔，通知不新增且不刷新时间");
        {
            Sim s = new Sim();
            AutoDedup.Event sc = screenEvent("s|wx|2000|2600|0", 2000L, 2600L, "示例超市", "", "购物");
            AutoDedup.Decision d1 = s.apply(sc);
            check("screen NEW", Integer.valueOf(d1.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            AutoDedup.Event n = notifyEvent("n|wx|2300|2600|0", 2300L, 2600L, "示例超市", "T-2002", "购物");
            AutoDedup.Decision d2 = s.apply(n);
            check("notify DUPLICATE/ENRICH", Boolean.valueOf(d2.action == AutoDedup.ACTION_DUPLICATE
                    || d2.action == AutoDedup.ACTION_ENRICH), Boolean.TRUE);
            check("1 row", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("ts stays screen-first", Long.valueOf(s.rows.get(0).ts), Long.valueOf(2000L));
            check("auto adds 1", Integer.valueOf(s.autoAdds), Integer.valueOf(1));
            check("tradeNo enriched from notify", s.rows.get(0).tradeNo, "T-2002");
        }

        section("A05/T10 并发/重投/补查同一事件只新增一次");
        {
            Sim s = new Sim();
            // 通知与结果页同时到达（串行化后的两种顺序都验证）
            AutoDedup.Event n = notifyEvent("n|wx|3000|880|0", 3000L, 880L, "", "", "其他");
            AutoDedup.Event sc = screenEvent("s|wx|3020|880|0", 3020L, 880L, "示例小店", "", "餐饮");
            s.apply(n);
            s.apply(sc);
            check("concurrent -> 1 row", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("merchant filled", s.rows.get(0).merchant, "示例小店");
            // 补查（同一通知身份，channel=补查，origin=通知）重投
            AutoDedup.Event bf = notifyEvent("n|wx|3000|880|0", 3000L, 880L, "", "", "其他");
            bf.channel = Diag.CH_BACKFILL;
            AutoDedup.Decision d = s.apply(bf);
            check("backfill duplicate", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_DUPLICATE));
            check("still 1 row", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("auto adds 1", Integer.valueOf(s.autoAdds), Integer.valueOf(1));
        }

        section("A05/T10 另一并发顺序：读屏先、通知后");
        {
            Sim s = new Sim();
            AutoDedup.Event sc = screenEvent("s|wx|4000|500|0", 4000L, 500L, "", "", "其他");
            AutoDedup.Event n = notifyEvent("n|wx|4010|500|0", 4010L, 500L, "示例早餐", "", "餐饮");
            s.apply(sc);
            AutoDedup.Decision d = s.apply(n);
            check("notify ENRICH", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_ENRICH));
            check("1 row", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("ts = screen first", Long.valueOf(s.rows.get(0).ts), Long.valueOf(4000L));
            check("merchant filled", s.rows.get(0).merchant, "示例早餐");
        }

        section("A05/T11 甲、乙店相隔 60 秒各 19 元：保留 2 笔");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|5000|1900|0", 5000L, 1900L, "甲店", "", "其他"));
            AutoDedup.Decision d = s.apply(notifyEvent("n|wx|65000|1900|0", 65000L, 1900L, "乙店", "", "其他"));
            check("second NEW", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("2 rows kept", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
            check("auto adds 2", Integer.valueOf(s.autoAdds), Integer.valueOf(2));
        }

        section("A05/T11 同店同额两个不同可靠交易标识：保留 2 笔");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|7000|1900|0", 7000L, 1900L, "示例便利店", "T-A", "购物"));
            AutoDedup.Decision d = s.apply(notifyEvent("n|wx|37000|1900|0", 37000L, 1900L, "示例便利店", "T-B", "购物"));
            check("different tradeNo NEW", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("2 rows kept", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
            // 同交易号重投 -> 重复
            AutoDedup.Decision dup = s.apply(notifyEvent("n|wx|37000|1900|0", 37000L, 1900L, "示例便利店", "T-B", "购物"));
            check("same tradeNo duplicate", Integer.valueOf(dup.action), Integer.valueOf(AutoDedup.ACTION_DUPLICATE));
            check("still 2", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
            // 同一事件身份但交易号冲突 -> 待确认，不静默合并/改写
            AutoDedup.Decision evConflict = s.apply(notifyEvent("n|wx|37000|1900|0", 37000L, 1900L, "示例便利店", "T-C", "购物"));
            check("same event diff tradeNo PENDING", Integer.valueOf(evConflict.action), Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("same event conflict reason", evConflict.reason, AutoDedup.R_SAME_EVENT_CONFLICT);
            check("still 2 after conflict", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
            // 同交易号但金额不同 -> 待确认，不合并
            AutoDedup.Decision conflict = s.apply(notifyEvent("n|wx|38000|2000|0", 38000L, 2000L, "示例便利店", "T-B", "购物"));
            check("tradeNo amount conflict PENDING", Integer.valueOf(conflict.action),
                    Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("pending reason", conflict.reason, AutoDedup.R_TRADE_CONFLICT);
            check("rows unchanged", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
        }

        section("A05/T11 同店同额同通道无交易号，第二次待确认");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|9000|1900|0", 9000L, 1900L, "示例面馆", "", "餐饮"));
            AutoDedup.Decision d = s.apply(notifyEvent("n|wx|30000|1900|0", 30000L, 1900L, "示例面馆", "", "餐饮"));
            check("same channel review", d.action, AutoDedup.ACTION_PENDING);
            check("one row until confirmed", s.rows.size(), 1);
            check("uncertain event retained", s.pendings.size(), 1);
        }

        section("A05/T11 不同明确商户跨通道同额：不得合并，进入待确认");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|10000|1900|0", 10000L, 1900L, "甲店", "", "其他"));
            AutoDedup.Event sc = screenEvent("s|wx|10100|1900|0", 10100L, 1900L, "乙店", "", "其他");
            AutoDedup.Decision d = s.apply(sc);
            check("merchant conflict PENDING", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("reason MERCHANT_CONFLICT", d.reason, AutoDedup.R_MERCHANT_CONFLICT);
            check("orig row not rewritten", s.rows.get(0).merchant, "甲店");
            check("rows still 1", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("pending recorded", Integer.valueOf(s.pendings.size()), Integer.valueOf(1));
        }

        section("A05/T11 跨通道多候选：无法确定 -> 待确认");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|11000|1900|0", 11000L, 1900L, "", "DEMO-A", "其他"));
            s.apply(notifyEvent("n|wx|11500|1900|0", 11500L, 1900L, "", "DEMO-B", "其他"));
            // 两个不同交易号证明是两笔；这里构造两个候选：通知 11000 与 11500 都在窗口内
            // 账户上已有 2 笔同额（同通道真实两笔）；读屏无商户 -> 命中两个 unknown 候选 -> 待确认
            AutoDedup.Event sc = screenEvent("s|wx|12000|1900|0", 12000L, 1900L, "", "", "其他");
            AutoDedup.Decision d = s.apply(sc);
            check("multi candidates PENDING", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("reason MULTI_CANDIDATE", d.reason, AutoDedup.R_MULTI_CANDIDATE);
            check("no new row", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
        }

        section("A05 跨通道唯一候选且一方无商户：自动补全/去重");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|13000|600|0", 13000L, 600L, "", "", "其他"));
            AutoDedup.Event sc = screenEvent("s|wx|13100|600|0", 13100L, 600L, "示例奶茶", "", "餐饮");
            AutoDedup.Decision d = s.apply(sc);
            check("unique unknown candidate ENRICH", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_ENRICH));
            check("still 1", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("merchant filled", s.rows.get(0).merchant, "示例奶茶");
            check("category filled", s.rows.get(0).category, "餐饮");
        }

        section("A05 已存在同额同向但不同商户（同通道）：不误合并");
        {
            Sim s = new Sim();
            s.apply(notifyEvent("n|wx|14000|1900|0", 14000L, 1900L, "甲店", "", "其他"));
            AutoDedup.Decision d = s.apply(notifyEvent("n|wx|14500|1900|0", 14500L, 1900L, "乙店", "", "其他"));
            check("same channel diff merchant NEW", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("2 rows", Integer.valueOf(s.rows.size()), Integer.valueOf(2));
        }

        section("A05 旧“跨应用去重”开关：微信+银行同额同商户只作待确认，不静默合并；关闭则各记一笔");
        {
            Sim s = new Sim();
            AutoDedup.Event wx = notifyEvent("n|wx|15000|1900|0", 15000L, 1900L, "示例超市", "", "购物");
            s.apply(wx);
            AutoDedup.Event bank = notifyEvent("n|bank|15500|1900|0", 15500L, 1900L, "示例超市", "", "购物");
            bank.pkg = "com.icbc";
            bank.appCat = Diag.APP_BANK;
            AutoDedup.Decision d = s.apply(bank);
            check("cross app candidate PENDING", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("cross app reason", d.reason, AutoDedup.R_CROSS_APP);
            check("cross app no silent merge", Integer.valueOf(s.rows.size()), Integer.valueOf(1));
            check("cross app pending recorded", Integer.valueOf(s.pendings.size()), Integer.valueOf(1));
            // 关闭开关：同一份数据各自保留为新账
            Sim s2 = new Sim();
            s2.apply(wx);
            AutoDedup.Event bank2 = notifyEvent("n|bank|15500|1900|0", 15500L, 1900L, "示例超市", "", "购物");
            bank2.pkg = "com.icbc";
            bank2.appCat = Diag.APP_BANK;
            bank2.crossAppDedup = false;
            AutoDedup.Decision d2 = s2.apply(bank2);
            check("cross app disabled NEW", Integer.valueOf(d2.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("cross app disabled 2 rows", Integer.valueOf(s2.rows.size()), Integer.valueOf(2));
            // 不同明确商户跨应用：不得仅凭同额合并，也不误报待确认
            Sim s3 = new Sim();
            s3.apply(notifyEvent("n|wx|16000|1900|0", 16000L, 1900L, "甲店", "", "其他"));
            AutoDedup.Event bank3 = notifyEvent("n|bank|16500|1900|0", 16500L, 1900L, "乙店", "", "其他");
            bank3.pkg = "com.icbc";
            bank3.appCat = Diag.APP_BANK;
            AutoDedup.Decision d3 = s3.apply(bank3);
            check("cross app diff merchant NEW", Integer.valueOf(d3.action), Integer.valueOf(AutoDedup.ACTION_NEW));
            check("cross app diff merchant 2 rows", Integer.valueOf(s3.rows.size()), Integer.valueOf(2));
            // 同钱包时间戳不同可能是通知更新
            Sim s4 = new Sim();
            s4.apply(notifyEvent("n|wx|17000|1900|0", 17000L, 1900L, "示例面馆", "", "餐饮"));
            AutoDedup.Decision d4 = s4.apply(notifyEvent("n|wx|17500|1900|0", 17500L, 1900L, "示例面馆", "", "餐饮"));
            check("same app timestamp changed", d4.action, AutoDedup.ACTION_PENDING);
            check("same app one booked", s4.rows.size(), 1);
        }

        section("A07 无效/零金额事件：不写零元账、不猜测，转待确认");
        {
            Sim s = new Sim();
            AutoDedup.Decision d = s.apply(notifyEvent("n|wx|18000|0|0", 18000L, 0L, "示例", "", "其他"));
            check("zero cents PENDING", Integer.valueOf(d.action), Integer.valueOf(AutoDedup.ACTION_PENDING));
            check("zero cents reason INVALID", d.reason, AutoDedup.R_INVALID);
            check("zero cents no row written", Integer.valueOf(s.rows.size()), Integer.valueOf(0));
        }
    }

    // ======================= Diag =======================

    static void testDiag() {
        section("A02 诊断环形缓冲（最多 100 条）与脱敏");
        Diag.Ring ring = new Diag.Ring();
        for (int i = 0; i < 120; i++) {
            ring.add(Diag.entry(1000L + i, Diag.CH_NOTIFY, Diag.APP_WECHAT, Diag.ADDED, 0, "C" + (100000 + i)));
        }
        List<Diag.Entry> got = ring.newestFirst(200);
        check("ring size 100", Integer.valueOf(ring.size()), Integer.valueOf(100));
        check("newest first", Integer.valueOf(got.size()), Integer.valueOf(100));
        check("newest is 119", Long.valueOf(got.get(0).ts), Long.valueOf(1119L));
        check("oldest kept is 20", Long.valueOf(got.get(99).ts), Long.valueOf(1020L));
        ring.clear();
        check("clear ring", Integer.valueOf(ring.size()), Integer.valueOf(0));

        Diag.Entry bad = Diag.entry(1234567890123L, "通知\n正文：支付成功 ¥19 商户 账号 1234",
                "商户名", "支付成功 ¥19 商户 账号 1234", 999, "bad corr!");
        check("channel whitelist fallback", bad.channel, Diag.CH_SERVICE);
        check("appCat whitelist fallback", bad.appCat, Diag.APP_OTHER);
        check("code whitelist -> UNDETERMINED", bad.code, Diag.UNDETERMINED);
        check("label is 原因未定", bad.label(), "原因未定");
        check("retry clamped", Integer.valueOf(bad.retry), Integer.valueOf(99));
        checkTrue("corr regenerated valid", Diag.safeCorr(bad.corr));
        checkFalse("no raw content in entry", (bad.channel + bad.appCat + bad.code + bad.label())
                .contains("1234") || (bad.channel + bad.appCat + bad.code).contains("¥"));
        check("unknown code -> UNDETERMINED", Diag.safeCode("系统支付保护已拦截"), Diag.UNDETERMINED);
        check("unknown code label", Diag.label("系统支付保护已拦截"), "原因未定");

        check("appCat wechat", Diag.appCategory("com.tencent.mm"), Diag.APP_WECHAT);
        check("appCat alipay", Diag.appCategory("com.eg.android.AlipayGphone"), Diag.APP_ALIPAY);
        check("appCat shopping", Diag.appCategory("com.taobao.taobao"), Diag.APP_SHOPPING);
        check("appCat bank", Diag.appCategory("com.icbc"), Diag.APP_BANK);
        check("appCat self", Diag.appCategory("com.dsh.autoledger"), Diag.APP_SELF);
        check("appCat system", Diag.appCategory("com.android.systemui"), Diag.APP_SYSTEM);
        check("appCat other", Diag.appCategory("com.example.chat"), Diag.APP_OTHER);
        check("appCat empty", Diag.appCategory(""), Diag.APP_OTHER);

        // 交付单 A02 列出的各类事件都必须有固定原因码/文案
        String[] codes = {Diag.SERVICE_CONNECTED, Diag.SERVICE_DISCONNECTED, Diag.REBIND_REQUEST,
                Diag.REBIND_SUCCESS, Diag.WINDOW_UNREADABLE, Diag.SUCCESS_SIGNAL_INSUFFICIENT,
                Diag.AMOUNT_UNRECOGNIZED, Diag.RETRY_CANCELLED, Diag.RETRY_EXHAUSTED, Diag.RULE_MISS,
                Diag.ENRICHED, Diag.SUSPECT_DUPLICATE, Diag.PENDING, Diag.WRITE_FAILED, Diag.ADDED,
                Diag.UNDETERMINED};
        boolean allBound = true;
        for (String c : codes) {
            String label = Diag.label(c);
            if (label == null || label.isEmpty() || "原因未定".equals(label) && !Diag.UNDETERMINED.equals(c)) {
                allBound = false;
            }
        }
        checkTrue("all required codes have distinct labels", allBound);
        check("label ADDED", Diag.label(Diag.ADDED), "新增成功");
        check("label PENDING", Diag.label(Diag.PENDING), "待确认");
        check("label WRITE_FAILED", Diag.label(Diag.WRITE_FAILED), "写入失败");
        check("label ENRICHED", Diag.label(Diag.ENRICHED), "已补全");
        check("label AMOUNT_UNRECOGNIZED", Diag.label(Diag.AMOUNT_UNRECOGNIZED), "金额未识别");
        check("label RULE_MISS", Diag.label(Diag.RULE_MISS), "未命中规则");
        check("label SUCCESS_SIGNAL_INSUFFICIENT", Diag.label(Diag.SUCCESS_SIGNAL_INSUFFICIENT), "成功页信号不足");
        check("label WINDOW_UNREADABLE", Diag.label(Diag.WINDOW_UNREADABLE), "窗口不可读");
        check("label CANDIDATE", Diag.label(Diag.CANDIDATE), "支付候选通知");
        check("label SUCCESS_PAGE", Diag.label(Diag.SUCCESS_PAGE), "已确认支付成功页");
        check("label A11Y_UNBIND", Diag.label(Diag.A11Y_UNBIND), "读屏服务解绑（等待复核）");
        check("label PENDING_RESOLVED_NEW", Diag.label(Diag.PENDING_RESOLVED_NEW), "待确认保留为新账");
        check("label PENDING_RESOLVED_LINK", Diag.label(Diag.PENDING_RESOLVED_LINK), "待确认关联已有账");
        check("time format full", Boolean.valueOf(Diag.time(1234567890123L)
                .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")), Boolean.TRUE);
        check("time 0 -> empty", Diag.time(0), "");
        check("newCorr 8 chars", Integer.valueOf(Diag.newCorr().length()), Integer.valueOf(8));
    }

    // ======================= AutoStatus =======================

    static void testStatus() {
        section("A01 运行状态文案（真实时间/暂无记录/待确认/不实文案已删除）");
        check("none time", AutoStatus.timeOrNone(0), "暂无记录");
        check("time format", Boolean.valueOf(AutoStatus.timeOrNone(1234567890123L)
                .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")), Boolean.TRUE);
        check("result none", AutoStatus.resultWithTime("", 0), "暂无记录");
        check("result added", AutoStatus.resultWithTime(Diag.ADDED, 1234567890123L).startsWith("新增成功 · 20"),
                Boolean.TRUE);
        check("result amount unrecognized", AutoStatus.resultWithTime(Diag.AMOUNT_UNRECOGNIZED, 1234567890123L)
                .startsWith("金额未识别 · "), Boolean.TRUE);
        check("result unknown -> 原因未定", AutoStatus.resultLabel("随便写"), "原因未定");
        check("conn none", AutoStatus.connWithTime(0, "通知断开"), "暂无记录");
        check("conn text", AutoStatus.connWithTime(1234567890123L, "通知断开").endsWith(" · 通知断开"), Boolean.TRUE);
        check("auto add none", AutoStatus.autoAddWithTime(0, "通知"), "暂无记录");
        check("auto add channel", AutoStatus.autoAddWithTime(1234567890123L, "通知").endsWith(" · 通知"), Boolean.TRUE);
        check("listener unknown = 待确认", AutoStatus.listenerStateText(AutoStatus.STATE_UNKNOWN), "待确认");
        check("a11y unknown = 待确认", AutoStatus.a11yStateText(AutoStatus.STATE_UNKNOWN), "待确认");
        check("listener connected", AutoStatus.listenerStateText(AutoStatus.STATE_CONNECTED), "已连接");
        check("listener disconnected", AutoStatus.listenerStateText(AutoStatus.STATE_DISCONNECTED), "未连接");

        String h1 = AutoStatus.listenerHint(false, AutoStatus.STATE_UNKNOWN);
        checkTrue("未授权提示含未授权与设置入口", h1.contains("未授权") && h1.contains("通知读取权限"));
        String h2 = AutoStatus.listenerHint(true, AutoStatus.STATE_DISCONNECTED);
        checkTrue("已授权未连接提示可能漏记", h2.contains("可能漏记"));
        String h3 = AutoStatus.listenerHint(true, AutoStatus.STATE_UNKNOWN);
        checkTrue("未初始化提示待确认", h3.contains("待确认"));
        check("已连接无提示", AutoStatus.listenerHint(true, AutoStatus.STATE_CONNECTED), "");
        String a1 = AutoStatus.a11yHint(true, AutoStatus.STATE_DISCONNECTED);
        checkTrue("无障碍已开未连接提示", a1.contains("未连接"));
        String a2 = AutoStatus.a11yHint(false, AutoStatus.STATE_UNKNOWN);
        checkTrue("无障碍未开提示通知通道可独立", a2.contains("通知通道仍可独立"));
        String all = h1 + h2 + h3 + a1 + a2 + AutoStatus.listenerHint(true, AutoStatus.STATE_DISCONNECTED);
        checkFalse("不实文案“读屏只能补全商户”已删除", all.contains("只能补全商户") || all.contains("只能补全"));
    }

    // ======================= RetryPolicy =======================

    static RetryPolicy.Observation obs(long now, int kind, long cents, String merchant, int windowId,
                                       boolean targetApp, boolean locked, boolean connected, boolean newPage,
                                       String key) {
        RetryPolicy.Observation o = new RetryPolicy.Observation();
        o.now = now;
        o.pageKind = kind;
        o.cents = cents;
        o.merchant = merchant == null ? "" : merchant;
        o.windowId = windowId;
        o.pkg = "com.tencent.mm";
        o.targetApp = targetApp;
        o.locked = locked;
        o.serviceConnected = connected;
        o.newPage = newPage;
        o.pageKey = key;
        return o;
    }

    static void testRetry() {
        section("A04/T08 页面分类：只在已确认支付成功页启动重试");
        check("empty", Integer.valueOf(RetryPolicy.classify(new ArrayList<String>())),
                Integer.valueOf(RetryPolicy.PAGE_EMPTY));
        check("other/browsing", Integer.valueOf(RetryPolicy.classify(Arrays.asList("微信", "聊天", "示例联系人"))),
                Integer.valueOf(RetryPolicy.PAGE_OTHER));
        check("password page", Integer.valueOf(RetryPolicy.classify(Arrays.asList("支付", "请输入支付密码", "安全键盘"))),
                Integer.valueOf(RetryPolicy.PAGE_PASSWORD));
        check("captcha page", Integer.valueOf(RetryPolicy.classify(Arrays.asList("支付", "请输入验证码", "获取验证码"))),
                Integer.valueOf(RetryPolicy.PAGE_CAPTCHA));
        check("pending page", Integer.valueOf(RetryPolicy.classify(Arrays.asList("待支付", "金额 ¥19.00", "立即支付"))),
                Integer.valueOf(RetryPolicy.PAGE_PENDING));
        check("failed page", Integer.valueOf(RetryPolicy.classify(Arrays.asList("支付失败", "金额 ¥19.00"))),
                Integer.valueOf(RetryPolicy.PAGE_FAILED));
        check("cancelled page", Integer.valueOf(RetryPolicy.classify(Arrays.asList("已取消", "支付金额 ¥19.00"))),
                Integer.valueOf(RetryPolicy.PAGE_CANCELLED));
        check("old order detail (even with 支付成功)", Integer.valueOf(RetryPolicy.classify(Arrays.asList(
                        "账单详情", "支付成功", "¥19.00", "交易单号", "4200001234567890"))),
                Integer.valueOf(RetryPolicy.PAGE_ORDER_DETAIL));
        check("result page with 查看账单详情 button", Integer.valueOf(RetryPolicy.classify(Arrays.asList(
                        "支付成功", "¥19.00", "示例超市", "查看账单详情", "完成"))),
                Integer.valueOf(RetryPolicy.PAGE_SUCCESS));
        check("success result page", Integer.valueOf(RetryPolicy.classify(Arrays.asList(
                        "支付成功", "¥19.00", "示例超市", "完成"))),
                Integer.valueOf(RetryPolicy.PAGE_SUCCESS));
        check("refund success not payment result", Integer.valueOf(RetryPolicy.classify(Arrays.asList(
                        "退款成功", "¥19.00", "示例超市"))),
                Integer.valueOf(RetryPolicy.PAGE_OTHER));
        checkTrue("only success page allowed", RetryPolicy.retryAllowed(RetryPolicy.PAGE_SUCCESS));
        checkFalse("password not allowed", RetryPolicy.retryAllowed(RetryPolicy.PAGE_PASSWORD));
        checkFalse("order detail not allowed", RetryPolicy.retryAllowed(RetryPolicy.PAGE_ORDER_DETAIL));
        checkFalse("empty not allowed", RetryPolicy.retryAllowed(RetryPolicy.PAGE_EMPTY));
        checkFalse("other app not allowed", RetryPolicy.retryAllowed(RetryPolicy.PAGE_OTHER));

        section("A04/T07 金额延迟 500ms + 20 个事件风暴：单任务，最多追加 3 次，最终 1 笔");
        {
            RetryPolicy.Session s = new RetryPolicy.Session();
            String key = "wx|1|0";
            RetryPolicy.Result r0 = RetryPolicy.observe(s, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 1,
                    true, false, true, false, key));
            check("started", Integer.valueOf(r0.step), Integer.valueOf(RetryPolicy.STEP_STARTED));
            check("retries 0", Integer.valueOf(s.retries), Integer.valueOf(0));
            check("pageStart=0", Long.valueOf(s.pageStartTs), Long.valueOf(0L));
            checkTrue("active", s.active);
            int waitCount = 0;
            int retryDue = 0;
            for (int i = 1; i <= 20; i++) {
                long t = i * 10L; // 10..200ms 事件风暴
                RetryPolicy.Result rr = RetryPolicy.observe(s, obs(t, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 1,
                        true, false, true, false, key));
                if (rr.step == RetryPolicy.STEP_WAIT) waitCount++;
            }
            check("storm events WAIT (not reset)", Integer.valueOf(waitCount), Integer.valueOf(20));
            check("still one task/retries 0", Integer.valueOf(s.retries), Integer.valueOf(0));
            RetryPolicy.Result r250 = RetryPolicy.observe(s, obs(250, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 1,
                    true, false, true, false, key));
            check("retry 1 due at 250", Integer.valueOf(r250.step), Integer.valueOf(RetryPolicy.STEP_RETRY_DUE));
            check("retries=1", Integer.valueOf(r250.retries), Integer.valueOf(1));
            RetryPolicy.Result after250 = RetryPolicy.observe(s, obs(251, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 1,
                    true, false, true, false, key));
            check("still missing -> wait", Integer.valueOf(after250.step), Integer.valueOf(RetryPolicy.STEP_WAIT));
            RetryPolicy.Result ok = RetryPolicy.observe(s, obs(500, RetryPolicy.PAGE_SUCCESS, 1900, "示例超市", 1,
                    true, false, true, false, key));
            check("amount at 500 -> success", Integer.valueOf(ok.step), Integer.valueOf(RetryPolicy.STEP_SUCCESS));
            check("success keeps original pageStart", Long.valueOf(ok.pageStartTs), Long.valueOf(0L));
            check("retry count 1", Integer.valueOf(ok.retries), Integer.valueOf(1));
            checkFalse("active after success", s.active);
            // 成功后同页风暴不再开新任务（冷却）
            RetryPolicy.Result after = RetryPolicy.observe(s, obs(600, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 1,
                    true, false, true, false, key));
            check("same page after success no restart", Integer.valueOf(after.step), Integer.valueOf(RetryPolicy.STEP_NONE));
            checkFalse("not active again", s.active);
        }

        section("A04/T07 金额延迟到 600ms 才出现：250ms 重试一次，600ms 成功");
        {
            RetryPolicy.Session s = new RetryPolicy.Session();
            String key = "wx|2|0";
            RetryPolicy.observe(s, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 2, true, false, true, false, key));
            RetryPolicy.Result r = RetryPolicy.observe(s, obs(250, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 2,
                    true, false, true, false, key));
            check("retry due 1", Integer.valueOf(r.step), Integer.valueOf(RetryPolicy.STEP_RETRY_DUE));
            RetryPolicy.Result r2 = RetryPolicy.observe(s, obs(260, RetryPolicy.PAGE_SUCCESS, 0, "示例超市", 2,
                    true, false, true, false, key));
            check("re-observe after retry wait", Integer.valueOf(r2.step), Integer.valueOf(RetryPolicy.STEP_WAIT));
            RetryPolicy.Result ok = RetryPolicy.observe(s, obs(600, RetryPolicy.PAGE_SUCCESS, 1900, "示例超市", 2,
                    true, false, true, false, key));
            check("success at 600", Integer.valueOf(ok.step), Integer.valueOf(RetryPolicy.STEP_SUCCESS));
            check("retry count 1", Integer.valueOf(ok.retries), Integer.valueOf(1));
        }

        section("A04/T09 缺金额后切应用/锁屏/进入下一笔/持续缺金额");
        {
            // 离开目标应用
            RetryPolicy.Session s = new RetryPolicy.Session();
            String key = "wx|3|0";
            RetryPolicy.observe(s, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 3, true, false, true, false, key));
            RetryPolicy.Result r = RetryPolicy.observe(s, obs(100, RetryPolicy.PAGE_SUCCESS, 0, "示例", 3,
                    false, false, true, false, key));
            check("left app cancel", Integer.valueOf(r.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            check("reason LEFT_APP", r.reason, RetryPolicy.STOP_LEFT_APP);
            // 锁屏
            RetryPolicy.Session s2 = new RetryPolicy.Session();
            RetryPolicy.observe(s2, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 4, true, false, true, false, "wx|4|0"));
            RetryPolicy.Result r2 = RetryPolicy.observe(s2, obs(100, RetryPolicy.PAGE_SUCCESS, 0, "示例", 4,
                    true, true, true, false, "wx|4|0"));
            check("locked cancel", Integer.valueOf(r2.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            check("reason LOCKED", r2.reason, RetryPolicy.STOP_LOCKED);
            // 服务断开
            RetryPolicy.Session s3 = new RetryPolicy.Session();
            RetryPolicy.observe(s3, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 5, true, false, true, false, "wx|5|0"));
            RetryPolicy.Result r3 = RetryPolicy.observe(s3, obs(100, RetryPolicy.PAGE_SUCCESS, 0, "示例", 5,
                    true, false, false, false, "wx|5|0"));
            check("disconnected cancel", Integer.valueOf(r3.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            check("reason DISCONNECTED", r3.reason, RetryPolicy.STOP_DISCONNECTED);
            // 进入下一笔（新窗口）
            RetryPolicy.Session s4 = new RetryPolicy.Session();
            RetryPolicy.observe(s4, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 6, true, false, true, false, "wx|6|0"));
            RetryPolicy.Result r4 = RetryPolicy.observe(s4, obs(500, RetryPolicy.PAGE_SUCCESS, 0, "示例", 6,
                    true, false, true, true, "wx|6|0"));
            check("new page cancel old", Integer.valueOf(r4.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            check("reason PAGE_SWITCH", r4.reason, RetryPolicy.STOP_PAGE_SWITCH);
            // 切到非成功页
            RetryPolicy.Session s5 = new RetryPolicy.Session();
            RetryPolicy.observe(s5, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 7, true, false, true, false, "wx|7|0"));
            RetryPolicy.Result r5 = RetryPolicy.observe(s5, obs(100, RetryPolicy.PAGE_PENDING, 0, "示例", 7,
                    true, false, true, false, "wx|7|0"));
            check("non success page cancel", Integer.valueOf(r5.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            // 不同商户（同窗口新一笔）
            RetryPolicy.Session s6 = new RetryPolicy.Session();
            RetryPolicy.observe(s6, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "甲店", 8, true, false, true, false, "wx|8|0"));
            RetryPolicy.Result r6 = RetryPolicy.observe(s6, obs(400, RetryPolicy.PAGE_SUCCESS, 0, "乙店", 8,
                    true, false, true, false, "wx|8|0"));
            check("merchant switched -> page switch cancel", Integer.valueOf(r6.step), Integer.valueOf(RetryPolicy.STEP_CANCELLED));
            check("reason PAGE_SWITCH (merchant)", r6.reason, RetryPolicy.STOP_PAGE_SWITCH);
        }

        section("A04/T09 持续缺金额：耗尽只记原因，不猜测写账；同页不再重开");
        {
            RetryPolicy.Session s = new RetryPolicy.Session();
            String key = "wx|9|0";
            RetryPolicy.observe(s, obs(0, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9, true, false, true, false, key));
            RetryPolicy.Result a = RetryPolicy.observe(s, obs(250, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("attempt 1", Integer.valueOf(a.step), Integer.valueOf(RetryPolicy.STEP_RETRY_DUE));
            check("attempts 1", Integer.valueOf(a.retries), Integer.valueOf(1));
            RetryPolicy.Result a1 = RetryPolicy.observe(s, obs(251, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("after 1 still missing wait", Integer.valueOf(a1.step), Integer.valueOf(RetryPolicy.STEP_WAIT));
            RetryPolicy.Result b = RetryPolicy.observe(s, obs(600, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("attempt 2", Integer.valueOf(b.step), Integer.valueOf(RetryPolicy.STEP_RETRY_DUE));
            check("attempts 2", Integer.valueOf(b.retries), Integer.valueOf(2));
            RetryPolicy.Result c = RetryPolicy.observe(s, obs(1200, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("attempt 3", Integer.valueOf(c.step), Integer.valueOf(RetryPolicy.STEP_RETRY_DUE));
            check("attempts 3", Integer.valueOf(c.retries), Integer.valueOf(3));
            RetryPolicy.Result ex = RetryPolicy.observe(s, obs(1201, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("exhausted after 3 retries", Integer.valueOf(ex.step), Integer.valueOf(RetryPolicy.STEP_EXHAUSTED));
            check("exhausted retries=3", Integer.valueOf(ex.retries), Integer.valueOf(3));
            checkFalse("not active", s.active);
            // 同页事件风暴：不再开任务（即使超过 15s）
            RetryPolicy.Result late = RetryPolicy.observe(s, obs(30000, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, key));
            check("same exhausted page never restarts", Integer.valueOf(late.step), Integer.valueOf(RetryPolicy.STEP_NONE));
            checkFalse("still not active", s.active);
            // 新页（新 key）可以重新开始
            RetryPolicy.Result fresh = RetryPolicy.observe(s, obs(31000, RetryPolicy.PAGE_SUCCESS, 0, "示例", 9,
                    true, false, true, false, "wx|9|31000"));
            check("new page can start", Integer.valueOf(fresh.step), Integer.valueOf(RetryPolicy.STEP_STARTED));
        }
    }

    // ======================= A11yAlertLogic =======================

    static void testA11y() {
        section("A08/T18 首次未开、暂时解绑、读取不到状态都不误报");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            int e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
            check("first never on -> EV_FIRST_NOT_ON", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_FIRST_NOT_ON));
            checkFalse("no pending", s.pending());
            checkFalse("canAttempt false", A11yAlertLogic.canAttempt(s, 100));
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_UNKNOWN, 200);
            check("unknown -> EV_UNKNOWN", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_UNKNOWN));
            checkFalse("unknown no pending", s.pending());
            e = A11yAlertLogic.onConnected(s, 300);
            check("service connected sets wasOn", Boolean.valueOf(s.wasOn), Boolean.TRUE);
            check("onConnected first -> EV_NONE", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_NONE));
            // 暂时解绑但设置里仍开启
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_ON, 400);
            check("still ON -> no episode", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_NONE));
            checkFalse("no pending", s.pending());
        }

        section("A08/T16 曾开启 -> 确认关闭：建立 episode，只投递一条，受阻不标送达");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s, 0);
            int e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 1000);
            check("detected", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_DETECTED));
            checkTrue("pending", s.pending());
            checkTrue("corr generated", Diag.safeCorr(s.corr));
            checkTrue("canAttempt", A11yAlertLogic.canAttempt(s, 1000));
            // 发通知权限未授予
            A11yAlertLogic.onBlocked(s, A11yAlertLogic.BLOCK_NO_PERM, 1000);
            checkFalse("blocked not delivered", s.delivered);
            check("block kept", s.lastBlock, A11yAlertLogic.BLOCK_NO_PERM);
            checkFalse("no attempt yet", A11yAlertLogic.canAttempt(s, 1500));
            checkTrue("can retry after gap", A11yAlertLogic.canAttempt(s, 4500));
            // 重复核对（同一关闭）不会丢状态
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 4600);
            check("still pending", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_NEED_DELIVERY));
            // 权限恢复 -> 投递；notify() 后活动通知未核对到 -> 不标送达
            A11yAlertLogic.onAttempted(s, false, 4600);
            checkFalse("unverified not delivered", s.delivered);
            check("attempts=1", Integer.valueOf(s.attempts), Integer.valueOf(1));
            check("block NOT_VERIFIED", s.lastBlock, A11yAlertLogic.BLOCK_NOT_VERIFIED);
            checkFalse("canAttempt within unverified gap", A11yAlertLogic.canAttempt(s, 5000));
            checkTrue("canAttempt after gap", A11yAlertLogic.canAttempt(s, 8000));
            // 再次尝试并核对到活动通知 -> 送达
            A11yAlertLogic.onAttempted(s, true, 8000);
            checkTrue("delivered after verified", s.delivered);
            checkFalse("not pending after delivered", s.pending());
            checkFalse("no more attempts", A11yAlertLogic.canAttempt(s, 20000));
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 20000);
            check("same off -> already delivered", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_ALREADY_DELIVERED));
            check("still one episode", Boolean.valueOf(s.delivered && s.attempts == 2), Boolean.TRUE);
        }

        section("A08/T17 阻断：无权限/应用总开关/渠道关闭都不算送达；恢复后补发一次");
        {
            String[] blocks = {A11yAlertLogic.BLOCK_NO_PERM, A11yAlertLogic.BLOCK_APP_OFF,
                    A11yAlertLogic.BLOCK_CHANNEL_OFF};
            for (String b : blocks) {
                A11yAlertLogic.State s = new A11yAlertLogic.State();
                A11yAlertLogic.onConnected(s, 0);
                A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
                A11yAlertLogic.onBlocked(s, b, 100);
                check("blocked " + b + " not delivered", Boolean.valueOf(s.delivered), Boolean.FALSE);
                checkTrue("blocked " + b + " pending", s.pending());
                checkTrue("blocked " + b + " has text", A11yAlertLogic.blockText(b).length() > 5);
                checkTrue("blocked " + b + " diag code", A11yAlertLogic.blockDiagCode(b).startsWith("A11Y_NOTIFY_BLOCKED"));
                // 权限恢复（间隔足够）：再尝试，核对到活动通知 -> 只补发一次
                checkTrue("can attempt after gap " + b, A11yAlertLogic.canAttempt(s, 5000));
                A11yAlertLogic.onAttempted(s, true, 5000);
                checkTrue("delivered " + b, s.delivered);
                checkFalse("no repeat " + b, A11yAlertLogic.canAttempt(s, 9000));
            }
        }

        section("A08/T18 恢复后撤销并复位；再次关闭可再发；回前台不重复");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s, 0);
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
            A11yAlertLogic.onAttempted(s, true, 100);
            checkTrue("delivered", s.delivered);
            int e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_ON, 500);
            check("restore -> EV_RESTORED", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_RESTORED));
            checkFalse("delivered reset", s.delivered);
            checkFalse("off reset", s.off);
            checkTrue("wasOn kept", s.wasOn);
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 900);
            check("close again -> EV_DETECTED", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_DETECTED));
            checkTrue("new pending", s.pending());
            // 服务重连（说明无障碍开启）也会复位未送达的旧 episode
            e = A11yAlertLogic.onConnected(s, 1000);
            check("service reconnect -> EV_RESTORED", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_RESTORED));
            checkFalse("reset after reconnect", s.off || s.delivered || s.pending());
            // 回前台重复核对：已送达不再尝试
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 1100);
            A11yAlertLogic.onAttempted(s, true, 1100);
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 1500);
            check("already delivered on resume", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_ALREADY_DELIVERED));
            checkFalse("no duplicate attempts", A11yAlertLogic.canAttempt(s, 1500));
        }

        section("A08/T17 用户关闭提醒开关：撤销并抑制当前 episode，不补发；恢复后再关可再发");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s, 0);
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
            A11yAlertLogic.onAttempted(s, true, 100);
            int e = A11yAlertLogic.onAlertSwitch(s, false, 200);
            check("switch off -> suppressed", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_SUPPRESSED));
            checkFalse("delivered cleared", s.delivered);
            checkFalse("not pending", s.pending());
            checkFalse("no attempt", A11yAlertLogic.canAttempt(s, 5000));
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 300);
            check("still off after switch off -> suppressed", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_SUPPRESSED));
            e = A11yAlertLogic.onAlertSwitch(s, true, 400);
            check("switch on while still off does not re-arm old close", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_NONE));
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 500);
            check("still suppressed after switch on", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_SUPPRESSED));
            checkFalse("no补发", s.pending());
            // 重新开启无障碍后复位；再次关闭可再发
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_ON, 600);
            e = A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 700);
            check("after restore close again -> DETECTED", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_DETECTED));
            checkTrue("pending again", s.pending());
            // 关闭提醒开关而尚未投递（首次关闭场景）：也不补发
            A11yAlertLogic.State s2 = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s2, 0);
            A11yAlertLogic.onAlertSwitch(s2, false, 50);
            e = A11yAlertLogic.onObserved(s2, A11yAlertLogic.OBS_OFF, 100);
            check("off while alert disabled -> suppressed", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_SUPPRESSED));
            checkFalse("no pending while alert disabled", s2.pending());
            A11yAlertLogic.onAlertSwitch(s2, true, 200);
            e = A11yAlertLogic.onObserved(s2, A11yAlertLogic.OBS_OFF, 300);
            check("enable switch later does not replay old close", Integer.valueOf(e), Integer.valueOf(A11yAlertLogic.EV_SUPPRESSED));
        }

        section("A08 有限尝试次数：多次未确认送达后停止，不无限重试");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s, 0);
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
            long t = 100;
            for (int i = 0; i < A11yAlertLogic.MAX_ATTEMPTS; i++) {
                checkTrue("attempt " + i + " allowed", A11yAlertLogic.canAttempt(s, t));
                A11yAlertLogic.onAttempted(s, false, t);
                t += A11yAlertLogic.UNVERIFIED_RETRY_GAP_MS + 10;
            }
            check("attempts=max", Integer.valueOf(s.attempts), Integer.valueOf(A11yAlertLogic.MAX_ATTEMPTS));
            checkFalse("not delivered", s.delivered);
            checkFalse("no more attempts", A11yAlertLogic.canAttempt(s, t + 60000));
            checkTrue("exhausted flag", A11yAlertLogic.attemptsExhausted(s));
            checkFalse("still not delivered", s.delivered);
        }

        section("A08 同一关闭的关联号贯穿：检测 -> 受阻 -> 请求 -> 未确认 -> 送达");
        {
            A11yAlertLogic.State s = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s, 0);
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 100);
            String c = s.corr;
            checkTrue("detected corr valid", Diag.safeCorr(c));
            A11yAlertLogic.onBlocked(s, A11yAlertLogic.BLOCK_NO_PERM, 100);
            check("corr kept on block", s.corr, c);
            A11yAlertLogic.onObserved(s, A11yAlertLogic.OBS_OFF, 4000);
            A11yAlertLogic.onAttempted(s, false, 4000);
            check("corr kept on unverified attempt", s.corr, c);
            A11yAlertLogic.onAttempted(s, true, 7000);
            check("corr kept on delivered", s.corr, c);
            checkTrue("delivered with same corr", s.delivered);
            check("one episode only", Integer.valueOf(s.attempts), Integer.valueOf(2));
            // onUnbind 预生成的关联号在确认关闭时沿用（串起解绑 -> 检测 -> 投递）
            A11yAlertLogic.State s2 = new A11yAlertLogic.State();
            A11yAlertLogic.onConnected(s2, 0);
            s2.corr = "PRE23456";
            A11yAlertLogic.onObserved(s2, A11yAlertLogic.OBS_OFF, 100);
            check("pre-generated unbind corr reused on detect", s2.corr, "PRE23456");
        }
    }

    // ======================= BudgetAlertLogic =======================

    static void testBudget() {
        section("A11/T26 六组虚构数据（月预算 ¥1,000.00）");
        // 收入 600 / 支出 1200 -> 余 400
        BudgetAlertLogic.Step s1 = BudgetAlertLogic.evaluate(100000, 60000, 120000, false);
        check("row1 balance", Long.valueOf(s1.balance), Long.valueOf(-60000));
        check("row1 remaining", Long.valueOf(s1.remaining), Long.valueOf(40000));
        check("row1 not over", Boolean.valueOf(s1.over), Boolean.FALSE);
        check("row1 action NONE", Integer.valueOf(s1.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        check("row1 remainingText", BalanceMath.remainingText(100000, s1.balance), "剩余 ¥400.00");
        // 收入 1200 / 支出 600 -> 余 1600（正结余不封顶）
        BudgetAlertLogic.Step s2 = BudgetAlertLogic.evaluate(100000, 120000, 60000, false);
        check("row2 remaining", Long.valueOf(s2.remaining), Long.valueOf(160000));
        check("row2 not over", Boolean.valueOf(s2.over), Boolean.FALSE);
        check("row2 remainingText", BalanceMath.remainingText(100000, s2.balance), "剩余 ¥1,600.00");
        check("row2 usageText", BalanceMath.usageText(100000, s2.balance), "净结余 +¥600.00");
        // 收入 600 / 支出 600 -> 余 1000
        BudgetAlertLogic.Step s3 = BudgetAlertLogic.evaluate(100000, 60000, 60000, false);
        check("row3 remaining", Long.valueOf(s3.remaining), Long.valueOf(100000));
        check("row3 action", Integer.valueOf(s3.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        // 收入 600 / 支出 1600 -> 刚好用完，不超限
        BudgetAlertLogic.Step s4 = BudgetAlertLogic.evaluate(100000, 60000, 160000, false);
        check("row4 remaining zero", Long.valueOf(s4.remaining), Long.valueOf(0));
        check("row4 not over", Boolean.valueOf(s4.over), Boolean.FALSE);
        check("row4 no alert", Integer.valueOf(s4.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        // 收入 600 / 支出 1600.01 -> 超出 1 分
        BudgetAlertLogic.Step s5 = BudgetAlertLogic.evaluate(100000, 60000, 160001, false);
        check("row5 over", Boolean.valueOf(s5.over), Boolean.TRUE);
        check("row5 overAmount 1", Long.valueOf(s5.overAmount), Long.valueOf(1));
        check("row5 alert", Integer.valueOf(s5.action), Integer.valueOf(BudgetAlertLogic.ACT_ALERT));
        check("row5 title 超限", s5.title, "本月预算已超限");
        checkTrue("row5 text 超出 0.01", s5.text.contains("已超出 ¥0.01"));
        checkTrue("row5 text 月结余", s5.text.contains("本月结余 -¥1,000.01"));
        checkTrue("row5 bigText 剩余为负才超限", s5.bigText.contains("剩余为负才超限"));
        // 收入 600 / 支出 1800 -> 超出 200
        BudgetAlertLogic.Step s6 = BudgetAlertLogic.evaluate(100000, 60000, 180000, false);
        check("row6 overAmount 200", Long.valueOf(s6.overAmount), Long.valueOf(20000));
        check("row6 alert", Integer.valueOf(s6.action), Integer.valueOf(BudgetAlertLogic.ACT_ALERT));
        checkTrue("row6 text 超出 200", s6.text.contains("已超出 ¥200.00"));
        checkFalse("no old wording 按总支出比较", (s5.bigText + s6.bigText + s5.text).contains("按总支出比较")
                || (s5.bigText + s6.bigText).contains("收入不抵扣") || (s5.bigText + s6.bigText).contains("支出超出预算"));

        section("A11/T27 跨越超限边界：不报 -> 报 1 分 -> 撤销 -> 再报 1 分；重复刷新不重复");
        boolean wasOver = false;
        // 月结余 -1000（刚好用完）
        BudgetAlertLogic.Step a = BudgetAlertLogic.evaluate(100000, 0, 100000, wasOver);
        check("T27 start not over", Integer.valueOf(a.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        wasOver = a.over;
        // 再支出 1 分 -> -1000.01 超限 1 分
        BudgetAlertLogic.Step b = BudgetAlertLogic.evaluate(100000, 0, 100001, wasOver);
        check("T27 spend 1 cent -> ALERT", Integer.valueOf(b.action), Integer.valueOf(BudgetAlertLogic.ACT_ALERT));
        check("T27 alert overAmount 1", Long.valueOf(b.overAmount), Long.valueOf(1));
        wasOver = true;
        // 重复刷新（同状态）-> 不再提醒
        BudgetAlertLogic.Step b2 = BudgetAlertLogic.evaluate(100000, 0, 100001, wasOver);
        check("T27 duplicate refresh -> NONE", Integer.valueOf(b2.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        // 收入 1 分 -> 月结余 -1000.00 -> 未超限，撤销
        BudgetAlertLogic.Step c = BudgetAlertLogic.evaluate(100000, 1, 100001, wasOver);
        check("T27 income 1 cent -> CLEAR", Integer.valueOf(c.action), Integer.valueOf(BudgetAlertLogic.ACT_CLEAR));
        checkFalse("T27 cleared not over", c.over);
        wasOver = false;
        // 再支出 1 分 -> 再次超限
        BudgetAlertLogic.Step d = BudgetAlertLogic.evaluate(100000, 1, 100002, wasOver);
        check("T27 spend again -> ALERT", Integer.valueOf(d.action), Integer.valueOf(BudgetAlertLogic.ACT_ALERT));
        check("T27 alert again 1 cent", Long.valueOf(d.overAmount), Long.valueOf(1));
        wasOver = true;
        // 继续支出：仍超限但不再提醒
        BudgetAlertLogic.Step e = BudgetAlertLogic.evaluate(100000, 1, 120002, wasOver);
        check("T27 further spend -> NONE", Integer.valueOf(e.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        checkTrue("T27 still over", e.over);

        section("A11 未设置/预算为 0：不除零、不提醒；曾超限则复位；预算调整与收入恢复");
        BudgetAlertLogic.Step z1 = BudgetAlertLogic.evaluate(0, 0, 100000, false);
        check("zero budget NONE", Integer.valueOf(z1.action), Integer.valueOf(BudgetAlertLogic.ACT_NONE));
        checkFalse("zero budget not over", z1.over);
        check("zero budget remaining 0", Long.valueOf(z1.remaining), Long.valueOf(0));
        BudgetAlertLogic.Step z2 = BudgetAlertLogic.evaluate(0, 0, 100000, true);
        check("zero budget wasOver -> CLEAR", Integer.valueOf(z2.action), Integer.valueOf(BudgetAlertLogic.ACT_CLEAR));
        // 提高预算导致未超限 -> CLEAR
        BudgetAlertLogic.Step up = BudgetAlertLogic.evaluate(200000, 60000, 160001, true);
        check("budget raised -> CLEAR", Integer.valueOf(up.action), Integer.valueOf(BudgetAlertLogic.ACT_CLEAR));
        // 降低预算从未超限到超限 -> ALERT
        BudgetAlertLogic.Step down = BudgetAlertLogic.evaluate(90000, 60000, 160000, false);
        check("budget lowered -> ALERT", Integer.valueOf(down.action), Integer.valueOf(BudgetAlertLogic.ACT_ALERT));
        check("budget lowered overAmount 100", Long.valueOf(down.overAmount), Long.valueOf(10000));
        // 历史月变动不参与：本判断只接收“当前自然月完整账本”的收入/支出；
        // 当前月未超限时，即使历史月超限也不会触发（由调用方只取当前月）。
        BudgetAlertLogic.Step hist = BudgetAlertLogic.evaluate(100000, 60000, 160000, false);
        check("current month within -> NONE regardless of history", Integer.valueOf(hist.action),
                Integer.valueOf(BudgetAlertLogic.ACT_NONE));

        section("A05 待确认原因文案（固定文案，不含原文）");
        checkTrue("merchant conflict label", AutoDedup.pendingReasonLabel(AutoDedup.R_MERCHANT_CONFLICT).contains("不同明确商户"));
        checkTrue("multi candidate label", AutoDedup.pendingReasonLabel(AutoDedup.R_MULTI_CANDIDATE).contains("多个候选"));
        checkTrue("trade conflict label", AutoDedup.pendingReasonLabel(AutoDedup.R_TRADE_CONFLICT).contains("交易号"));
        checkTrue("cross app label", AutoDedup.pendingReasonLabel(AutoDedup.R_CROSS_APP).contains("不同应用"));
        checkTrue("backfill ambiguous label", AutoDedup.pendingReasonLabel(AutoDedup.R_BACKFILL_AMBIGUOUS).contains("时间有歧义"));
    }

    // ======================= Rules / ScreenParser =======================

    static void testParsers() {
        section("A05 可靠交易标识 tradeNo 与金额未加载分析");
        Rules.Result r = Rules.parse("com.tencent.mm", "微信支付",
                "支付成功\n付款金额 ¥19.00\n收款方 示例咖啡\n交易单号 4200001234567890");
        checkTrue("notify parse ok", r != null);
        check("notify tradeNo", r == null ? null : r.tradeNo, "4200001234567890");
        check("notify merchant", r == null ? null : r.merchant, "示例咖啡");
        check("notify cents", Long.valueOf(r == null ? -1 : r.cents), Long.valueOf(1900L));
        Rules.Result noNo = Rules.parse("com.tencent.mm", "微信支付", "支付成功 付款金额 ¥5.00 收款方 示例小店");
        check("no tradeNo -> empty", noNo == null ? null : noNo.tradeNo, "");
        check("tradeNo not merchant", Rules.findTradeNo("订单号：ABC123456 收款方 示例"), "ABC123456");
        check("date-only order no rejected", Rules.findTradeNo("订单号：20261217 收款方 示例"), "");
        check("dashed date order no rejected", Rules.findTradeNo("订单号 2026-12-17 收款方 示例"), "");
        check("short digit order no rejected", Rules.findTradeNo("订单号 12345678"), "");

        List<String> noAmount = Arrays.asList("支付成功", "示例超市", "完成");
        ScreenParser.Hit h = ScreenParser.analyze(noAmount);
        checkTrue("analyze success page no amount returns hit", h != null);
        check("analyze cents 0", Long.valueOf(h == null ? -1 : h.cents), Long.valueOf(0L));
        check("analyze merchant", h == null ? null : h.merchant, "示例超市");
        check("parse keeps old null-when-no-amount", ScreenParser.parse(noAmount), null);

        List<String> withTrade = Arrays.asList("支付成功", "¥13.40", "收款方", "示例超市",
                "交易单号", "4200009999888877", "完成");
        ScreenParser.Hit h2 = ScreenParser.parse(withTrade);
        checkTrue("parse with tradeNo ok", h2 != null);
        check("amount", Long.valueOf(h2 == null ? -1 : h2.cents), Long.valueOf(1340L));
        check("merchant", h2 == null ? null : h2.merchant, "示例超市");
        check("tradeNo", h2 == null ? null : h2.tradeNo, "4200009999888877");
        check("tradeNo line not merchant", ScreenParser.parse(Arrays.asList(
                        "支付成功", "¥7.00", "交易单号 4200001111222233", "完成")).merchant, "");

        check("rule payment related 支付", Rules.looksPaymentRelated("微信支付", "支付成功 ¥1.00"), Boolean.TRUE);
        check("rule payment related 扣款", Rules.looksPaymentRelated("银行", "尾号1234卡扣款 19.00 元"), Boolean.TRUE);
        checkFalse("rule ordinary marketing not payment-related",
                Rules.looksPaymentRelated("优惠活动", "全场满 100 减 20，¥ 优惠券待领取"));
        checkFalse("rule ordinary chat not payment-related",
                Rules.looksPaymentRelated("示例联系人", "今晚一起吃饭吗"));
    }

    static void testWriteResult() {
        section("A06/T12 写入结果可区分：失败不得伪装成重复或成功");
        AutoDedup.WriteResult added = new AutoDedup.WriteResult();
        added.status = AutoDedup.WRITE_ADDED;
        added.txnId = 7;
        checkTrue("added predicate", added.added());
        checkFalse("added not failed", added.failed());
        check("added diag", added.diagCode(), Diag.ADDED);
        AutoDedup.WriteResult enriched = new AutoDedup.WriteResult();
        enriched.status = AutoDedup.WRITE_ENRICHED;
        enriched.txnId = 7;
        checkTrue("enriched predicate", enriched.enriched());
        check("enriched diag", enriched.diagCode(), Diag.ENRICHED);
        AutoDedup.WriteResult dup = new AutoDedup.WriteResult();
        dup.status = AutoDedup.WRITE_DUPLICATE;
        checkTrue("duplicate predicate", dup.duplicate());
        check("duplicate diag", dup.diagCode(), Diag.SUSPECT_DUPLICATE);
        AutoDedup.WriteResult pend = new AutoDedup.WriteResult();
        pend.status = AutoDedup.WRITE_PENDING;
        pend.pendingId = 3;
        checkTrue("pending predicate", pend.pending());
        check("pending diag", pend.diagCode(), Diag.PENDING);
        AutoDedup.WriteResult failed = new AutoDedup.WriteResult();
        failed.status = AutoDedup.WRITE_FAILED;
        checkTrue("failed predicate", failed.failed());
        checkFalse("failed not added", failed.added());
        checkFalse("failed not enriched", failed.enriched());
        checkFalse("failed not duplicate", failed.duplicate());
        checkFalse("failed not pending", failed.pending());
        check("failed diag", failed.diagCode(), Diag.WRITE_FAILED);
        check("default is failed (never silently success)", Integer.valueOf(new AutoDedup.WriteResult().status),
                Integer.valueOf(AutoDedup.WRITE_FAILED));
    }

    static void testRebind() {
        section("A03/T06 通知断连重连策略：2/10/30 秒、最多 3 次、撤权即停、恢复后无残留");
        check("attempt1 delay 2000", Long.valueOf(RebindPolicy.delayBeforeAttempt(1)), Long.valueOf(2000L));
        check("attempt2 delay 10000", Long.valueOf(RebindPolicy.delayBeforeAttempt(2)), Long.valueOf(10000L));
        check("attempt3 delay 30000", Long.valueOf(RebindPolicy.delayBeforeAttempt(3)), Long.valueOf(30000L));
        check("attempt4 none", Long.valueOf(RebindPolicy.delayBeforeAttempt(4)), Long.valueOf(-1L));
        boolean authorized = true;
        boolean connected = false;
        int attempts = 0;
        long[] delays = new long[3];
        int i = 0;
        while (RebindPolicy.canRequest(authorized, attempts, connected) && i < 10) {
            long d = RebindPolicy.delayBeforeAttempt(attempts + 1);
            delays[i++] = d;
            attempts++;
        }
        check("max 3 requests", Integer.valueOf(attempts), Integer.valueOf(3));
        check("delays are 2/10/30s", Arrays.toString(delays), "[2000, 10000, 30000]");
        checkFalse("no request after exhaustion", RebindPolicy.canRequest(authorized, attempts, connected));
        checkFalse("unauthorized stops even with attempts left", RebindPolicy.canRequest(false, 1, false));
        checkFalse("connected stops", RebindPolicy.canRequest(true, 1, true));
        checkTrue("exhausted flag", RebindPolicy.exhausted(3));
        checkFalse("not exhausted at 2", RebindPolicy.exhausted(2));
        // 撤权即停：第 1 次请求后撤权 -> 不再有下一次
        int a2 = 1;
        authorized = false;
        checkFalse("revoked after 1st stops", RebindPolicy.canRequest(authorized, a2, false));
        // 成功重连复位：attempts 清零后下次断连可重新 3 次
        attempts = 0;
        checkTrue("after reconnect reset can request", RebindPolicy.canRequest(true, attempts, false));
    }

    public static void main(String[] args) {
        testDiag();
        testStatus();
        testDedup();
        testRetry();
        testA11y();
        testBudget();
        testParsers();
        testWriteResult();
        testRebind();
        System.out.println("\n========================================");
        System.out.println("AutoCoreTest PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
