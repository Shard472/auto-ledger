package com.dsh.autoledger.recon;

import com.dsh.autoledger.Txn;

import java.util.List;

/**
 * 账本读写适配接口：Android 端用 DbLedger 包装现有 Db 公共方法（不改 Db 源码），
 * 桌面测试用内存账本验证提交复核、部分失败重试与并发。
 */
public interface ReconLedger {

    int ADD_OK = 1;
    int ADD_DUPLICATE = 0;
    int ADD_FAILED = -1;

    final class AddResult {
        public final int status;
        public final long id;

        public AddResult(int status, long id) {
            this.status = status;
            this.id = id;
        }
    }

    /**
     * 仅补空白字段的计划：每个非空字段都表示「目标记录该字段为空，可以补」。
     * 绝不包含目标已有内容（不覆盖人工分类/备注/金额/时间）。
     */
    final class FillPlan {
        public String merchant = "";
        public String category = "";
        public String note = "";
        public String srcCat = "";
        public String tradeNo = "";

        public boolean isEmpty() {
            return merchant.isEmpty() && category.isEmpty() && note.isEmpty()
                    && srcCat.isEmpty() && tradeNo.isEmpty();
        }

        public int count() {
            int n = 0;
            if (!merchant.isEmpty()) n++;
            if (!category.isEmpty()) n++;
            if (!note.isEmpty()) n++;
            if (!srcCat.isEmpty()) n++;
            if (!tradeNo.isEmpty()) n++;
            return n;
        }

        /** 字段中文名列表，用于结果说明（不包含字段值）。 */
        public java.util.List<String> fieldLabels() {
            java.util.List<String> out = new java.util.ArrayList<String>();
            if (!merchant.isEmpty()) out.add("商户");
            if (!category.isEmpty()) out.add("分类");
            if (!note.isEmpty()) out.add("备注");
            if (!srcCat.isEmpty()) out.add("来源分类");
            if (!tradeNo.isEmpty()) out.add("交易单号");
            return out;
        }
    }

    /** 当前账本全量快照（每次返回独立对象，供预览快照与提交复核比对）。 */
    List<Txn> snapshot();

    /**
     * 新增一条账本记录。force=false 时按 fp 去重（同一文件行重复写入返回 DUPLICATE）；
     * force=true 用于「保留为独立交易」，跳过指纹去重。
     */
    AddResult add(Txn txn, String fp, boolean force);

    /**
     * 仅补空白字段。返回实际写入的字段数；0 表示没有写入（目标已消失或无需补全）。
     * 实现必须保证不覆盖目标已有非空字段、不改金额/时间/方向。
     */
    int fill(long id, FillPlan plan);
}
