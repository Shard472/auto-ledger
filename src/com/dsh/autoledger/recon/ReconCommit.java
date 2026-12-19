package com.dsh.autoledger.recon;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一次提交（二次确认后真正写账）的请求与结果。
 * 提交使用「预览快照 + 用户决定」，在引擎内重新查询账本复核后再写。
 */
public final class ReconCommit {

    /** 提交后单行的实际结果。 */
    public static final int ST_ADDED = 0;
    public static final int ST_LINKED = 1;
    public static final int ST_ENRICHED = 2;
    public static final int ST_SKIPPED = 3;
    public static final int ST_PENDING = 4;
    public static final int ST_FAILED = 5;

    private ReconCommit() {
    }

    public static final class Request {
        public ReconFile file;
        /** 用户看到的预览结果（含账本快照，用于复核被编辑/删除）。 */
        public ReconResult preview;
        /** rowFp → 用户决定；未给出的行按「暂不处理」。 */
        public Map<String, ReconAction.Decision> decisions;
        /** 非 null 时只重试这些行（rows 为失败项的 rowFp）；用于「仅重试失败项」。 */
        public Set<String> retryRowFps;

        public boolean isRetry() {
            return retryRowFps != null;
        }
    }

    public static final class Outcome {
        public final ReconRow row;
        public final int action;
        public final int state;
        public final long ledgerId;
        public final String detail;

        Outcome(ReconRow row, int action, int state, long ledgerId, String detail) {
            this.row = row;
            this.action = action;
            this.state = state;
            this.ledgerId = ledgerId;
            this.detail = detail == null ? "" : detail;
        }

        public boolean ok() {
            return state == ST_ADDED || state == ST_LINKED || state == ST_ENRICHED;
        }

        public String stateLabel() {
            switch (state) {
                case ST_ADDED: return "已新增";
                case ST_LINKED: return "已关联";
                case ST_ENRICHED: return "已补全";
                case ST_SKIPPED: return "已跳过";
                case ST_PENDING: return "待处理";
                default: return "失败";
            }
        }
    }

    public static final class Result {
        // A saved ledger row and a failed association are not two different transactions.
        public final List<ReconLinks.Link> missingLinks = new ArrayList<ReconLinks.Link>();
        public int added;
        public int linked;
        public int enriched;
        public int skipped;
        public int pending;
        public int failed;
        /** 跳过细分：忽略 / 暂不处理。 */
        public int ignored;
        public int leftForLater;
        public long addedExpenseCents;
        public long addedIncomeCents;
        public final List<Outcome> outcomes = new ArrayList<Outcome>();
        public final List<Outcome> failedRows = new ArrayList<Outcome>();
        public final List<Outcome> pendingRows = new ArrayList<Outcome>();

        public int total() {
            return added + linked + enriched + skipped + pending + failed;
        }

        /**
         * 合并「仅重试失败项」的结果：被重试的行以新结果替换，其余累计保持；
         * 失败数取本次重试后的实际失败数。
         */
        public void accumulateRetry(Result retry) {
            if (retry == null) return;
            missingLinks.addAll(retry.missingLinks);
            added += retry.added;
            linked += retry.linked;
            enriched += retry.enriched;
            skipped += retry.skipped;
            pending += retry.pending;
            failed = retry.failed;
            ignored += retry.ignored;
            leftForLater += retry.leftForLater;
            addedExpenseCents += retry.addedExpenseCents;
            addedIncomeCents += retry.addedIncomeCents;

            Set<String> retried = new HashSet<String>();
            for (Outcome o : retry.outcomes) retried.add(o.row.rowFp);
            List<Outcome> keep = new ArrayList<Outcome>();
            for (Outcome o : outcomes) {
                if (!retried.contains(o.row.rowFp)) keep.add(o);
            }
            keep.addAll(retry.outcomes);
            outcomes.clear();
            outcomes.addAll(keep);

            failedRows.clear();
            failedRows.addAll(retry.failedRows);
            pendingRows.addAll(retry.pendingRows);
        }

        /** 结果摘要：新增 / 补全 / 关联 / 跳过 / 待处理 / 失败。 */
        public String countsLine() {
            return "新增 " + added + " · 补全 " + enriched + " · 关联 " + linked
                    + " · 跳过 " + skipped + " · 待处理 " + pending + " · 失败 " + failed;
        }

        /** 新增金额说明：新增支出合计 / 新增收入合计。 */
        public String addedAmountLine() {
            StringBuilder sb = new StringBuilder();
            sb.append("新增支出 ").append(ReconText.yuan(addedExpenseCents));
            sb.append(" · 新增收入 ").append(ReconText.yuan(addedIncomeCents));
            return sb.toString();
        }
    }
}
