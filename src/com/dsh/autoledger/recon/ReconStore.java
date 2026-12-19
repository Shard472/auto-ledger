package com.dsh.autoledger.recon;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.dsh.autoledger.Db;
import java.io.File;
import java.util.HashMap;
import java.util.Map;

/** New links live in the same SQLite transaction as the ledger. Read v1 once, without writing it. */
public final class ReconStore implements ReconLinks {
    private final Db ledger;
    private final File legacy;
    private boolean failedWrite;

    public static ReconStore get(Context c) {
        return new ReconStore(Db.get(c), c.getDatabasePath("recon.db"));
    }

    private ReconStore(Db ledger, File legacy) {
        this.ledger = ledger;
        this.legacy = legacy;
    }

    private void ensureTable(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='recon_link'", null)) {
            if (c.moveToFirst()) return;
        }
        db.execSQL("CREATE TABLE recon_link("
                + "row_fp TEXT PRIMARY KEY,"
                + "file_fp TEXT NOT NULL DEFAULT '',"
                + "line_no INTEGER NOT NULL DEFAULT 0,"
                + "trade_no TEXT NOT NULL DEFAULT '',"
                + "ts INTEGER NOT NULL DEFAULT 0,"
                + "cents INTEGER NOT NULL DEFAULT 0,"
                + "kind INTEGER NOT NULL DEFAULT 0,"
                + "merchant TEXT NOT NULL DEFAULT '',"
                + "action INTEGER NOT NULL DEFAULT 0,"
                + "ledger_id INTEGER NOT NULL DEFAULT 0,"
                + "updated INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_recon_link_ledger ON recon_link(ledger_id)");
        if (legacy.isFile()) {
            try (SQLiteDatabase old = SQLiteDatabase.openDatabase(
                    legacy.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                for (Link link : readAll(old).values()) write(db, link);
            }
        }
    }

    @Override public Map<String, Link> loadAll() {
        SQLiteDatabase sql = ledger.getReadableDatabase();
        if (sql.inTransaction()) return readAll(sql);
        return ledger.writeBatch(new Db.LedgerWork<Map<String, Link>>() {
            @Override public Map<String, Link> run(SQLiteDatabase db) {
                ensureTable(db);
                return readAll(db);
            }
        });
    }

    /** The engine can report a per-row error; never commit a row without its link. */
    public ReconCommit.Result commit(final ReconCommit.Request request) {
        return ledger.writeBatch(new Db.LedgerWork<ReconCommit.Result>() {
            @Override public ReconCommit.Result run(SQLiteDatabase sql) {
                ensureTable(sql);
                failedWrite = false;
                ReconCommit.Result result = ReconEngine.commit(request, new DbLedger(ledger), ReconStore.this);
                if (failedWrite || !result.missingLinks.isEmpty()) throw new LinkRollback();
                return result;
            }
        });
    }

    static final class LinkRollback extends RuntimeException {}

    private static Map<String, Link> readAll(SQLiteDatabase sql) {
        Map<String, Link> out = new HashMap<String, Link>();
        Cursor c = null;
        try {
            c = sql.rawQuery(
                    "SELECT row_fp,file_fp,line_no,trade_no,ts,cents,kind,merchant,action,ledger_id,updated FROM recon_link",
                    null);
            while (c.moveToNext()) {
                Link l = new Link();
                l.rowFp = c.getString(0);
                l.fileFp = c.getString(1);
                l.lineNo = c.getInt(2);
                l.tradeNo = c.getString(3);
                l.ts = c.getLong(4);
                l.cents = c.getLong(5);
                l.kind = c.getInt(6);
                l.merchant = c.getString(7);
                l.action = c.getInt(8);
                l.ledgerId = c.getLong(9);
                l.updated = c.getLong(10);
                out.put(l.rowFp, l);
            }
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    @Override
    public void save(Link link) {
        try {
            write(ledger.getWritableDatabase(), link);
        } catch (RuntimeException error) {
            failedWrite = true;
            throw error;
        }
    }

    private static void write(SQLiteDatabase sql, Link link) {
        if (link == null || link.rowFp == null || link.rowFp.isEmpty()) {
            throw new IllegalArgumentException("rowFp required");
        }
        ContentValues cv = new ContentValues();
        cv.put("row_fp", link.rowFp);
        cv.put("file_fp", link.fileFp == null ? "" : link.fileFp);
        cv.put("line_no", link.lineNo);
        cv.put("trade_no", link.tradeNo == null ? "" : link.tradeNo);
        cv.put("ts", link.ts);
        cv.put("cents", link.cents);
        cv.put("kind", link.kind);
        cv.put("merchant", link.merchant == null ? "" : link.merchant);
        cv.put("action", link.action);
        cv.put("ledger_id", link.ledgerId);
        cv.put("updated", link.updated <= 0 ? System.currentTimeMillis() : link.updated);
        long r;
        try {
            r = sql.insertWithOnConflict("recon_link", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Throwable t) {
            throw new RuntimeException("recon link save failed: " + t.getClass().getSimpleName());
        }
        if (r < 0) throw new RuntimeException("recon link save failed");
    }

}
