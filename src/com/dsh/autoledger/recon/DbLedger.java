package com.dsh.autoledger.recon;

import android.content.ContentValues;
import android.database.Cursor;

import com.dsh.autoledger.Db;
import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.List;

/**
 * 把现有 Db 的公共方法包装成 ReconLedger（不改 Db 源码）：
 * - snapshot()：db.listAll()（每次返回新对象，供预览快照与提交复核）；
 * - add()：db.insertDetailed / db.insertForcedDetailed（区分成功/重复/失败）；
 * - fill()：只补空白字段——先重新读取当前行，只在目标字段为空（分类为空或「其他」）时写，
 *   通过 db.enrichImport 写商户/分类/备注/来源分类；交易单号仅在为空时用受保护的 UPDATE 写入。
 *   不覆盖已有商户/备注/具体分类，不改金额、时间、方向、来源。
 */
public final class DbLedger implements ReconLedger {

    private final Db db;

    public DbLedger(Db db) {
        this.db = db;
    }

    @Override
    public List<Txn> snapshot() {
        List<Txn> list = db.listAll();
        if (list == null) throw new IllegalStateException("Ledger unavailable");
        return list;
    }

    @Override
    public AddResult add(Txn txn, String fp, boolean force) {
        try {
            Db.InsertResult r = force ? db.insertForcedDetailed(txn) : db.insertDetailed(txn, fp);
            if (r == null) return new AddResult(ADD_FAILED, 0);
            if (r.status == Db.INSERT_OK) return new AddResult(ADD_OK, r.id);
            if (r.status == Db.INSERT_DUPLICATE) return new AddResult(ADD_DUPLICATE, 0);
            return new AddResult(ADD_FAILED, 0);
        } catch (Throwable t) {
            return new AddResult(ADD_FAILED, 0);
        }
    }

    @Override
    public int fill(long id, FillPlan plan) {
        if (plan == null || plan.isEmpty()) return 0;
        String curMerchant = "";
        String curCategory = "";
        String curNote = "";
        String curSrcCat = "";
        String curTradeNo = "";
        Cursor c = null;
        try {
            c = db.getReadableDatabase().rawQuery(
                    "SELECT merchant,category,note,src_cat,trade_no FROM txn WHERE id=?",
                    new String[]{String.valueOf(id)});
            if (!c.moveToFirst()) return 0;
            curMerchant = nz(c.getString(0));
            curCategory = nz(c.getString(1));
            curNote = nz(c.getString(2));
            curSrcCat = nz(c.getString(3));
            curTradeNo = nz(c.getString(4));
        } catch (Throwable t) {
            return 0;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }

        // 二次确认空白（防止预览后用户刚填过内容被覆盖）
        String m = (!plan.merchant.isEmpty() && curMerchant.isEmpty()) ? plan.merchant : "";
        String cat = (!plan.category.isEmpty() && (curCategory.isEmpty() || "其他".equals(curCategory)))
                ? plan.category : "";
        String n = (!plan.note.isEmpty() && curNote.isEmpty()) ? plan.note : "";
        String sc = (!plan.srcCat.isEmpty() && curSrcCat.isEmpty()) ? plan.srcCat : "";
        String tn = (!plan.tradeNo.isEmpty() && curTradeNo.isEmpty()) ? plan.tradeNo : "";
        if (m.isEmpty() && cat.isEmpty() && n.isEmpty() && sc.isEmpty() && tn.isEmpty()) return 0;

        ContentValues cv = new ContentValues();
        if (!m.isEmpty()) cv.put("merchant", m);
        if (!cat.isEmpty()) cv.put("category", cat);
        if (!n.isEmpty()) cv.put("note", n);
        if (!sc.isEmpty()) cv.put("src_cat", sc);
        if (!tn.isEmpty()) cv.put("trade_no", tn);
        int rows = db.getWritableDatabase().update("txn", cv, "id=?",
                new String[]{Long.toString(id)});
        return rows == 1 ? cv.size() : 0;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
