package com.dsh.autoledger;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** 全本地 SQLite 存储。没有任何网络访问。 */
public class Db extends SQLiteOpenHelper {

    private static Db instance;

    public static synchronized Db get(Context c) {
        if (instance == null) instance = new Db(c.getApplicationContext());
        return instance;
    }

    private Db(Context c) {
        super(c, "ledger.db", null, 5);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE txn("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL,"
                + "cents INTEGER NOT NULL,"
                + "kind INTEGER NOT NULL,"
                + "category TEXT NOT NULL DEFAULT '其他',"
                + "merchant TEXT NOT NULL DEFAULT '',"
                + "note TEXT NOT NULL DEFAULT '',"
                + "source INTEGER NOT NULL DEFAULT 0,"
                + "raw TEXT NOT NULL DEFAULT '',"
                + "src_cat TEXT NOT NULL DEFAULT '',"
                + "trade_no TEXT NOT NULL DEFAULT '',"
                + "origin TEXT NOT NULL DEFAULT '',"
                + "app_cat TEXT NOT NULL DEFAULT '',"
                + "fp TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE INDEX idx_txn_ts ON txn(ts)");
        db.execSQL("CREATE INDEX idx_txn_fp ON txn(fp)");
        db.execSQL("CREATE TABLE rawlog("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL,"
                + "pkg TEXT NOT NULL DEFAULT '',"
                + "title TEXT NOT NULL DEFAULT '',"
                + "body TEXT NOT NULL DEFAULT '',"
                + "matched INTEGER NOT NULL DEFAULT 0,"
                + "reason TEXT NOT NULL DEFAULT '')");
        createMerchantTable(db);
        createAutoTables(db);
        createDiagTable(db);
    }

    private static void createMerchantTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS merchant_rule("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "merchant TEXT NOT NULL UNIQUE,"
                + "category TEXT NOT NULL,"
                + "updated INTEGER NOT NULL DEFAULT 0)");
    }

    /**
     * v5：统一去重/待确认/诊断。auto_event 保存原始事件身份到账本行的映射
     * （一个账本行可对应通知、读屏等多个事件身份）；auto_pending 保存待确认；
     * diag 保存最近 100 条脱敏诊断（固定字段，无原文）。
     */
    private static void createAutoTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS auto_event("
                + "event_id TEXT PRIMARY KEY,"
                + "txn_id INTEGER NOT NULL,"
                + "created INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_auto_event_txn ON auto_event(txn_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS auto_pending("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL,"
                + "cents INTEGER NOT NULL,"
                + "kind INTEGER NOT NULL,"
                + "source INTEGER NOT NULL DEFAULT 0,"
                + "channel TEXT NOT NULL DEFAULT '',"
                + "origin TEXT NOT NULL DEFAULT '',"
                + "app_cat TEXT NOT NULL DEFAULT '',"
                + "event_id TEXT NOT NULL DEFAULT '',"
                + "merchant TEXT NOT NULL DEFAULT '',"
                + "category TEXT NOT NULL DEFAULT '其他',"
                + "trade_no TEXT NOT NULL DEFAULT '',"
                + "reason TEXT NOT NULL DEFAULT '',"
                + "conflict TEXT NOT NULL DEFAULT '',"
                + "status INTEGER NOT NULL DEFAULT 0,"
                + "created INTEGER NOT NULL DEFAULT 0,"
                + "updated INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_auto_pending_status ON auto_pending(status, id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_txn_trade ON txn(trade_no)");
    }

    private static void createDiagTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS diag("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL,"
                + "channel TEXT NOT NULL DEFAULT '',"
                + "app_cat TEXT NOT NULL DEFAULT '',"
                + "code TEXT NOT NULL DEFAULT '',"
                + "retry INTEGER NOT NULL DEFAULT 0,"
                + "corr TEXT NOT NULL DEFAULT '')");
    }

    private static void addColumnIfMissing(SQLiteDatabase db, String table, String column, String decl) {
        try {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + decl);
        } catch (Throwable ignored) {
            // 列已存在
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createMerchantTable(db);
        if (oldV < 3) {
            try {
                db.execSQL("ALTER TABLE txn ADD COLUMN src_cat TEXT NOT NULL DEFAULT ''");
            } catch (Throwable ignored) {
                // 列已存在
            }
        }
        if (oldV < 4) {
            try {
                db.execSQL("ALTER TABLE txn ADD COLUMN trade_no TEXT NOT NULL DEFAULT ''");
            } catch (Throwable ignored) {
                // 列已存在
            }
        }
        if (oldV < 5) {
            addColumnIfMissing(db, "txn", "origin", "TEXT NOT NULL DEFAULT ''");
            addColumnIfMissing(db, "txn", "app_cat", "TEXT NOT NULL DEFAULT ''");
            createAutoTables(db);
            createDiagTable(db);
            // 旧记录按来源回填 origin，供统一去重判断同通道/跨通道；不猜 app_cat。
            try {
                db.execSQL("UPDATE txn SET origin='读屏' WHERE (origin IS NULL OR origin='') AND raw LIKE 'screen:%'");
                db.execSQL("UPDATE txn SET origin='截图' WHERE (origin IS NULL OR origin='') AND raw LIKE 'ocr:%'");
                db.execSQL("UPDATE txn SET origin='导入' WHERE (origin IS NULL OR origin='') AND source=2");
                db.execSQL("UPDATE txn SET origin='手动' WHERE (origin IS NULL OR origin='') AND source=1");
                db.execSQL("UPDATE txn SET origin='通知' WHERE (origin IS NULL OR origin='') AND source=0");
            } catch (Throwable ignored) {
                // 回填失败不影响旧账保留；运行期仍会按 source/raw 推断
            }
        }
    }

    // ---------- 写 ----------

    /** 写操作串行化：通知监听和读屏可能同时触发，避免「两边都查不到重复，然后各插一条」 */
    private static final Object WRITE_LOCK = new Object();

    public static final int INSERT_OK = 1;
    public static final int INSERT_DUPLICATE = 0;
    public static final int INSERT_FAILED = -1;

    /** 插入结果：不再把指纹重复和底层写入失败混成同一个 -1。 */
    public static final class InsertResult {
        public final int status;
        public final long id;

        private InsertResult(int status, long id) {
            this.status = status;
            this.id = id;
        }

        public boolean ok() { return status == INSERT_OK; }
    }

    /** 指纹已存在时返回 -1。 */
    public long insert(Txn t, String fp) {
        InsertResult r = insertDetailed(t, fp);
        return r.status == INSERT_OK ? r.id : -1;
    }

    /** 写入并区分：新增成功 / 指纹重复 / 底层写入失败。 */
    public InsertResult insertDetailed(Txn t, String fp) {
        synchronized (WRITE_LOCK) {
            if (!fp.isEmpty() && existsFp(fp)) {
                return new InsertResult(INSERT_DUPLICATE, 0);
            }
            try {
                long id = rawInsert(t, fp);
                if (id > 0) return new InsertResult(INSERT_OK, id);
                if (!fp.isEmpty() && existsFp(fp)) {
                    return new InsertResult(INSERT_DUPLICATE, 0);
                }
                android.util.Log.e("AutoLedger", "insert failed (id=" + id + ")");
                return new InsertResult(INSERT_FAILED, 0);
            } catch (Throwable e) {
                android.util.Log.e("AutoLedger", "insert threw: " + e, e);
                return new InsertResult(INSERT_FAILED, 0);
            }
        }
    }

    private long rawInsert(Txn t, String fp) {
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put("ts", t.ts);
        cv.put("cents", t.cents);
        cv.put("kind", t.kind);
        cv.put("category", t.category);
        cv.put("merchant", t.merchant);
        cv.put("note", t.note);
        cv.put("source", t.source);
        cv.put("raw", t.raw);
        cv.put("src_cat", t.srcCat == null ? "" : t.srcCat);
        cv.put("trade_no", t.tradeNo == null ? "" : t.tradeNo);
        String origin = t.origin == null ? "" : t.origin.trim();
        if (origin.isEmpty()) origin = inferOrigin(t);
        cv.put("origin", origin);
        cv.put("app_cat", t.appCat == null ? "" : t.appCat);
        cv.put("fp", fp);
        return getWritableDatabase().insert("txn", null, cv);
    }

    /** 旧调用方没显式给 origin 时按 source/raw 推断；不覆盖显式值。 */
    private static String inferOrigin(Txn t) {
        if (t == null) return AutoDedup.ORIGIN_NOTIFY;
        String raw = t.raw == null ? "" : t.raw;
        if (t.source == 1) return AutoDedup.ORIGIN_MANUAL;
        if (t.source == 2) {
            return raw.startsWith("ocr:") ? AutoDedup.ORIGIN_OCR : AutoDedup.ORIGIN_IMPORT;
        }
        if (raw.startsWith("screen:")) return AutoDedup.ORIGIN_SCREEN;
        if (raw.startsWith("ocr:")) return AutoDedup.ORIGIN_OCR;
        if (raw.startsWith("auto:screen")) return AutoDedup.ORIGIN_SCREEN;
        return AutoDedup.ORIGIN_NOTIFY;
    }

    /**
     * @deprecated 自动捕获统一走 {@link #applyAuto(AutoDedup.Event, Txn, String)}，
     * 由 AutoDedup 统一裁决。保留此旧入口只为兼容旧调用：只按指纹去重，
     * 不再做“3 分钟同额拦截/10 分钟同正文拦截”，避免底层继续吞掉真实同额消费。
     */
    public long insertAuto(Txn t, String fp, long windowMs) {
        InsertResult r = insertDetailed(t, fp);
        return r.ok() ? r.id : -1;
    }

    /** 强制插入（用户确认「仍然记入」时用）：跳过所有去重检查 */
    public long insertForced(Txn t) {
        InsertResult r = insertForcedDetailed(t);
        return r.status == INSERT_OK ? r.id : -1;
    }

    /** 强制插入并区分成功/失败；重复检查被跳过，失败只可能是底层写入。 */
    public InsertResult insertForcedDetailed(Txn t) {
        synchronized (WRITE_LOCK) {
            try {
                long id = rawInsert(t, "force|" + t.ts + "|" + t.cents + "|" + t.kind + "|" + System.nanoTime());
                if (id > 0) return new InsertResult(INSERT_OK, id);
                android.util.Log.e("AutoLedger", "forced insert failed (id=" + id + ")");
                return new InsertResult(INSERT_FAILED, 0);
            } catch (Throwable e) {
                android.util.Log.e("AutoLedger", "forced insert threw: " + e, e);
                return new InsertResult(INSERT_FAILED, 0);
            }
        }
    }

    public boolean existsTxn(long id) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE id=? LIMIT 1", new String[]{String.valueOf(id)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /** 时间窗内是否已有正文完全相同的记录（用于拦同一条通知的重复投递）。 */
    public boolean existsSameRaw(String raw, long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE raw=? AND ts>=? AND ts<=? LIMIT 1",
                new String[]{raw, String.valueOf(fromTs), String.valueOf(toTs)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /**
     * @deprecated 自动捕获统一走 {@link #applyAuto(AutoDedup.Event, Txn, String)}。
     * 保留此旧入口只为兼容旧调用：只按指纹去重，不再按同额同向吞掉记录。
     */
    public long insertScreen(Txn t, String fp, long windowMs) {
        InsertResult r = insertDetailed(t, fp);
        return r.ok() ? r.id : -1;
    }

    /** 返回实际更新行数；调用方用它判断保存是否成功。 */
    public int update(Txn t) {
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put("ts", t.ts);
        cv.put("cents", t.cents);
        cv.put("kind", t.kind);
        cv.put("category", t.category);
        cv.put("merchant", t.merchant);
        cv.put("note", t.note);
        return getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(t.id)});
    }

    public boolean delete(long id) {
        return getWritableDatabase().delete("txn", "id=?", new String[]{String.valueOf(id)}) == 1;
    }

    /** Run on a worker, with the same lock order as automatic inserts. */
    public interface LedgerWork<T> { T run(SQLiteDatabase sql); }

    public <T> T writeBatch(LedgerWork<T> work) {
        synchronized (WRITE_LOCK) {
            SQLiteDatabase sql = getWritableDatabase();
            sql.beginTransaction();
            try {
                T result = work.run(sql);
                sql.setTransactionSuccessful();
                return result;
            } finally {
                sql.endTransaction();
            }
        }
    }

    public void deleteAll() {
        getWritableDatabase().delete("txn", null, null);
        getWritableDatabase().delete("rawlog", null, null);
        try {
            getWritableDatabase().delete("auto_event", null, null);
            getWritableDatabase().delete("auto_pending", null, null);
            getWritableDatabase().delete("diag", null, null);
        } catch (Throwable ignored) {
        }
    }

    public void clearRaw() {
        getWritableDatabase().delete("rawlog", null, null);
    }

    public boolean existsFp(String fp) {
        Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM txn WHERE fp=? LIMIT 1", new String[]{fp});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /** 同一秒、同金额、同方向是否已存在（用于拦住「通知已抓 + 账单又导入」的重复）。 */
    public boolean existsExact(long ts, long cents, int kind) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE ts=? AND cents=? AND kind=? LIMIT 1",
                new String[]{String.valueOf(ts), String.valueOf(cents), String.valueOf(kind)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /**
     * 时间窗内是否已有一条「其他来源」的记录。
     * 通知的时间是推送时间，账单里是交易时间，两者可能差几秒到几分钟，
     * 所以按「同金额 + 同方向 + 时间窗」判断，但只跟别的来源比，
     * 避免误伤同一份账单里本就存在的两笔同额交易。
     */
    public boolean existsOtherSource(long cents, int kind, long from, long to, int otherSource) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? AND source=? LIMIT 1",
                new String[]{String.valueOf(cents), String.valueOf(kind),
                        String.valueOf(from), String.valueOf(to), String.valueOf(otherSource)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /**
     * 找一条「其他来源」的同额同向记录，返回 id；没有返回 -1。
     * 用于导入账单时把自动捕获那笔补全（而不是丢掉）。
     */
    public long findOtherSourceId(long cents, int kind, long from, long to, int otherSource) {
        long id = -1;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT id FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? AND source=? LIMIT 1",
                    new String[]{String.valueOf(cents), String.valueOf(kind),
                            String.valueOf(from), String.valueOf(to), String.valueOf(otherSource)});
            if (c.moveToFirst()) id = c.getLong(0);
            c.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "findOtherSourceId failed: " + t, t);
        }
        return id;
    }

    /**
     * 用截图 / 读屏里的信息补全一条已有记录（商户 / 分类 / 备注 / 原始分类）。
     * 时间故意不动：改了会让下次导入又把它当成新记录。
     */
    public void enrich(long id, String merchant, String category, String note, String srcCat) {
        enrich(id, merchant, category, note, srcCat, true);
    }

    /**
     * 导入补全：已有非空商户跟账单不一致时不能悄悄覆盖（可能是两笔同额交易）。
     * 只有原商户为空或相同才写入；分类/备注仍按原有的安全规则补全。
     */
    public int enrichImport(long id, String merchant, String category, String note, String srcCat) {
        return enrich(id, merchant, category, note, srcCat, false);
    }

    private int enrich(long id, String merchant, String category, String note, String srcCat,
                       boolean replaceMerchant) {
        int rows = 0;
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            if (merchant != null && !merchant.isEmpty()) {
                boolean use = replaceMerchant;
                if (!use) {
                    String curMerchant = "";
                    Cursor mc = getReadableDatabase().rawQuery(
                            "SELECT merchant FROM txn WHERE id=?", new String[]{String.valueOf(id)});
                    if (mc.moveToFirst()) curMerchant = mc.getString(0);
                    mc.close();
                    use = curMerchant == null || curMerchant.isEmpty() || curMerchant.equals(merchant);
                }
                if (use) cv.put("merchant", merchant);
            }
            if (category != null && !category.isEmpty()) {
                // 不降级：新分类是「其他」而原记录已有具体分类时，保留原来的
                String cur = "";
                Cursor c = getReadableDatabase().rawQuery(
                        "SELECT category FROM txn WHERE id=?", new String[]{String.valueOf(id)});
                if (c.moveToFirst()) cur = c.getString(0);
                c.close();
                boolean worse = "其他".equals(category) && cur != null
                        && !cur.isEmpty() && !"其他".equals(cur);
                if (!worse) cv.put("category", category);
            }
            if (note != null && !note.isEmpty()) {
            // 已有备注（手动填的「打车」之类）不覆盖；只有空备注才用账单里的补
            String curNote = "";
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT note FROM txn WHERE id=?", new String[]{String.valueOf(id)});
            if (c.moveToFirst()) curNote = c.getString(0);
            c.close();
            if (curNote == null || curNote.isEmpty()) cv.put("note", note);
        }
            if (srcCat != null && !srcCat.isEmpty()) cv.put("src_cat", srcCat);
            if (cv.size() > 0) {
                rows = getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(id)});
            }
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "enrich failed: " + t, t);
        }
        return rows;
    }

    /** 跨应用去重：同金额、同类型、时间窗内是否已有记录。 */
    public boolean existsNearby(long cents, int kind, long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? LIMIT 1",
                new String[]{String.valueOf(cents), String.valueOf(kind),
                        String.valueOf(fromTs), String.valueOf(toTs)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /** 时间窗内是否有读屏记下的记录（raw 以 screen: 开头）。 */
    public boolean existsScreenRecord(long cents, int kind, long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                        + "AND raw LIKE 'screen:%' LIMIT 1",
                new String[]{String.valueOf(cents), String.valueOf(kind),
                        String.valueOf(fromTs), String.valueOf(toTs)});
        boolean yes = c.moveToFirst();
        c.close();
        return yes;
    }

    /** 找时间窗内任意一条同额同向记录（优先带商户的），没有返回 null。 */
    public Txn findNearbyTxn(long cents, int kind, long fromTs, long toTs) {
        Txn t = null;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                            + "ORDER BY (merchant<>'') DESC, ABS(ts-?) ASC LIMIT 1",
                    new String[]{String.valueOf(cents), String.valueOf(kind),
                            String.valueOf(fromTs), String.valueOf(toTs),
                            String.valueOf((fromTs + toTs) / 2)});
            if (c.moveToFirst()) t = read(c);
            c.close();
        } catch (Throwable e) {
            android.util.Log.e("AutoLedger", "findNearbyTxn failed: " + e, e);
        }
        return t;
    }

    /**
     * 导入用：找时间窗内同额同向、且不在 excluded 里的候选记录。
     * 优先带商户的、离账单时间近的；全部被占用就返回 -1。
     */
    public long findNearbyTxnId(long cents, int kind, long from, long to, java.util.Set<Long> excluded) {
        long id = -1;
        try {
            // 文件导入记录（source=2 且 raw 以 csv: 开头）不能互相按时间窗配对；
            // 只允许自动/手动/截图来源（截图新记录 raw 为 ocr:，旧记录 note 含「截图识别」）。
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT id FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                            + "AND (source IN (0,1) OR (source=2 AND (raw LIKE 'ocr:%' OR note LIKE '%截图识别%'))) "
                            + "ORDER BY (merchant<>'') DESC, ABS(ts-?) ASC",
                    new String[]{String.valueOf(cents), String.valueOf(kind),
                            String.valueOf(from), String.valueOf(to),
                            String.valueOf((from + to) / 2)});
            while (c.moveToNext()) {
                long cand = c.getLong(0);
                if (excluded == null || !excluded.contains(cand)) {
                    id = cand;
                    break;
                }
            }
            c.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "findNearbyTxnId failed: " + t, t);
        }
        return id;
    }

    /** 找时间窗内任意一条同额同向记录（优先带商户的），返回 id；没有返回 -1。 */
    public long findNearbyAny(long cents, int kind, long fromTs, long toTs) {
        long id = -1;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT id FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                            + "ORDER BY (merchant<>'') DESC, ABS(ts-?) ASC LIMIT 1",
                    new String[]{String.valueOf(cents), String.valueOf(kind),
                            String.valueOf(fromTs), String.valueOf(toTs),
                            String.valueOf((fromTs + toTs) / 2)});
            if (c.moveToFirst()) id = c.getLong(0);
            c.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "findNearbyAny failed: " + t, t);
        }
        return id;
    }

    /**
     * 用户手动触发的“合并重复记录”：保守合并读屏记录到通知/导入/手动/截图记录。
     * 只有“同额同向、时间窗内、非读屏候选恰好一条、商户兼容、交易号不冲突”才合并；
     * 读屏↔读屏（可能是同店同额两次真实消费）和多个候选一律不动，避免误删。
     * 新的自动捕获已经走 AutoDedup 统一去重，此方法只服务于旧账清理。
     *
     * @return 合并掉（删除）的条数
     */
    public int mergeScreenDuplicates(long windowMs) {
        int merged = 0;
        synchronized (WRITE_LOCK) {
            java.util.List<Txn> screens = new java.util.ArrayList<Txn>();
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM txn WHERE raw LIKE 'screen:%' OR origin='读屏' ORDER BY ts", null);
            while (c.moveToNext()) {
                screens.add(read(c));
            }
            c.close();
            for (int i = 0; i < screens.size(); i++) {
                Txn s = screens.get(i);
                java.util.List<Txn> cands = new java.util.ArrayList<Txn>();
                Cursor n = getReadableDatabase().rawQuery(
                        "SELECT * FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? AND id<>? "
                                + "ORDER BY ABS(ts-?) ASC",
                        new String[]{String.valueOf(s.cents), String.valueOf(s.kind),
                                String.valueOf(s.ts - windowMs), String.valueOf(s.ts + windowMs),
                                String.valueOf(s.id), String.valueOf(s.ts)});
                while (n.moveToNext()) {
                    Txn cand = read(n);
                    if (AutoDedup.ORIGIN_SCREEN.equals(cand.origin)) continue;
                    if (!AutoDedup.merchantCompatible(s.merchant, cand.merchant)) continue;
                    String a = s.tradeNo == null ? "" : s.tradeNo.trim();
                    String b = cand.tradeNo == null ? "" : cand.tradeNo.trim();
                    if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) continue;
                    cands.add(cand);
                }
                n.close();
                if (cands.size() == 1) {
                    Txn other = cands.get(0);
                    getWritableDatabase().beginTransaction();
                    try {
                        int rows = enrichAutoRow(other.id, s.merchant, s.category, s.tradeNo, s.appCat);
                        if (rows >= 0) {
                            int del = getWritableDatabase().delete("txn", "id=?",
                                    new String[]{String.valueOf(s.id)});
                            if (del == 1) {
                                getWritableDatabase().setTransactionSuccessful();
                                merged++;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try {
                            getWritableDatabase().endTransaction();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return merged;
    }

    // ---------- A05/A06 统一去重、待确认与诊断 ----------

    private static AutoDedup.WriteResult wr(int status, long txnId, long pendingId,
                                            String reason, String conflict) {
        AutoDedup.WriteResult r = new AutoDedup.WriteResult();
        r.status = status;
        r.txnId = txnId;
        r.pendingId = pendingId;
        r.reason = reason == null ? "" : reason;
        r.conflict = conflict == null ? "" : conflict;
        return r;
    }

    private static AutoDedup.WriteResult failed(String reason) {
        return wr(AutoDedup.WRITE_FAILED, 0, 0, reason, "");
    }

    private static AutoDedup.Row rowOf(Txn t) {
        AutoDedup.Row r = new AutoDedup.Row();
        r.id = t.id;
        r.ts = t.ts;
        r.cents = t.cents;
        r.kind = t.kind;
        r.origin = t.origin == null ? "" : t.origin;
        r.merchant = t.merchant == null ? "" : t.merchant;
        r.tradeNo = t.tradeNo == null ? "" : t.tradeNo;
        r.category = t.category == null ? "" : t.category;
        r.appCat = t.appCat == null ? "" : t.appCat;
        r.source = t.source;
        return r;
    }

    private Txn txnById(long id) {
        Txn t = null;
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery("SELECT * FROM txn WHERE id=? LIMIT 1",
                    new String[]{String.valueOf(id)});
            if (c.moveToFirst()) t = read(c);
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }
        return t;
    }

    /** 同一事件身份（auto_event 映射 + 兼容 v3 旧指纹）。 */
    private List<AutoDedup.Row> eventRows(AutoDedup.Event e) {
        List<AutoDedup.Row> out = new ArrayList<AutoDedup.Row>();
        java.util.Set<Long> seen = new java.util.HashSet<Long>();
        if (e == null) return out;
        try {
            if (!e.eventId.isEmpty()) {
                // 清理指向已删除账本行的旧映射（用户删账后，事件身份不再视为已入账）
                getWritableDatabase().execSQL(
                        "DELETE FROM auto_event WHERE txn_id NOT IN (SELECT id FROM txn)");
                Cursor c = getReadableDatabase().rawQuery(
                        "SELECT t.* FROM auto_event a JOIN txn t ON t.id=a.txn_id WHERE a.event_id=?",
                        new String[]{e.eventId});
                while (c.moveToNext()) {
                    Txn t = read(c);
                    if (seen.add(Long.valueOf(t.id))) out.add(rowOf(t));
                }
                c.close();
            }
            // v3 升级兼容：旧通知行没有 eventId，但 fp 是 pkg|postTime|cents|kind。
            if (AutoDedup.ORIGIN_NOTIFY.equals(AutoDedup.originOf(e))) {
                String fp = Rules.fingerprint(e.pkg, e.ts, e.cents, e.kind);
                Cursor c2 = getReadableDatabase().rawQuery(
                        "SELECT * FROM txn WHERE fp=? LIMIT 2", new String[]{fp});
                while (c2.moveToNext()) {
                    Txn t = read(c2);
                    if (seen.add(Long.valueOf(t.id))) out.add(rowOf(t));
                }
                c2.close();
            }
        } catch (Throwable t) {
            throw new IllegalStateException("eventRows failed", t);
        }
        return out;
    }

    private List<AutoDedup.Row> tradeRows(String tradeNo) {
        List<AutoDedup.Row> out = new ArrayList<AutoDedup.Row>();
        String no = tradeNo == null ? "" : tradeNo.trim();
        if (no.isEmpty()) return out;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM txn WHERE trade_no=? LIMIT 10", new String[]{no});
            while (c.moveToNext()) out.add(rowOf(read(c)));
            c.close();
        } catch (Throwable t) {
            throw new IllegalStateException("tradeRows failed", t);
        }
        return out;
    }

    private List<AutoDedup.Row> nearRows(AutoDedup.Event e) {
        List<AutoDedup.Row> out = new ArrayList<AutoDedup.Row>();
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                            + "ORDER BY ABS(ts-?) ASC",
                    new String[]{String.valueOf(e.cents), String.valueOf(e.kind),
                            String.valueOf(e.ts - AutoDedup.NEAR_WINDOW_MS),
                            String.valueOf(e.ts + AutoDedup.NEAR_WINDOW_MS),
                            String.valueOf(e.ts)});
            while (c.moveToNext()) out.add(rowOf(read(c)));
            c.close();
        } catch (Throwable t) {
            throw new IllegalStateException("nearRows failed", t);
        }
        return out;
    }

    private boolean mapEvent(String eventId, long txnId) {
        String id = eventId == null ? "" : eventId.trim();
        if (id.isEmpty() || txnId <= 0) return true;
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("event_id", id);
            cv.put("txn_id", txnId);
            cv.put("created", System.currentTimeMillis());
            long row = getWritableDatabase().insertWithOnConflict("auto_event", null, cv,
                    SQLiteDatabase.CONFLICT_IGNORE);
            if (row > 0) return true;
            long existing = mappedTxnId(id);
            return existing == txnId;
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "mapEvent failed");
            return false;
        }
    }

    private long mappedTxnId(String eventId) {
        String id = eventId == null ? "" : eventId.trim();
        if (id.isEmpty()) return 0;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT txn_id FROM auto_event WHERE event_id=? LIMIT 1", new String[]{id});
            long v = c.moveToFirst() ? c.getLong(0) : 0;
            c.close();
            return v;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 只补空白/弱字段，不覆盖已有商户、分类、交易号、金额、方向、时间、来源。
     * @return -1 目标不存在；>=0 实际更新行数
     */
    private int enrichAutoRow(long txnId, String merchant, String category, String tradeNo, String appCat) {
        Txn cur = txnById(txnId);
        if (cur == null) return -1;
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            String m = merchant == null ? "" : merchant.trim();
            if (!m.isEmpty() && (cur.merchant == null || cur.merchant.trim().isEmpty())) {
                cv.put("merchant", m);
            }
            String cat = category == null ? "" : category.trim();
            if (!cat.isEmpty() && !"其他".equals(cat) && !"收入".equals(cat)) {
                String old = cur.category == null ? "" : cur.category.trim();
                if (old.isEmpty() || "其他".equals(old) || "收入".equals(old)) cv.put("category", cat);
            }
            String no = tradeNo == null ? "" : tradeNo.trim();
            if (!no.isEmpty() && (cur.tradeNo == null || cur.tradeNo.trim().isEmpty())) {
                cv.put("trade_no", no);
            }
            String ac = appCat == null ? "" : appCat.trim();
            if (!ac.isEmpty() && (cur.appCat == null || cur.appCat.trim().isEmpty())) {
                cv.put("app_cat", ac);
            }
            if (cur.origin == null || cur.origin.trim().isEmpty()) {
                String o = AutoDedup.inferOrigin("", cur.source, AutoDedup.rawKind(cur.raw));
                cv.put("origin", o);
            }
            if (cv.size() == 0) return 0;
            return getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(txnId)});
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "enrichAutoRow failed");
            return -1;
        }
    }

    private int enrichFromEvent(long txnId, AutoDedup.Event e, Txn t) {
        return enrichAutoRow(txnId,
                e.merchant == null ? (t == null ? "" : t.merchant) : e.merchant,
                (e.category == null || e.category.isEmpty()) && t != null ? t.category : e.category,
                e.tradeNo, e.appCat);
    }

    private int enrichFromPending(long txnId, AutoDedup.Pending p) {
        return enrichAutoRow(txnId, p.merchant, p.category, p.tradeNo, p.appCat);
    }

    /**
     * A05/A06 自动捕获统一入口：在同一个 WRITE_LOCK 内完成查重、写入/补全/待确认，
     * 并原子记录事件身份。返回明确的新增成功/补全成功/重复/待确认/写入失败。
     * 失败时不写事件身份、不写待确认，同一事件可安全重试。
     */
    public AutoDedup.WriteResult applyAuto(AutoDedup.Event e, Txn t, String fp) {
        if (e == null || t == null) return failed("INVALID");
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase sql = getWritableDatabase();
                sql.beginTransaction();
                try {
                    AutoDedup.WriteResult result = applyUnderLock(e, t, fp);
                    if (!result.failed()) sql.setTransactionSuccessful();
                    return result;
                } finally {
                    sql.endTransaction();
                }
            } catch (RuntimeException failure) {
                android.util.Log.e("AutoLedger", "Automatic write failed");
                return failed("APPLY_EXCEPTION");
            }
        }
    }

    private AutoDedup.WriteResult applyUnderLock(AutoDedup.Event e, Txn t, String fp) {
        if (!e.eventId.isEmpty()) {
            AutoDedup.Pending p = pendingByEventId(e.eventId, true);
            if (p != null) return wr(AutoDedup.WRITE_PENDING, 0, p.id, "PENDING_EXISTS", p.conflict);
        }
        AutoDedup.Decision d = AutoDedup.decide(e, eventRows(e), tradeRows(e.tradeNo), nearRows(e));
        if (d.action == AutoDedup.ACTION_PENDING) {
            AutoDedup.Pending resolved = resolvedPending(e.eventId, e.cents, e.kind);
            if (resolved != null)
                return wr(AutoDedup.WRITE_DUPLICATE, 0, resolved.id, "PENDING_ALREADY_RESOLVED", "");
            long pid = insertPending(e, t, d);
            return pid <= 0 ? failed("PENDING_INSERT_FAILED")
                    : wr(AutoDedup.WRITE_PENDING, 0, pid, d.reason, d.conflict);
        }
        long id = d.targetId;
        int status;
        switch (d.action) {
            case AutoDedup.ACTION_DUPLICATE:
                status = AutoDedup.WRITE_DUPLICATE;
                break;
            case AutoDedup.ACTION_ENRICH:
                if (enrichFromEvent(id, e, t) <= 0) return failed("ENRICH_FAILED");
                status = AutoDedup.WRITE_ENRICHED;
                break;
            case AutoDedup.ACTION_NEW:
                id = rawInsert(t, fp);
                if (id <= 0) return failed("INSERT_FAILED");
                status = AutoDedup.WRITE_ADDED;
                break;
            default: return failed("UNKNOWN_DECISION");
        }
        if (id <= 0 || !mapEvent(e.eventId, id)) return failed("EVENT_MAP_FAILED");
        return wr(status, id, 0, d.reason, d.conflict);
    }

    private long insertPending(AutoDedup.Event e, Txn t, AutoDedup.Decision d) {
        return insertPendingWithReason(e, t, d.reason, d.conflict);
    }

    private long insertPendingWithReason(AutoDedup.Event e, Txn t, String reason, String conflict) {
        try {
            long now = System.currentTimeMillis();
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("ts", e.ts);
            cv.put("cents", e.cents);
            cv.put("kind", e.kind);
            cv.put("source", e.source);
            cv.put("channel", e.channel == null ? "" : e.channel);
            cv.put("origin", AutoDedup.originOf(e));
            cv.put("app_cat", e.appCat == null ? "" : e.appCat);
            cv.put("event_id", e.eventId == null ? "" : e.eventId);
            cv.put("merchant", t.merchant == null ? "" : t.merchant);
            cv.put("category", t.category == null || t.category.isEmpty() ? "其他" : t.category);
            cv.put("trade_no", e.tradeNo == null ? "" : e.tradeNo);
            cv.put("reason", reason == null ? "" : reason);
            cv.put("conflict", conflict == null ? "" : conflict);
            cv.put("status", AutoDedup.PENDING_OPEN);
            cv.put("created", now);
            cv.put("updated", now);
            return getWritableDatabase().insert("auto_pending", null, cv);
        } catch (Throwable t0) {
            android.util.Log.e("AutoLedger", "insertPending failed");
            return -1;
        }
    }

    /**
     * A03：补查时遇到“通知时间有歧义”的支付候选，不自动回灌，交给用户待确认核对
     * （保留为新账 / 关联已有账 / 暂不处理）。同一事件重投/再补查不重复建待确认。
     */
    public AutoDedup.WriteResult pendingForReview(AutoDedup.Event e, Txn t, String reason) {
        if (e == null || t == null) return failed("INVALID");
        synchronized (WRITE_LOCK) {
            try {
                if (!e.eventId.isEmpty()) {
                    if (mappedTxnId(e.eventId) > 0) {
                        return wr(AutoDedup.WRITE_DUPLICATE, mappedTxnId(e.eventId), 0,
                                "EVENT_ALREADY_MAPPED", "");
                    }
                    AutoDedup.Pending p = pendingByEventId(e.eventId, true);
                    if (p != null) {
                        return wr(AutoDedup.WRITE_PENDING, 0, p.id, "PENDING_EXISTS", p.conflict);
                    }
                }
                String r = reason == null || reason.isEmpty()
                        ? AutoDedup.R_BACKFILL_AMBIGUOUS : reason;
                long pid = insertPendingWithReason(e, t, r, r);
                if (pid <= 0) return failed("PENDING_INSERT_FAILED");
                return wr(AutoDedup.WRITE_PENDING, 0, pid, r, r);
            } catch (Throwable t0) {
                android.util.Log.e("AutoLedger", "pendingForReview failed");
                return failed("PENDING_EXCEPTION");
            }
        }
    }

    private AutoDedup.Pending readPending(Cursor c) {
        AutoDedup.Pending p = new AutoDedup.Pending();
        p.id = c.getLong(c.getColumnIndexOrThrow("id"));
        p.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
        p.cents = c.getLong(c.getColumnIndexOrThrow("cents"));
        p.kind = c.getInt(c.getColumnIndexOrThrow("kind"));
        p.source = c.getInt(c.getColumnIndexOrThrow("source"));
        p.channel = c.getString(c.getColumnIndexOrThrow("channel"));
        p.origin = c.getString(c.getColumnIndexOrThrow("origin"));
        p.appCat = c.getString(c.getColumnIndexOrThrow("app_cat"));
        p.eventId = c.getString(c.getColumnIndexOrThrow("event_id"));
        p.merchant = c.getString(c.getColumnIndexOrThrow("merchant"));
        p.category = c.getString(c.getColumnIndexOrThrow("category"));
        p.tradeNo = c.getString(c.getColumnIndexOrThrow("trade_no"));
        p.reason = c.getString(c.getColumnIndexOrThrow("reason"));
        p.conflict = c.getString(c.getColumnIndexOrThrow("conflict"));
        p.status = c.getInt(c.getColumnIndexOrThrow("status"));
        p.created = c.getLong(c.getColumnIndexOrThrow("created"));
        p.updated = c.getLong(c.getColumnIndexOrThrow("updated"));
        return p;
    }

    private AutoDedup.Pending pendingByEventId(String eventId, boolean includeDeferred) {
        String id = eventId == null ? "" : eventId.trim();
        if (id.isEmpty()) return null;
        try {
            String sql = "SELECT * FROM auto_pending WHERE event_id=? AND status"
                    + (includeDeferred ? " IN (0,3)" : "=0") + " ORDER BY id DESC LIMIT 1";
            Cursor c = getReadableDatabase().rawQuery(sql, new String[]{id});
            AutoDedup.Pending p = c.moveToFirst() ? readPending(c) : null;
            c.close();
            return p;
        } catch (Throwable t) {
            throw new IllegalStateException("pending lookup failed", t);
        }
    }

    /** 同一事件身份已处理（保留为新账/关联已有账）的待确认记录；用于冲突重投不再新建待确认。 */
    private AutoDedup.Pending resolvedPending(String eventId, long cents, int kind) {
        String id = eventId == null ? "" : eventId.trim();
        if (id.isEmpty()) return null;
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM auto_pending WHERE event_id=? AND status IN (1,2) "
                            + "AND cents=? AND kind=? ORDER BY id DESC LIMIT 1",
                    new String[]{id, String.valueOf(cents), String.valueOf(kind)});
            AutoDedup.Pending p = c.moveToFirst() ? readPending(c) : null;
            c.close();
            return p;
        } catch (Throwable t) {
            throw new IllegalStateException("pending lookup failed", t);
        }
    }

    public AutoDedup.Pending pendingById(long id) {
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM auto_pending WHERE id=? LIMIT 1", new String[]{String.valueOf(id)});
            AutoDedup.Pending p = c.moveToFirst() ? readPending(c) : null;
            c.close();
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 待确认记录：0=待处理，3=已暂不处理；最新在前。 */
    public List<AutoDedup.Pending> pendingList(boolean includeDeferred) {
        List<AutoDedup.Pending> out = new ArrayList<AutoDedup.Pending>();
        try {
            String sql = "SELECT * FROM auto_pending WHERE status"
                    + (includeDeferred ? " IN (0,3)" : "=0") + " ORDER BY (status=3) ASC, id DESC LIMIT 100";
            Cursor c = getReadableDatabase().rawQuery(sql, null);
            while (c.moveToNext()) out.add(readPending(c));
            c.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "pendingList failed");
        }
        return out;
    }

    public int pendingOpenCount() {
        return pendingCount(0);
    }

    public int pendingDeferredCount() {
        return pendingCount(3);
    }

    private int pendingCount(int status) {
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT COUNT(*) FROM auto_pending WHERE status=?",
                    new String[]{String.valueOf(status)});
            c.moveToFirst();
            int n = c.getInt(0);
            c.close();
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 关联已有账时列出同额同向、时间接近的候选（最新在前，最多 limit 条）。 */
    public List<Txn> pendingCandidates(AutoDedup.Pending p, int limit) {
        List<Txn> out = new ArrayList<Txn>();
        if (p == null) return out;
        int lim = limit <= 0 ? 8 : Math.min(limit, 20);
        java.util.Set<Long> seen = new java.util.HashSet<Long>();
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT * FROM txn WHERE cents=? AND kind=? AND ts>=? AND ts<=? "
                            + "ORDER BY ABS(ts-?) ASC, id DESC LIMIT " + lim,
                    new String[]{String.valueOf(p.cents), String.valueOf(p.kind),
                            String.valueOf(p.ts - 600000L), String.valueOf(p.ts + 600000L),
                            String.valueOf(p.ts)});
            while (c.moveToNext()) {
                Txn t = read(c);
                if (seen.add(Long.valueOf(t.id))) out.add(t);
            }
            c.close();
            // 金额/交易号冲突的待确认：原始账本行可能金额不同，按事件身份/交易号补进候选，
            // 让用户能“关联已有账”而不是只能新增。
            if (!p.eventId.isEmpty()) {
                Cursor c2 = getReadableDatabase().rawQuery(
                        "SELECT t.* FROM auto_event a JOIN txn t ON t.id=a.txn_id WHERE a.event_id=? LIMIT 3",
                        new String[]{p.eventId});
                while (c2.moveToNext()) {
                    Txn t = read(c2);
                    if (seen.add(Long.valueOf(t.id))) out.add(t);
                }
                c2.close();
            }
            if (!p.tradeNo.isEmpty()) {
                Cursor c3 = getReadableDatabase().rawQuery(
                        "SELECT * FROM txn WHERE trade_no=? LIMIT 3", new String[]{p.tradeNo});
                while (c3.moveToNext()) {
                    Txn t = read(c3);
                    if (seen.add(Long.valueOf(t.id))) out.add(t);
                }
                c3.close();
            }
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "pendingCandidates failed");
        }
        if (out.size() > lim) {
            return new ArrayList<Txn>(out.subList(0, lim));
        }
        return out;
    }

    private Txn pendingToTxn(AutoDedup.Pending p) {
        Txn t = new Txn();
        t.ts = p.ts;
        t.cents = p.cents;
        t.kind = p.kind;
        t.category = p.category == null || p.category.isEmpty() ? "其他" : p.category;
        t.merchant = p.merchant == null ? "" : p.merchant;
        t.note = "";
        t.source = 0;
        t.raw = "auto:pending";
        t.origin = p.origin == null || p.origin.isEmpty() ? AutoDedup.ORIGIN_NOTIFY : p.origin;
        t.appCat = p.appCat == null ? "" : p.appCat;
        t.tradeNo = p.tradeNo == null ? "" : p.tradeNo;
        return t;
    }

    private int setPendingStatus(long id, int status) {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("status", status);
            cv.put("updated", System.currentTimeMillis());
            return getWritableDatabase().update("auto_pending", cv, "id=? AND status IN (0,3)",
                    new String[]{String.valueOf(id)});
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 待确认动作“保留为新账”：用户明确要求新增，跳过自动去重；仍用事务保证
     * 账本行 + 事件身份 + 待确认状态原子完成。失败不改状态，可重试。
     */
    public AutoDedup.WriteResult resolvePendingNew(long pendingId) {
        synchronized (WRITE_LOCK) {
            try {
                AutoDedup.Pending p = pendingById(pendingId);
                if (p == null) return failed("PENDING_MISSING");
                if (p.status == AutoDedup.PENDING_RESOLVED_NEW
                        || p.status == AutoDedup.PENDING_RESOLVED_LINK) {
                    return wr(AutoDedup.WRITE_DUPLICATE, 0, p.id, "ALREADY_RESOLVED", "");
                }
                // 注意：事件身份可能已映射到原账本行（金额/商户冲突的待确认）。
                // 用户明确选择“保留为新账”时允许新增一笔；此时不抢走原事件映射，
                // 后续同一事件重投仍命中原账本行，不会第三次新增。
                long mapped = p.eventId.isEmpty() ? 0 : mappedTxnId(p.eventId);
                boolean needMap = !p.eventId.isEmpty() && mapped == 0;
                Txn t = pendingToTxn(p);
                String fp = "pending|" + p.id + "|" + (p.eventId == null ? "" : p.eventId);
                SQLiteDatabase wdb = getWritableDatabase();
                long id = -1;
                boolean ok = false;
                wdb.beginTransaction();
                try {
                    id = rawInsert(t, fp);
                    if (id > 0 && (!needMap || mapEvent(p.eventId, id))) {
                        int rows = setPendingStatus(p.id, AutoDedup.PENDING_RESOLVED_NEW);
                        if (rows == 1) {
                            wdb.setTransactionSuccessful();
                            ok = true;
                        }
                    }
                } catch (Throwable ex) {
                    android.util.Log.e("AutoLedger", "resolvePendingNew failed");
                } finally {
                    try { wdb.endTransaction(); } catch (Throwable ignored) {}
                }
                if (!ok) return failed("RESOLVE_FAILED");
                return wr(AutoDedup.WRITE_ADDED, id, p.id, "PENDING_NEW", "");
            } catch (Throwable t0) {
                return failed("RESOLVE_EXCEPTION");
            }
        }
    }

    /**
     * 待确认动作“关联已有账”：把事件身份关联到用户选中的账本行，并只补空白字段，
     * 不覆盖已有商户/分类/金额/方向/交易号；用户改过的原账不被改写。
     */
    public AutoDedup.WriteResult resolvePendingLink(long pendingId, long targetTxnId) {
        synchronized (WRITE_LOCK) {
            try {
                AutoDedup.Pending p = pendingById(pendingId);
                if (p == null) return failed("PENDING_MISSING");
                if (p.status == AutoDedup.PENDING_RESOLVED_NEW
                        || p.status == AutoDedup.PENDING_RESOLVED_LINK) {
                    return wr(AutoDedup.WRITE_DUPLICATE, 0, p.id, "ALREADY_RESOLVED", "");
                }
                Txn target = txnById(targetTxnId);
                if (target == null) return failed("TARGET_MISSING");
                // 事件身份可能已映射到原账本行；用户明确选择关联到另一笔时，只补目标行的空白字段
                // 并记录本次处理，不改写原事件映射（不抢身份、不制造第三笔）。
                long mapped = p.eventId.isEmpty() ? 0 : mappedTxnId(p.eventId);
                boolean needMap = !p.eventId.isEmpty() && mapped == 0;
                SQLiteDatabase wdb = getWritableDatabase();
                boolean ok = false;
                wdb.beginTransaction();
                try {
                    int rows = enrichFromPending(targetTxnId, p);
                    if (rows >= 0 && (!needMap || mapEvent(p.eventId, targetTxnId))) {
                        int st = setPendingStatus(p.id, AutoDedup.PENDING_RESOLVED_LINK);
                        if (st == 1) {
                            wdb.setTransactionSuccessful();
                            ok = true;
                        }
                    }
                } catch (Throwable ex) {
                    android.util.Log.e("AutoLedger", "resolvePendingLink failed");
                } finally {
                    try { wdb.endTransaction(); } catch (Throwable ignored) {}
                }
                if (!ok) return failed("RESOLVE_FAILED");
                return wr(AutoDedup.WRITE_ENRICHED, targetTxnId, p.id, "PENDING_LINK", "");
            } catch (Throwable t0) {
                return failed("RESOLVE_EXCEPTION");
            }
        }
    }

    /** 待确认动作“暂不处理”：只改状态，不写账；之后可重新打开再决定。 */
    public boolean deferPending(long pendingId) {
        synchronized (WRITE_LOCK) {
            return setPendingStatus(pendingId, AutoDedup.PENDING_DEFERRED) == 1;
        }
    }

    public boolean reopenPending(long pendingId) {
        synchronized (WRITE_LOCK) {
            try {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put("status", AutoDedup.PENDING_OPEN);
                cv.put("updated", System.currentTimeMillis());
                return getWritableDatabase().update("auto_pending", cv, "id=? AND status=?",
                        new String[]{String.valueOf(pendingId),
                                String.valueOf(AutoDedup.PENDING_DEFERRED)}) == 1;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    // ---------- A02 脱敏诊断（最多 100 条；清空不影响账本） ----------

    public void diag(String channel, String appCat, String code, int retry, String corr) {
        try {
            Diag.Entry e = Diag.entry(System.currentTimeMillis(), channel, appCat, code, retry, corr);
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("ts", e.ts);
            cv.put("channel", e.channel);
            cv.put("app_cat", e.appCat);
            cv.put("code", e.code);
            cv.put("retry", e.retry);
            cv.put("corr", e.corr);
            getWritableDatabase().insert("diag", null, cv);
            getWritableDatabase().execSQL(
                    "DELETE FROM diag WHERE id NOT IN (SELECT id FROM diag ORDER BY id DESC LIMIT "
                            + Diag.CAPACITY + ")");
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "diag failed");
        }
    }

    /** 最新在前；只返回固定字段，读取时再次白名单归一化。 */
    public List<Diag.Entry> diagList(int limit) {
        int lim = limit <= 0 ? Diag.CAPACITY : Math.min(limit, Diag.CAPACITY);
        List<Diag.Entry> out = new ArrayList<Diag.Entry>();
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT ts, channel, app_cat, code, retry, corr FROM diag ORDER BY id DESC LIMIT " + lim,
                    null);
            while (c.moveToNext()) {
                out.add(Diag.entry(c.getLong(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getInt(4), c.getString(5)));
            }
            c.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "diagList failed");
        }
        return out;
    }

    public int countDiag() {
        try {
            Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM diag", null);
            c.moveToFirst();
            int n = c.getInt(0);
            c.close();
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 只清诊断，不动账本、待确认或旧 rawlog。 */
    public void clearDiag() {
        try {
            getWritableDatabase().delete("diag", null, null);
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "clearDiag failed");
        }
    }

    // ---------- 读 ----------

    private Txn read(Cursor c) {
        Txn t = new Txn();
        t.id = c.getLong(c.getColumnIndexOrThrow("id"));
        t.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
        t.cents = c.getLong(c.getColumnIndexOrThrow("cents"));
        t.kind = c.getInt(c.getColumnIndexOrThrow("kind"));
        t.category = c.getString(c.getColumnIndexOrThrow("category"));
        t.merchant = c.getString(c.getColumnIndexOrThrow("merchant"));
        t.note = c.getString(c.getColumnIndexOrThrow("note"));
        t.source = c.getInt(c.getColumnIndexOrThrow("source"));
        t.raw = c.getString(c.getColumnIndexOrThrow("raw"));
        int sci = c.getColumnIndex("src_cat");
        t.srcCat = sci < 0 ? "" : c.getString(sci);
        int tni = c.getColumnIndex("trade_no");
        t.tradeNo = tni < 0 ? "" : c.getString(tni);
        int oi = c.getColumnIndex("origin");
        t.origin = oi < 0 || c.getString(oi) == null ? "" : c.getString(oi);
        if (t.origin.isEmpty()) {
            int rk = AutoDedup.rawKind(t.raw);
            t.origin = AutoDedup.inferOrigin("", t.source, rk);
        }
        int aci = c.getColumnIndex("app_cat");
        t.appCat = aci < 0 || c.getString(aci) == null ? "" : c.getString(aci);
        return t;
    }

    TrendSeries expenseTrend(long from, long to, int period) {
        TrendSeries result = new TrendSeries(from, period);
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT ts,cents FROM txn WHERE kind=0 AND ts>=? AND ts<? ORDER BY ts",
                new String[]{Long.toString(from), Long.toString(to)})) {
            while (rows.moveToNext()) result.addSorted(rows.getLong(0), rows.getLong(1));
        }
        return result;
    }

    public List<Txn> listRange(long from, long to) {
        List<Txn> out = new ArrayList<Txn>();
        Cursor c = getReadableDatabase().query("txn", null, "ts>=? AND ts<?",
                new String[]{String.valueOf(from), String.valueOf(to)}, null, null, "ts DESC, id DESC");
        while (c.moveToNext()) out.add(read(c));
        c.close();
        return out;
    }

    public List<Txn> listAll() {
        List<Txn> out = new ArrayList<Txn>();
        Cursor c = getReadableDatabase().query("txn", null, null, null, null, null, "ts DESC, id DESC");
        while (c.moveToNext()) out.add(read(c));
        c.close();
        return out;
    }

    /** 返回 {支出分, 收入分}。 */
    public long[] sums(long from, long to) {
        long[] r = new long[]{0, 0};
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT kind, SUM(cents) FROM txn WHERE ts>=? AND ts<? GROUP BY kind",
                new String[]{String.valueOf(from), String.valueOf(to)});
        while (c.moveToNext()) {
            int k = c.getInt(0);
            long v = c.getLong(1);
            if (k == 0) r[0] = v;
            else if (k == 1) r[1] = v;
        }
        c.close();
        return r;
    }

    /** 某类型下的分类汇总，按金额降序。元素为 {分类名, 金额分}。 */
    public List<Object[]> categoryTotals(long from, long to, int kind) {
        List<Object[]> out = new ArrayList<Object[]>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT category, SUM(cents) AS s FROM txn WHERE ts>=? AND ts<? AND kind=?"
                        + " GROUP BY category ORDER BY s DESC",
                new String[]{String.valueOf(from), String.valueOf(to), String.valueOf(kind)});
        while (c.moveToNext()) {
            out.add(new Object[]{c.getString(0), Long.valueOf(c.getLong(1))});
        }
        c.close();
        return out;
    }

    public int count(long from, long to) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM txn WHERE ts>=? AND ts<?",
                new String[]{String.valueOf(from), String.valueOf(to)});
        c.moveToFirst();
        int n = c.getInt(0);
        c.close();
        return n;
    }

    public int countAll() {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM txn", null);
        c.moveToFirst();
        int n = c.getInt(0);
        c.close();
        return n;
    }

    // ---------- 商户记忆：同一商户你改过一次分类，以后就按这个来 ----------

    private static String normMerchant(String merchant) {
        if (merchant == null) return "";
        String s = merchant.trim().toLowerCase(java.util.Locale.US);
        return s.length() < 2 ? "" : s;
    }

    /** 没有记忆时返回空串。 */
    public String categoryForMerchant(String merchant) {
        String key = normMerchant(merchant);
        if (key.isEmpty()) return "";
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT category FROM merchant_rule WHERE merchant=? LIMIT 1", new String[]{key});
            String v = c.moveToFirst() ? c.getString(0) : "";
            c.close();
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 用户手动修正分类时调用。商户太短（<2 字）不记，避免脏数据。 */
    public void rememberMerchant(String merchant, String category) {
        String key = normMerchant(merchant);
        if (key.isEmpty() || category == null || category.isEmpty()) return;
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("merchant", key);
            cv.put("category", category);
            cv.put("updated", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("merchant_rule", null, cv,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "rememberMerchant failed: " + t, t);
        }
    }

    /**
     * 截图 OCR 商户名纠错：优先商户记忆（用户确认过的），其次账本历史商户（按出现次数）。
     * 找不到高置信匹配就原样返回。
     */
    public MerchantFix.Result fixMerchant(String ocr) {
        java.util.List<String> memory = new java.util.ArrayList<String>();
        java.util.List<String> history = new java.util.ArrayList<String>();
        try {
            Cursor c = getReadableDatabase().rawQuery("SELECT merchant FROM merchant_rule", null);
            while (c.moveToNext()) {
                String m = c.getString(0);
                if (m != null && !m.isEmpty()) memory.add(m);
            }
            c.close();
            Cursor c2 = getReadableDatabase().rawQuery(
                    "SELECT merchant, COUNT(*) c FROM txn WHERE merchant<>'' "
                            + "GROUP BY merchant ORDER BY c DESC LIMIT 150", null);
            while (c2.moveToNext()) {
                String m = c2.getString(0);
                if (m != null && !m.isEmpty()) history.add(m);
            }
            c2.close();
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "fixMerchant load failed: " + t, t);
        }
        return MerchantFix.fix(ocr, memory, history);
    }

    /** 某个商户在账本历史里最常用的分类（优先非「其他」）；没有返回 ""。 */
    public String historyCategory(String merchant) {
        String key = normMerchant(merchant);
        if (key.isEmpty()) return "";
        try {
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT category, COUNT(*) c FROM txn WHERE LOWER(merchant)=? AND category<>'' "
                            + "GROUP BY category ORDER BY (category='其他') ASC, c DESC LIMIT 1",
                    new String[]{key});
            String v = c.moveToFirst() ? c.getString(0) : "";
            c.close();
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }
    /** 记忆优先，没有就用默认分类。 */
    public String resolveCategory(String merchant, String fallback) {
        String remembered = categoryForMerchant(merchant);
        return remembered.isEmpty() ? fallback : remembered;
    }

    public int countMerchantRules() {
        try {
            Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM merchant_rule", null);
            c.moveToFirst();
            int n = c.getInt(0);
            c.close();
            return n;
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "countMerchantRules failed: " + t, t);
            return 0;
        }
    }

    public void clearMerchantRules() {
        try {
            getWritableDatabase().delete("merchant_rule", null, null);
        } catch (Throwable ignored) {
        }
    }

    /** 按当前关键词规则重算已有账目的分类；有商户记忆的以记忆为准。返回改变的条数。 */
    public int reclassify() {
        List<Object[]> rows = new ArrayList<Object[]>();
        Cursor c = getReadableDatabase().query("txn",
                new String[]{"id", "merchant", "note", "kind", "category", "src_cat"},
                null, null, null, null, null);
        while (c.moveToNext()) {
            rows.add(new Object[]{Long.valueOf(c.getLong(0)), c.getString(1),
                    c.getString(2), Integer.valueOf(c.getInt(3)), c.getString(4),
                    c.getString(5) == null ? "" : c.getString(5)});
        }
        c.close();

        int changed = 0;
        for (Object[] r : rows) {
            long id = ((Long) r[0]).longValue();
            String merchant = (String) r[1];
            String note = (String) r[2];
            int kind = ((Integer) r[3]).intValue();
            String oldCat = (String) r[4];
            String srcCat = (String) r[5];
            // 原件自带的分类（支付宝「交易分类」）也算一条线索，不能丢
            String newCat = resolveCategory(merchant,
                    Rules.guessCategory(merchant, srcCat + " " + note, kind));
            // 只做加法：关键词没命中（→其他）时不覆盖已有的具体分类，
            // 否则会把原件给的好分类冲掉（实测会一次改坏 30+ 条）。
            if ("其他".equals(newCat) && !"其他".equals(oldCat)) continue;
            if (!newCat.equals(oldCat)) {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put("category", newCat);
                getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(id)});
                changed++;
            }
        }
        return changed;
    }

    // ---------- 原始通知日志（用来校准解析规则） ----------

    public void logRaw(long ts, String pkg, String title, String body, boolean matched, String reason) {
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put("ts", ts);
        cv.put("pkg", pkg == null ? "" : pkg);
        cv.put("title", title == null ? "" : title);
        cv.put("body", body == null ? "" : body);
        cv.put("matched", matched ? 1 : 0);
        cv.put("reason", reason == null ? "" : reason);
        getWritableDatabase().insert("rawlog", null, cv);
        // 只保留最近 500 条
        getWritableDatabase().execSQL(
                "DELETE FROM rawlog WHERE id NOT IN (SELECT id FROM rawlog ORDER BY id DESC LIMIT 500)");
    }

    /** 元素为 {ts, pkg, title, body, matched, reason}。 */
    public List<Object[]> listRaw(int limit) {
        List<Object[]> out = new ArrayList<Object[]>();
        Cursor c = getReadableDatabase().query("rawlog", null, null, null, null, null,
                "id DESC", String.valueOf(limit));
        while (c.moveToNext()) {
            out.add(new Object[]{
                    Long.valueOf(c.getLong(c.getColumnIndexOrThrow("ts"))),
                    c.getString(c.getColumnIndexOrThrow("pkg")),
                    c.getString(c.getColumnIndexOrThrow("title")),
                    c.getString(c.getColumnIndexOrThrow("body")),
                    Integer.valueOf(c.getInt(c.getColumnIndexOrThrow("matched"))),
                    c.getString(c.getColumnIndexOrThrow("reason"))});
        }
        c.close();
        return out;
    }

    public int countRaw() {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM rawlog", null);
        c.moveToFirst();
        int n = c.getInt(0);
        c.close();
        return n;
    }

    public long lastMatchedTs() {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT MAX(ts) FROM rawlog WHERE matched=1", null);
        c.moveToFirst();
        long v = c.getLong(0);
        c.close();
        return v;
    }
}
