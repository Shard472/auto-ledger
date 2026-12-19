package com.dsh.autoledger.recon;

import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次「预览分析」的完整结果（只读，不写账本）：
 * - rows：全部有效文件行的四组归属与匹配依据（已匹配/疑似漏记/疑似重复/待核对）；
 * - ledgerOnly：可比范围内账本独有项（不计入文件合计，其他平台/现金账不算错误）；
 * - scope：账期与可比范围说明（不明确时标注「无法充分比较」）。
 */
public final class ReconResult {

    public final ReconFile file;
    /** 本次分析看到的账本快照（提交复核时用来比对是否被编辑/删除）。 */
    public final List<Txn> ledgerSnapshot;
    public final Map<Long, Txn> ledgerById = new HashMap<Long, Txn>();
    public final List<RowResult> rows = new ArrayList<RowResult>();
    public final Map<String, RowResult> byFp = new HashMap<String, RowResult>();
    public final List<ReconRow> uncertain;
    public final List<ReconRow> excluded;
    /** 可比范围内、未与任何文件行匹配/候选/关联的账本记录。 */
    public final List<Txn> ledgerOnly = new ArrayList<Txn>();
    public int matchedCount;
    public int missingCount;
    public int duplicateCount;
    public int reviewCount;
    public int scopeLedgerCount;
    /** 账期明确、覆盖整月、无缺日期行且记录未超出账期 → true。 */
    public boolean comparable;
    public boolean fullMonth;
    public long scopeFrom;
    public long scopeTo;
    public String scopeText = "";
    /** 非空即「无法充分比较」及原因。 */
    public String scopeWarning = "";
    public String ledgerOnlyNote = "";
    public String uncertainNote = "";

    ReconResult(ReconFile file, List<Txn> ledgerSnapshot) {
        this.file = file;
        this.ledgerSnapshot = ledgerSnapshot == null ? new ArrayList<Txn>() : ledgerSnapshot;
        this.uncertain = file == null ? new ArrayList<ReconRow>() : file.uncertain;
        this.excluded = file == null ? new ArrayList<ReconRow>() : file.excluded;
        for (Txn t : this.ledgerSnapshot) {
            if (t != null) ledgerById.put(t.id, t);
        }
    }

    public int validCount() {
        return rows.size();
    }

    /** 四组计数之和应等于参与对账行数（validCount）。 */
    public int groupSum() {
        return matchedCount + missingCount + duplicateCount + reviewCount;
    }

    public Txn findLedger(long id) {
        return ledgerById.get(id);
    }

    public RowResult resultFor(String rowFp) {
        return byFp.get(rowFp);
    }

    /**
     * 一条有效文件行的匹配结果。
     */
    public static final class RowResult {
        public final ReconRow row;
        /** 四组之一：ReconRow.GROUP_*。 */
        public int group = ReconRow.GROUP_REVIEW;
        /** 已匹配时对应的账本记录快照；其他组为 null。 */
        public Txn ledger;
        /** 匹配依据 / 候选说明 / 疑似重复说明。 */
        public String basis = "";
        /** 待核对时的候选账本记录（不含已匹配给他行的记录）。 */
        public final List<Txn> candidates = new ArrayList<Txn>();
        /** 已匹配且账本记录有空白字段可补。 */
        public boolean enrichable;
        /** 可补的空白字段中文名（商户/分类/备注/来源分类/交易单号）。 */
        public final List<String> fillFields = new ArrayList<String>();
        public int defaultAction = ReconAction.SKIP;
        public long defaultTargetId;
        /** 是否已有对账映射（此前处理过）。 */
        public boolean handled;
        /** 此前处理动作，如 "ADD"/"LINK"/"ENRICH"/"KEEP"/"IGNORE"；未处理为空。 */
        public String handledAction = "";
        /** 上次处理映射指向的账本记录（账本记录被删/改时用于说明）。 */
        public long handledLedgerId;
        /** 预览时与本行相关的全部账本记录 ID（匹配/候选/映射），提交复核用。 */
        public final List<Long> relatedLedgerIds = new ArrayList<Long>();

        RowResult(ReconRow row) {
            this.row = row;
        }

        public String groupLabel() {
            return ReconText.groupLabel(group);
        }

        /** 有候选（待核对）或已匹配。 */
        public boolean hasLedger() {
            return ledger != null;
        }

        /** 默认/单候选目标：已匹配取匹配记录；待核对仅一个候选时取该候选；否则 0。 */
        public long singleTargetId() {
            if (ledger != null) return ledger.id;
            if (candidates.size() == 1) return candidates.get(0).id;
            return 0L;
        }

        void rememberRelated(long id) {
            if (id <= 0) return;
            for (Long x : relatedLedgerIds) {
                if (x != null && x.longValue() == id) return;
            }
            relatedLedgerIds.add(Long.valueOf(id));
        }
    }
}
