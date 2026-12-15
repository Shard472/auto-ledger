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
        super(c, "ledger.db", null, 4);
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
    }

    private static void createMerchantTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS merchant_rule("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "merchant TEXT NOT NULL UNIQUE,"
                + "category TEXT NOT NULL,"
                + "updated INTEGER NOT NULL DEFAULT 0)");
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
    }

    // ---------- 写 ----------

    /** 写操作串行化：通知监听和读屏可能同时触发，避免「两边都查不到重复，然后各插一条」 */
    private static final Object WRITE_LOCK = new Object();

    /** 指纹已存在时返回 -1。 */
    public long insert(Txn t, String fp) {
        if (!fp.isEmpty() && existsFp(fp)) return -1;
        return rawInsert(t, fp);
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
        cv.put("fp", fp);
        return getWritableDatabase().insert("txn", null, cv);
    }

    /**
     * 通知捕获用：原子插入。
     * 指纹重复、或读屏已经先记下同一笔（同额同向 + 时间窗内），都返回 -1。
     */
    public long insertAuto(Txn t, String fp, long windowMs) {
        synchronized (WRITE_LOCK) {
            if (!fp.isEmpty() && existsFp(fp)) return -1;
            if (existsScreenRecord(t.cents, t.kind, t.ts - windowMs, t.ts + windowMs)) return -1;
            // 同一条通知隔一分钟又被系统重投，指纹会变，用正文兜一下
            if (!t.raw.isEmpty()
                    && existsSameRaw(t.raw, t.ts - 600000L, t.ts + 600000L)) return -1;
            return rawInsert(t, fp);
        }
    }

    /** 强制插入（用户确认「仍然记入」时用）：跳过所有去重检查 */
    public long insertForced(Txn t) {
        return rawInsert(t, "force|" + t.ts + "|" + t.cents + "|" + t.kind + "|" + System.nanoTime());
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

    /** 读屏用：原子插入。时间窗内已有任何同额同向记录（多半是通知先记的）就返回 -1，交给调用方去补全。 */
    public long insertScreen(Txn t, String fp, long windowMs) {
        synchronized (WRITE_LOCK) {
            if (!fp.isEmpty() && existsFp(fp)) return -1;
            if (findNearbyAny(t.cents, t.kind, t.ts - windowMs, t.ts + windowMs) > 0) return -1;
            return rawInsert(t, fp);
        }
    }

    public void update(Txn t) {
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put("ts", t.ts);
        cv.put("cents", t.cents);
        cv.put("kind", t.kind);
        cv.put("category", t.category);
        cv.put("merchant", t.merchant);
        cv.put("note", t.note);
        getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(t.id)});
    }

    public void delete(long id) {
        getWritableDatabase().delete("txn", "id=?", new String[]{String.valueOf(id)});
    }

    public void deleteAll() {
        getWritableDatabase().delete("txn", null, null);
        getWritableDatabase().delete("rawlog", null, null);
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
    public void enrichImport(long id, String merchant, String category, String note, String srcCat) {
        enrich(id, merchant, category, note, srcCat, false);
    }

    private void enrich(long id, String merchant, String category, String note, String srcCat,
                        boolean replaceMerchant) {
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
                getWritableDatabase().update("txn", cv, "id=?", new String[]{String.valueOf(id)});
            }
        } catch (Throwable t) {
            android.util.Log.e("AutoLedger", "enrich failed: " + t, t);
        }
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
     * 合并「读屏 + 通知」重复：同额同向、时间窗内，读屏那条并入另一条（补商户/分类），然后删掉读屏那条。
     * 只处理 raw 以 screen: 开头的记录，不会动两份账单里本来就存在的真实同额交易。
     *
     * @return 合并掉（删除）的条数
     */
    public int mergeScreenDuplicates(long windowMs) {
        int merged = 0;
        synchronized (WRITE_LOCK) {
            java.util.List<long[]> screens = new java.util.ArrayList<long[]>();
            java.util.List<String[]> screenInfo = new java.util.ArrayList<String[]>();
            Cursor c = getReadableDatabase().rawQuery(
                    "SELECT id, ts, cents, kind, category, merchant FROM txn "
                            + "WHERE raw LIKE 'screen:%' ORDER BY ts", null);
            while (c.moveToNext()) {
                screens.add(new long[]{c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3)});
                screenInfo.add(new String[]{c.getString(4), c.getString(5)});
            }
            c.close();
            for (int i = 0; i < screens.size(); i++) {
                long[] s = screens.get(i);
                String merchant = screenInfo.get(i)[1];
                String category = screenInfo.get(i)[0];
                long other = findNearbyAny(s[2], (int) s[3], s[1] - windowMs, s[1] + windowMs);
                if (other > 0 && other != s[0]) {
                    enrich(other, merchant, category, "", "");
                    getWritableDatabase().delete("txn", "id=?", new String[]{String.valueOf(s[0])});
                    merged++;
                }
            }
        }
        return merged;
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
        return t;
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
