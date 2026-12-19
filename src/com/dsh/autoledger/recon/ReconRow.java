package com.dsh.autoledger.recon;

import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Txn;

/**
 * 智能对账的一条文件行。
 * - VALID：参与对账（四组计数之和 = VALID 行数）
 * - EXCLUDED：明确排除（缺日期/无金额/整笔退款/关闭/转账/不计收支…），带原因列出
 * - UNCERTAIN：不确定（部分退款/方向不明），单列核对，不计入合计、不直接落支出
 */
public final class ReconRow {

    public static final int STATE_VALID = 0;
    public static final int STATE_EXCLUDED = 1;
    public static final int STATE_UNCERTAIN = 2;

    /** 四组：已匹配 / 疑似漏记 / 疑似重复 / 待核对。 */
    public static final int GROUP_MATCHED = 0;
    public static final int GROUP_MISSING = 1;
    public static final int GROUP_DUP = 2;
    public static final int GROUP_REVIEW = 3;

    public final Csv.Row src;
    public final Txn txn;
    /** 文件/工作表内物理行号（1 起，含表头），跨次导入对同一文件稳定。 */
    public final int lineNo;
    /** 数据行序号（1 起）。 */
    public final int dataNo;
    /** 有效行序号（1 起）；非有效行为 0。 */
    public final int seq;
    public final String channel;
    /** 稳定行指纹（仅 VALID）：交易号优先；无交易号时用时间+金额+方向+商户+备注+同内容出现序号。 */
    public final String rowFp;
    /** 本文件内同内容第几次出现（1 起；仅 VALID）。>=2 即文件内疑似重复。 */
    public final int dupIndex;
    public final int state;
    public final int reconCode;
    public final String detail;

    ReconRow(Csv.Row src, String channel, int seq, String rowFp, int dupIndex, int state) {
        this.src = src;
        this.txn = src.txn;
        this.lineNo = src.rowNo;
        this.dataNo = src.dataNo;
        this.seq = seq;
        this.channel = channel;
        this.rowFp = rowFp == null ? "" : rowFp;
        this.dupIndex = dupIndex;
        this.state = state;
        this.reconCode = src.recon;
        this.detail = src.reconDetail == null ? "" : src.reconDetail;
    }

    public boolean valid() {
        return state == STATE_VALID;
    }

    public boolean excluded() {
        return state == STATE_EXCLUDED;
    }

    public boolean uncertain() {
        return state == STATE_UNCERTAIN;
    }

    public String reasonLabel() {
        return ReconText.reasonLabel(reconCode);
    }

    public String reasonExplain() {
        return ReconText.reasonExplain(reconCode);
    }

    /** 文件的「收/支」原文（缺失时为空）。 */
    public String kindText() {
        return src.rawKind == null ? "" : src.rawKind;
    }
}
