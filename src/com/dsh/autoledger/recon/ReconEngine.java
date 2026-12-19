package com.dsh.autoledger.recon;

import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能对账引擎（纯 Java，桌面测试与 Android 共用）。
 *
 * 匹配规则（A09）：
 * 1. 可靠的同来源交易标识（交易单号）优先；交易单号一致但金额/方向不一致时只能待核对。
 * 2. 同秒 + 同额 + 同向 + 商户一致（或一方为空）且唯一 → 已匹配；有多个候选或商户冲突/跨渠道 → 待核对。
 * 3. 时间接近（±3 分钟）+ 同额 + 同向只生成候选（待核对），不自动硬配。
 * 4. 每条账本记录最多分配给一条有效文件交易；两个独立订单（交易单号不同）不会被并成一笔。
 * 5. 文件内重复（同交易单号，或无单号时同时间/同额/同向/同商户/同备注）第 2 次起 → 疑似重复，默认不新增不删除。
 * 6. 已有对账映射（上次补记/关联/补全/保留/忽略）优先；重导同一文件默认新增 0 笔。
 * 7. 跨渠道（微信文件 vs 支付宝渠道账本或反之）同额同向只作候选，证据不足交用户判断。
 *
 * 提交规则：
 * 预览不写任何数据；提交时在锁内重新读取账本与映射，与预览快照逐项复核：
 * 目标记录被编辑/删除、预览后出现新的相符记录、并发提交已处理 → 回到待核对（pending），不覆盖用户修改。
 * 写入失败只记失败项，可仅重试失败项；忽略/暂不处理不留下虚假成功标记。
 */
public final class ReconEngine {

    /** 时间接近窗口：±3 分钟，与 ImportPlanner 的安全语义一致。 */
    public static final long NEARBY_MS = 180000L;

    private static final Object COMMIT_LOCK = new Object();

    private ReconEngine() {
    }

    /** 提交前二次确认用的计划计数（按当前决定估算；实际以提交结果为准）。 */
    public static final class PlanCounts {
        public int newCount;
        public int linkCount;
        public int enrichCount;
        public int skipCount;
        public long addExpenseCents;
        public long addIncomeCents;

        public int total() {
            return newCount + linkCount + enrichCount + skipCount;
        }

        public String line() {
            return "将新增 " + newCount + " 笔（支出 " + ReconText.yuan(addExpenseCents)
                    + "、收入 " + ReconText.yuan(addIncomeCents) + "） · 关联 " + linkCount
                    + " 笔 · 补全 " + enrichCount + " 笔 · 跳过 " + skipCount + " 笔";
        }
    }

    // =====================================================================
    // 预览分析
    // =====================================================================

    /**
     * 只读分析：不写账本、不写映射。file 解析失败时返回空结果并带 scopeWarning。
     */
    public static ReconResult analyze(ReconFile file, List<Txn> ledger, ReconLinks links) {
        if (file == null) throw new IllegalArgumentException("file == null");
        List<Txn> snap = new ArrayList<Txn>();
        if (ledger != null) {
            for (Txn t : ledger) if (t != null) snap.add(t);
        }
        ReconResult out = new ReconResult(file, snap);
        if (file.error != null && !file.error.isEmpty()) {
            out.comparable = false;
            out.scopeWarning = "无法比较：文件解析失败";
            out.scopeText = "无有效记录";
            return out;
        }

        Map<String, ReconLinks.Link> linkMap = loadLinks(links);

        // ---- 账本索引 ----
        Map<String, List<Txn>> byTradeNo = new HashMap<String, List<Txn>>();
        Map<Long, List<Txn>> bySecond = new HashMap<Long, List<Txn>>();
        List<Txn> byTs = new ArrayList<Txn>(snap);
        Collections.sort(byTs, new Comparator<Txn>() {
            @Override
            public int compare(Txn a, Txn b) {
                if (a.ts != b.ts) return a.ts < b.ts ? -1 : 1;
                return a.id < b.id ? -1 : (a.id == b.id ? 0 : 1);
            }
        });
        for (Txn t : snap) {
            String no = ReconText.normTradeNo(t.tradeNo);
            if (!no.isEmpty()) {
                List<Txn> l = byTradeNo.get(no);
                if (l == null) {
                    l = new ArrayList<Txn>();
                    byTradeNo.put(no, l);
                }
                l.add(t);
            }
            Long sec = Long.valueOf(t.ts / 1000L);
            List<Txn> sl = bySecond.get(sec);
            if (sl == null) {
                sl = new ArrayList<Txn>();
                bySecond.put(sec, sl);
            }
            sl.add(t);
        }

        // ---- 建立行结果 ----
        List<ReconResult.RowResult> results = new ArrayList<ReconResult.RowResult>();
        Map<String, Integer> firstLineByKey = new HashMap<String, Integer>();
        for (ReconRow row : file.valid) {
            results.add(new ReconResult.RowResult(row));
            String key = ReconFile.dupKey(row.src);
            if (!firstLineByKey.containsKey(key)) firstLineByKey.put(key, Integer.valueOf(row.lineNo));
        }

        Map<Long, String> claimed = new HashMap<Long, String>(); // ledgerId → rowFp
        Set<String> resolved = new HashSet<String>();

        // ---- 1) 已有对账映射（上次处理/重导/重叠导入） ----
        for (ReconResult.RowResult rr : results) {
            ReconRow row = rr.row;
            ReconLinks.Link link = linkMap.get(row.rowFp);
            if (link == null) continue;
            rr.handledLedgerId = link.ledgerId;
            if (link.action == ReconAction.IGNORE) {
                rr.handled = true;
                rr.handledAction = "IGNORE";
                rr.group = ReconRow.GROUP_MATCHED;
                rr.basis = "上次已忽略，本次不再提示；默认不新增";
                rr.defaultAction = ReconAction.SKIP;
                resolved.add(row.rowFp);
                continue;
            }
            Txn target = out.ledgerById.get(Long.valueOf(link.ledgerId));
            if (target == null) {
                // 上次写入/关联的账本记录已被删除：映射失效，重新匹配
                continue;
            }
            if (claimed.containsKey(Long.valueOf(target.id))) {
                rr.group = ReconRow.GROUP_REVIEW;
                rr.basis = "同一账本记录已被其他文件行关联，需人工核对";
                rr.candidates.add(target);
                rr.rememberRelated(target.id);
                rr.defaultAction = ReconAction.SKIP;
                resolved.add(row.rowFp);
                continue;
            }
            claimed.put(Long.valueOf(target.id), row.rowFp);
            rr.rememberRelated(target.id);
            if (target.cents == row.txn.cents && target.kind == row.txn.kind) {
                rr.handled = true;
                rr.handledAction = actionKey(link.action);
                rr.group = ReconRow.GROUP_MATCHED;
                rr.ledger = target;
                rr.basis = "上次已处理（" + ReconText.actionLabel(link.action) + "），未重复新增";
                applyFillable(rr, target);
                rr.defaultAction = ReconAction.SKIP;
            } else {
                rr.group = ReconRow.GROUP_REVIEW;
                rr.basis = "上次关联的账本记录金额或方向已被修改，请重新核对";
                rr.candidates.add(target);
                rr.defaultAction = ReconAction.SKIP;
            }
            resolved.add(row.rowFp);
        }

        // ---- 2) 文件内部重复：同交易单号（或无单号同内容）第 2 次起 ----
        for (ReconResult.RowResult rr : results) {
            if (resolved.contains(rr.row.rowFp)) continue;
            if (rr.row.dupIndex < 2) continue;
            ReconRow row = rr.row;
            Integer firstLine = firstLineByKey.get(ReconFile.dupKey(row.src));
            boolean sameNo = !ReconText.normTradeNo(row.txn.tradeNo).isEmpty();
            rr.group = ReconRow.GROUP_DUP;
            rr.basis = "与文件第 " + (firstLine == null ? "?" : firstLine.intValue()) + " 行内容相同（"
                    + (sameNo ? "同一交易单号" : "同时间/同额/同方向/同商户") + "），疑似文件内重复；默认不新增、不删除";
            // 仍给出可选的账本候选（排除已被占用的记录），供「关联已有」选择
            List<Txn> loose = looseCandidates(row, bySecond, byTs, byTradeNo, claimed);
            for (Txn t : loose) {
                rr.candidates.add(t);
                rr.rememberRelated(t.id);
            }
            rr.defaultAction = ReconAction.SKIP;
            resolved.add(row.rowFp);
        }

        // ---- 3) 交易单号优先 ----
        for (ReconResult.RowResult rr : results) {
            if (resolved.contains(rr.row.rowFp)) continue;
            ReconRow row = rr.row;
            String no = ReconText.normTradeNo(row.txn.tradeNo);
            if (no.isEmpty()) continue;
            List<Txn> same = byTradeNo.get(no);
            if (same == null || same.isEmpty()) continue;
            List<Txn> cand = new ArrayList<Txn>();
            for (Txn t : same) if (!claimed.containsKey(Long.valueOf(t.id))) cand.add(t);
            if (cand.isEmpty()) continue;
            if (cand.size() == 1) {
                Txn t = cand.get(0);
                rr.rememberRelated(t.id);
                if (t.cents == row.txn.cents && t.kind == row.txn.kind) {
                    claimed.put(Long.valueOf(t.id), row.rowFp);
                    rr.group = ReconRow.GROUP_MATCHED;
                    rr.ledger = t;
                    rr.basis = "交易单号一致" + crossNote(row, t);
                    applyFillable(rr, t);
                } else {
                    rr.group = ReconRow.GROUP_REVIEW;
                    rr.candidates.add(t);
                    rr.basis = "交易单号一致，但金额或方向与账本不一致，不能硬配，需人工确认";
                }
                resolved.add(row.rowFp);
            } else {
                rr.group = ReconRow.GROUP_REVIEW;
                rr.basis = "同一交易单号在账本中对应 " + cand.size() + " 条记录，不能硬配，需人工确认";
                for (Txn t : cand) {
                    rr.candidates.add(t);
                    rr.rememberRelated(t.id);
                }
                resolved.add(row.rowFp);
            }
        }

        // ---- 4) 同秒 + 同额 + 同向 + 商户一致/一方为空且唯一 → 自动匹配 ----
        for (ReconResult.RowResult rr : results) {
            if (resolved.contains(rr.row.rowFp)) continue;
            ReconRow row = rr.row;
            List<Txn> sec = bySecond.get(Long.valueOf(row.txn.ts / 1000L));
            if (sec == null || sec.isEmpty()) continue;
            List<Txn> cands = new ArrayList<Txn>();
            List<Txn> auto = new ArrayList<Txn>();
            boolean conflict = false;
            boolean cross = false;
            for (Txn t : sec) {
                if (claimed.containsKey(Long.valueOf(t.id))) continue;
                if (t.cents != row.txn.cents || t.kind != row.txn.kind) continue;
                String rno = ReconText.normTradeNo(row.txn.tradeNo);
                String tno = ReconText.normTradeNo(t.tradeNo);
                if (!rno.isEmpty() && !tno.isEmpty() && !rno.equals(tno)) continue; // 交易单号冲突，不能配对
                int rel = merchantRelation(row.txn.merchant, t.merchant);
                boolean cr = crossChannel(row.channel, t);
                cands.add(t);
                if (rel >= 0 && !cr) auto.add(t);
                else {
                    if (rel < 0) conflict = true;
                    if (cr) cross = true;
                }
            }
            if (cands.isEmpty()) continue;
            if (auto.size() == 1 && cands.size() == 1) {
                Txn t = auto.get(0);
                claimed.put(Long.valueOf(t.id), row.rowFp);
                rr.rememberRelated(t.id);
                rr.group = ReconRow.GROUP_MATCHED;
                rr.ledger = t;
                rr.basis = "同秒、同额、同向" + merchantNote(row, t, true) + tradeNote(row, t);
                applyFillable(rr, t);
            } else {
                rr.group = ReconRow.GROUP_REVIEW;
                rr.basis = exactReviewBasis(row, cands, auto, conflict, cross);
                for (Txn t : cands) {
                    rr.candidates.add(t);
                    rr.rememberRelated(t.id);
                }
            }
            resolved.add(row.rowFp);
        }

        // ---- 5) 时间接近 + 同额 + 同向 → 只生成候选；无候选 → 疑似漏记 ----
        for (ReconResult.RowResult rr : results) {
            if (resolved.contains(rr.row.rowFp)) continue;
            ReconRow row = rr.row;
            List<Txn> cands = nearbyCandidates(row, byTs, claimed);
            if (!cands.isEmpty()) {
                rr.group = ReconRow.GROUP_REVIEW;
                rr.basis = nearbyBasis(row, cands);
                for (Txn t : cands) {
                    rr.candidates.add(t);
                    rr.rememberRelated(t.id);
                }
            } else {
                rr.group = ReconRow.GROUP_MISSING;
                rr.basis = "文件中未找到对应账本记录，疑似漏记；默认不自动落账";
            }
            resolved.add(row.rowFp);
        }

        // ---- 汇总四组 ----
        for (ReconResult.RowResult rr : results) {
            out.rows.add(rr);
            out.byFp.put(rr.row.rowFp, rr);
            if (rr.group == ReconRow.GROUP_MATCHED) out.matchedCount++;
            else if (rr.group == ReconRow.GROUP_MISSING) out.missingCount++;
            else if (rr.group == ReconRow.GROUP_DUP) out.duplicateCount++;
            else out.reviewCount++;
        }

        // ---- 范围、账本独有项、说明 ----
        finishScopeAndLedgerOnly(out, linkMap);
        return out;
    }

    private static void finishScopeAndLedgerOnly(ReconResult out, Map<String, ReconLinks.Link> linkMap) {
        ReconFile file = out.file;
        boolean explicit = file.periodExplicit;
        long from = 0;
        long to = 0;
        if (explicit) {
            from = file.periodFrom;
            to = file.periodTo;
        } else if (file.validCount > 0) {
            from = dayStart(file.recordFrom);
            to = dayEnd(file.recordTo);
        }
        out.scopeFrom = from;
        out.scopeTo = to;
        out.fullMonth = explicit && from > 0 && isFullMonth(from, to);

        boolean missingDate = false;
        for (ReconRow r : file.excluded) {
            if (r.reconCode == com.dsh.autoledger.Csv.RECON_MISSING_DATE) {
                missingDate = true;
                break;
            }
        }
        boolean outOfRange = explicit && file.validCount > 0
                && (file.recordFrom < from || file.recordTo > to);

        List<String> warn = new ArrayList<String>();
        if (file.validCount == 0) {
            warn.add("没有有效记录，无法比较");
        } else {
            if (!explicit) warn.add("文件未注明账期，仅按记录时间范围参考");
            else if (!out.fullMonth) warn.add("文件账期不是完整自然月，可能只是部分账单");
            if (missingDate) warn.add("存在缺日期行，无法确认是否落在账期内");
            if (outOfRange) warn.add("有记录时间超出声明账期");
        }
        out.comparable = warn.isEmpty();
        out.scopeWarning = warn.isEmpty() ? "" : "无法充分比较：" + join(warn, "；");
        if (explicit) {
            out.scopeText = (file.periodText == null || file.periodText.isEmpty()
                    ? "已声明账期" : file.periodText) + (out.fullMonth ? "（整月）" : "（非整月）");
        } else if (file.validCount > 0) {
            out.scopeText = "未注明账期；记录范围 " + ReconText.day(file.recordFrom)
                    + " 至 " + ReconText.day(file.recordTo);
        } else {
            out.scopeText = "无有效记录";
        }

        // 相关账本记录：匹配 + 候选 + 映射
        Set<Long> related = new HashSet<Long>();
        for (ReconResult.RowResult rr : out.rows) {
            related.addAll(rr.relatedLedgerIds);
        }
        // 映射里指向的账本记录也算相关（即使因删除/冲突未进入 related）
        if (linkMap != null) {
            for (ReconLinks.Link l : linkMap.values()) {
                if (l != null && l.ledgerId > 0) related.add(Long.valueOf(l.ledgerId));
            }
        }

        List<Txn> inScope = new ArrayList<Txn>();
        for (Txn t : out.ledgerSnapshot) {
            if (from > 0 && t.ts >= from && t.ts <= to) inScope.add(t);
        }
        out.scopeLedgerCount = inScope.size();
        List<Txn> only = new ArrayList<Txn>();
        for (Txn t : inScope) {
            if (!related.contains(Long.valueOf(t.id))) only.add(t);
        }
        Collections.sort(only, new Comparator<Txn>() {
            @Override
            public int compare(Txn a, Txn b) {
                if (a.ts != b.ts) return a.ts < b.ts ? 1 : -1;
                return a.id < b.id ? 1 : (a.id == b.id ? 0 : -1);
            }
        });
        out.ledgerOnly.addAll(only);
        if (out.comparable) {
            out.ledgerOnlyNote = "仅与文件声明账期和来源比较；账本独有项可能来自其他平台、现金、自动记账或文件未覆盖的部分，不视为错误，也不计入文件合计";
        } else {
            out.ledgerOnlyNote = "范围不明确，账本独有项仅供参考，不视为错误，也不计入文件合计；其他平台和现金账不算错误";
        }
        out.uncertainNote = file.uncertainCount > 0
                ? "另有 " + file.uncertainCount + " 行不确定记录单列核对：不计入收入/支出合计，不参与四组计数，不直接落成支出"
                : "";
    }

    // =====================================================================
    // 提交前计划计数（二次确认弹窗）
    // =====================================================================

    public static PlanCounts planCounts(ReconResult preview, Map<String, ReconAction.Decision> decisions) {
        PlanCounts c = new PlanCounts();
        if (preview == null) return c;
        for (ReconResult.RowResult pr : preview.rows) {
            ReconAction.Decision d = decisions == null ? null : decisions.get(pr.row.rowFp);
            int action = d == null ? ReconAction.SKIP : d.action;
            if (action == ReconAction.SKIP || action == ReconAction.IGNORE) {
                c.skipCount++;
                continue;
            }
            if (action == ReconAction.ADD || action == ReconAction.KEEP) {
                c.newCount++;
                if (pr.row.txn.kind == 1) c.addIncomeCents += pr.row.txn.cents;
                else c.addExpenseCents += pr.row.txn.cents;
                continue;
            }
            long target = resolveTarget(pr, d);
            Txn t = preview.findLedger(target);
            if (action == ReconAction.LINK) {
                if (t != null) c.linkCount++;
                else c.skipCount++;
            } else if (action == ReconAction.ENRICH) {
                ReconLedger.FillPlan plan = t == null ? null : fillPlan(t, pr.row);
                if (plan != null && !plan.isEmpty()) c.enrichCount++;
                else c.skipCount++;
            } else {
                c.skipCount++;
            }
        }
        return c;
    }

    // =====================================================================
    // 提交（写账 + 关联映射）
    // =====================================================================

    /**
     * 提交对账。整个提交在全局锁内串行执行，避免双击/并发写入重复记账。
     * 预览后账本被改动（自动入账、编辑、删除）或已被并发提交处理的行回到待核对（pending），不覆盖用户修改。
     */
    public static ReconCommit.Result commit(ReconCommit.Request req, ReconLedger ledger, ReconLinks links) {
        synchronized (COMMIT_LOCK) {
            return commitLocked(req, ledger, links);
        }
    }

    /** Only write links. Never replay ADD/KEEP/ENRICH, even when the target is gone. */
    public static List<ReconLinks.Link> repairLinks(List<ReconLinks.Link> pending,
                                                    ReconLedger ledger, ReconLinks links) {
        synchronized (COMMIT_LOCK) {
            List<ReconLinks.Link> left = new ArrayList<>();
            Map<Long, Txn> rows = new HashMap<>();
            for (Txn t : ledger.snapshot()) rows.put(t.id, t);
            Map<String, ReconLinks.Link> saved = new HashMap<>(links.loadAll());
            for (ReconLinks.Link l : pending) {
                Txn t = rows.get(l.ledgerId);
                ReconLinks.Link existing = saved.get(l.rowFp);
                if (existing != null) {
                    if (existing.ledgerId != l.ledgerId || existing.action != l.action
                            || !matchesReceipt(t, l)) left.add(l);
                    continue;
                }
                if (!matchesReceipt(t, l)) {
                    left.add(l);
                    continue;
                }
                try {
                    links.save(l);
                    saved.put(l.rowFp, l);
                } catch (RuntimeException ex) {
                    left.add(l);
                }
            }
            return left;
        }
    }

    private static boolean matchesReceipt(Txn t, ReconLinks.Link l) {
        if (t == null || t.kind != l.kind || t.cents != l.cents) return false;
        String trade = ReconText.normTradeNo(l.tradeNo);
        if (!trade.isEmpty() && !trade.equals(ReconText.normTradeNo(t.tradeNo))) return false;
        if (l.action == ReconAction.ENRICH) {
            return !trade.isEmpty() || (t.ts == l.ts && eq(t.merchant, l.merchant));
        }
        return t.ts == l.ts && eq(t.merchant, l.merchant);
    }

    private static ReconCommit.Result commitLocked(ReconCommit.Request req, ReconLedger ledger, ReconLinks links) {
        ReconCommit.Result out = new ReconCommit.Result();
        if (req == null || req.file == null || req.preview == null || ledger == null) {
            return out;
        }
        boolean retry = req.isRetry();

        // 1) 重新读取账本与映射（复核用）
        List<Txn> freshList = ledger.snapshot();
        if (freshList == null) freshList = new ArrayList<Txn>();
        ReconResult fresh = analyze(req.file, freshList, links);
        Map<String, ReconLinks.Link> linksNow = loadLinks(links);

        for (ReconResult.RowResult pr : req.preview.rows) {
            String fp = pr.row.rowFp;
            if (retry && (req.retryRowFps == null || !req.retryRowFps.contains(fp))) continue;
            ReconAction.Decision d = req.decisions == null ? null : req.decisions.get(fp);
            if (d == null) d = ReconAction.Decision.of(ReconAction.SKIP);
            ReconResult.RowResult fr = fresh.resultFor(fp);
            ReconLinks.Link existing = linksNow.get(fp);
            int action = d.action;

            // ---- 暂不处理 ----
            if (action == ReconAction.SKIP) {
                boolean mapped = existing != null;
                out.skipped++;
                if (!mapped) out.leftForLater++;
                addOutcome(out, pr, ReconAction.SKIP, ReconCommit.ST_SKIPPED, 0,
                        mapped ? "未改动（此前已处理）" : "暂不处理；下次对账仍会列出");
                continue;
            }

            // ---- 忽略 ----
            if (action == ReconAction.IGNORE) {
                if (existing != null && existing.action == ReconAction.IGNORE) {
                    out.skipped++;
                    out.ignored++;
                    addOutcome(out, pr, action, ReconCommit.ST_SKIPPED, 0, "此前已忽略");
                    continue;
                }
                ReconLinks.Link l = makeLink(req.file, pr, ReconAction.IGNORE, 0L);
                try {
                    links.save(l);
                } catch (Throwable t) {
                    out.failed++;
                    addOutcome(out, pr, action, ReconCommit.ST_FAILED, 0, "保存忽略标记失败，可重试");
                    continue;
                }
                linksNow.put(fp, l);
                out.skipped++;
                out.ignored++;
                addOutcome(out, pr, action, ReconCommit.ST_SKIPPED, 0, "已忽略；下次对账不再提示");
                continue;
            }

            // ---- 补记 / 保留为独立交易 ----
            if (action == ReconAction.ADD || action == ReconAction.KEEP) {
                // 该文件行此前已处理且账本记录仍在 → 不重复新增
                if (existing != null && existing.action != ReconAction.IGNORE && existing.ledgerId > 0) {
                    Txn old = fresh.findLedger(existing.ledgerId);
                    if (old != null) {
                        out.pending++;
                        addOutcome(out, pr, action, ReconCommit.ST_PENDING, old.id,
                                "该文件行此前已处理（" + ReconText.actionLabel(existing.action) + "），本次未重复新增，请重新对账");
                        continue;
                    }
                    // 账本记录已删除 → 允许按新行重新补记
                }
                // 已匹配行默认不能补记（会重复）；但允许用户明确选择「保留为独立交易」，
                // 用于自动匹配有误、确实想保留成两笔的情况（原账本记录保留，不删除不修改）。
                boolean keepOnMatched = action == ReconAction.KEEP && pr.group == ReconRow.GROUP_MATCHED;
                if (pr.group == ReconRow.GROUP_MATCHED && !keepOnMatched) {
                    out.pending++;
                    addOutcome(out, pr, action, ReconCommit.ST_PENDING, 0,
                            "该行已匹配账本记录，不重复补记；如确认是另一笔，请先重新对账");
                    continue;
                }
                // 重试：上次新增可能已写入账本但关联未保存 → 先核对，已存在则改为关联，不重复新增
                if (retry && fr != null && fr.group == ReconRow.GROUP_MATCHED && fr.ledger != null) {
                    ReconLinks.Link l = makeLink(req.file, pr, ReconAction.LINK, fr.ledger.id);
                    try {
                        links.save(l);
                    } catch (Throwable t) {
                        out.failed++;
                        addOutcome(out, pr, action, ReconCommit.ST_FAILED, fr.ledger.id, "账本已有该笔但保存关联失败，可重试");
                        continue;
                    }
                    linksNow.put(fp, l);
                    out.skipped++;
                    addOutcome(out, pr, action, ReconCommit.ST_SKIPPED, fr.ledger.id,
                            "重试核对：账本已有匹配记录，已关联，不重复新增");
                    continue;
                }
                // 复核：预览后出现新的相符记录 / 预览时的候选被改删 → 冲突回到待核对
                String conflict = addConflict(pr, fr, req.preview, fresh, keepOnMatched);
                if (!conflict.isEmpty()) {
                    out.pending++;
                    addOutcome(out, pr, action, ReconCommit.ST_PENDING, 0, conflict);
                    continue;
                }
                Txn t = copyTxn(pr.row.txn);
                t.id = 0;
                t.source = 2;
                t.raw = "recon|" + req.file.channel + "|" + req.file.fileFp;
                String fpKey = "recon|" + pr.row.rowFp;
                ReconLedger.AddResult ar = ledger.add(t, fpKey, action == ReconAction.KEEP);
                if (ar == null || ar.status == ReconLedger.ADD_FAILED) {
                    out.failed++;
                    addOutcome(out, pr, action, ReconCommit.ST_FAILED, 0, "写入账本失败，可仅重试失败项");
                    continue;
                }
                if (ar.status == ReconLedger.ADD_DUPLICATE) {
                    out.pending++;
                    addOutcome(out, pr, action, ReconCommit.ST_PENDING, 0,
                            "账本已有相同记录（可能来自并发或重叠导入），未重复新增，请重新核对");
                    continue;
                }
                // The main ledger has committed. Count this before touching the second database.
                out.added++;
                if (pr.row.txn.kind == 1) out.addedIncomeCents += pr.row.txn.cents;
                else out.addedExpenseCents += pr.row.txn.cents;
                ReconLinks.Link l = makeLink(req.file, pr, action, ar.id);
                try {
                    links.save(l);
                } catch (Throwable e) {
                    out.missingLinks.add(l);
                    addOutcome(out, pr, action, ReconCommit.ST_ADDED, ar.id,
                            "已入账，关联待修复");
                    continue;
                }
                linksNow.put(fp, l);
                addOutcome(out, pr, action, ReconCommit.ST_ADDED, ar.id,
                        (action == ReconAction.KEEP ? "已保留为独立交易并新增" : "已补记") + "，账本记录 #" + ar.id);
                continue;
            }

            // ---- 关联已有记录 / 仅补空白字段 ----
            if (action == ReconAction.LINK || action == ReconAction.ENRICH) {
                long targetId = resolveTarget(pr, d);
                // 先复核目标记录是否还在、是否被改、是否已被其他行占用（删除/编辑给出明确原因）
                String bad = validateTarget(targetId, pr, req.preview, fresh, linksNow);
                if (!bad.isEmpty()) {
                    out.pending++;
                    addOutcome(out, pr, action, ReconCommit.ST_PENDING, targetId, bad);
                    continue;
                }
                // 再复核：预览后出现新的相符记录 / 该行匹配结果发生变化 → 回待核对
                if (fr != null) {
                    boolean changed = false;
                    for (Long id : fr.relatedLedgerIds) {
                        if (!containsId(pr.relatedLedgerIds, id)) {
                            out.pending++;
                            addOutcome(out, pr, action, ReconCommit.ST_PENDING, targetId,
                                    "预览后账本出现新的相符记录，请重新核对");
                            changed = true;
                            break;
                        }
                    }
                    if (changed) continue;
                    if (pr.ledger != null && (fr.group != ReconRow.GROUP_MATCHED
                            || fr.ledger == null || fr.ledger.id != targetId)) {
                        out.pending++;
                        addOutcome(out, pr, action, ReconCommit.ST_PENDING, targetId,
                                "预览后该行的匹配结果发生变化，请重新核对");
                        continue;
                    }
                }
                Txn target = fresh.findLedger(targetId);
                if (action == ReconAction.LINK) {
                    if (existing != null && existing.action == ReconAction.LINK
                            && existing.ledgerId == targetId) {
                        out.skipped++;
                        addOutcome(out, pr, action, ReconCommit.ST_SKIPPED, targetId, "此前已关联");
                        continue;
                    }
                    ReconLinks.Link l = makeLink(req.file, pr, ReconAction.LINK, targetId);
                    try {
                        links.save(l);
                    } catch (Throwable t) {
                        out.failed++;
                        addOutcome(out, pr, action, ReconCommit.ST_FAILED, targetId, "保存关联失败，可重试");
                        continue;
                    }
                    linksNow.put(fp, l);
                    out.linked++;
                    addOutcome(out, pr, action, ReconCommit.ST_LINKED, targetId,
                            "已关联到账本记录 #" + targetId + "（不改账本内容）");
                    continue;
                }
                // ENRICH：只补空白字段
                ReconLedger.FillPlan plan = fillPlan(target, pr.row);
                if (plan.isEmpty()) {
                    out.skipped++;
                    addOutcome(out, pr, action, ReconCommit.ST_SKIPPED, targetId, "目标记录没有可补的空白字段（或已不匹配），未改动");
                    continue;
                }
                int written = ledger.fill(targetId, plan);
                if (written <= 0) {
                    // 目标刚刚复核仍存在且计划非空，此处写不进去按失败处理，可仅重试失败项；
                    // 若重试时目标已消失，会由 validateTarget 转为待核对。
                    out.failed++;
                    addOutcome(out, pr, action, ReconCommit.ST_FAILED, targetId,
                            "补全写入失败，可仅重试失败项");
                    continue;
                }
                ReconLinks.Link l = makeLink(req.file, pr, ReconAction.ENRICH, targetId);
                try {
                    links.save(l);
                } catch (Throwable t) {
                    out.enriched++;
                    out.missingLinks.add(l);
                    addOutcome(out, pr, action, ReconCommit.ST_ENRICHED, targetId,
                            "已补全，关联待修复");
                    continue;
                }
                linksNow.put(fp, l);
                out.enriched++;
                addOutcome(out, pr, action, ReconCommit.ST_ENRICHED, targetId,
                        "已仅补空白字段：" + join(plan.fieldLabels(), "、"));
                continue;
            }

            // 未知动作 → 回待核对
            out.pending++;
            addOutcome(out, pr, action, ReconCommit.ST_PENDING, 0, "未知动作，未写入");
        }

        // 记录失败/待处理明细，供 UI 定位与仅重试失败项
        for (ReconCommit.Outcome o : out.outcomes) {
            if (o.state == ReconCommit.ST_FAILED) out.failedRows.add(o);
            else if (o.state == ReconCommit.ST_PENDING) out.pendingRows.add(o);
        }
        return out;
    }

    /** 复核：预览后是否出现新的相符记录、预览时的候选是否被改删。 */
    private static String addConflict(ReconResult.RowResult pr, ReconResult.RowResult fr,
                                      ReconResult preview, ReconResult fresh, boolean keepOnMatched) {
        if (fr == null) return "无法复核该行，未写入";
        if (fr.group == ReconRow.GROUP_MATCHED && fr.ledger != null
                && !(keepOnMatched && pr.ledger != null && fr.ledger.id == pr.ledger.id)) {
            return "预览后账本出现匹配记录，未重复新增，请重新核对";
        }
        for (Long id : fr.relatedLedgerIds) {
            if (!containsId(pr.relatedLedgerIds, id)) {
                return "预览后账本出现新的相符记录，未重复新增，请重新核对";
            }
        }
        for (Long id : pr.relatedLedgerIds) {
            Txn before = preview.findLedger(id);
            if (before == null) continue;
            Txn after = fresh.findLedger(id);
            if (after == null) return "预览时的候选账本记录已被删除，请重新核对";
            if (!sameRecord(before, after)) return "预览时的候选账本记录已被修改，请重新核对";
        }
        return "";
    }

    private static String validateTarget(long targetId, ReconResult.RowResult pr, ReconResult preview,
                                         ReconResult fresh, Map<String, ReconLinks.Link> linksNow) {
        if (targetId <= 0) return "未选择要关联的账本记录";
        Txn before = preview.findLedger(targetId);
        if (before == null) return "目标记录不在预览快照中，请重新对账";
        Txn after = fresh.findLedger(targetId);
        if (after == null) return "目标账本记录已被删除，未写入，请重新核对";
        if (!sameRecord(before, after)) return "目标账本记录在预览后被修改，未写入，请重新核对";
        String fp = pr.row.rowFp;
        for (ReconLinks.Link l : linksNow.values()) {
            if (l == null || l.ledgerId != targetId || l.action == ReconAction.IGNORE) continue;
            if (!fp.equals(l.rowFp)) return "该账本记录已关联到其他文件行，不能重复分配";
        }
        for (ReconResult.RowResult other : fresh.rows) {
            if (other.row.rowFp.equals(fp)) continue;
            if (other.ledger != null && other.ledger.id == targetId) {
                return "该账本记录已匹配到其他文件行，不能重复分配";
            }
        }
        return "";
    }

    private static long resolveTarget(ReconResult.RowResult pr, ReconAction.Decision d) {
        if (d != null && d.targetId > 0) return d.targetId;
        if (pr == null) return 0;
        return pr.singleTargetId();
    }

    private static void addOutcome(ReconCommit.Result out, ReconResult.RowResult pr, int action,
                                   int state, long ledgerId, String detail) {
        out.outcomes.add(new ReconCommit.Outcome(pr.row, action, state, ledgerId, detail));
    }

    private static ReconLinks.Link makeLink(ReconFile file, ReconResult.RowResult pr, int action, long ledgerId) {
        return new ReconLinks.Link(pr.row.rowFp, file.fileFp, pr.row.lineNo, pr.row.txn.tradeNo,
                pr.row.txn.ts, pr.row.txn.cents, pr.row.txn.kind, pr.row.txn.merchant, action, ledgerId);
    }

    // =====================================================================
    // 仅补空白字段
    // =====================================================================

    /**
     * 计算「仅补空白字段」计划：只在目标字段为空（分类为空或「其他」）时补，
     * 绝不动金额、时间、方向、来源；绝不覆盖已有商户、备注、具体分类。
     */
    public static ReconLedger.FillPlan fillPlan(Txn target, ReconRow row) {
        ReconLedger.FillPlan p = new ReconLedger.FillPlan();
        if (target == null || row == null) return p;
        Txn src = row.txn;
        String tm = trim(target.merchant);
        String sm = trim(src.merchant);
        if (tm.isEmpty() && !sm.isEmpty()) p.merchant = sm;

        String tn = trim(target.note);
        String sn = trim(src.note);
        if (tn.isEmpty() && !sn.isEmpty()) p.note = sn;

        String tc = trim(target.category);
        String sc = trim(src.category);
        if ((tc.isEmpty() || "其他".equals(tc)) && !sc.isEmpty() && !"其他".equals(sc)) p.category = sc;

        String tsc = trim(target.srcCat);
        String ssc = trim(src.srcCat);
        if (tsc.isEmpty() && !ssc.isEmpty()) p.srcCat = ssc;

        String tno = ReconText.normTradeNo(target.tradeNo);
        String sno = ReconText.normTradeNo(src.tradeNo);
        if (tno.isEmpty() && !sno.isEmpty()) p.tradeNo = sno;
        return p;
    }

    private static void applyFillable(ReconResult.RowResult rr, Txn target) {
        ReconLedger.FillPlan plan = fillPlan(target, rr.row);
        rr.enrichable = !plan.isEmpty();
        rr.fillFields.clear();
        rr.fillFields.addAll(plan.fieldLabels());
    }

    // =====================================================================
    // 匹配辅助
    // =====================================================================

    private static Map<String, ReconLinks.Link> loadLinks(ReconLinks links) {
        if (links == null) return new HashMap<String, ReconLinks.Link>();
        Map<String, ReconLinks.Link> m = links.loadAll();
        if (m == null) throw new IllegalStateException("Link store unavailable");
        return m;
    }

    /** 1 = 同商户，0 = 一方为空（兼容），-1 = 双方明确不同（冲突）。 */
    static int merchantRelation(String a, String b) {
        String x = ReconText.normMerchant(a);
        String y = ReconText.normMerchant(b);
        if (x.isEmpty() || y.isEmpty()) return 0;
        return x.equals(y) ? 1 : -1;
    }

    private static String merchantNote(ReconRow row, Txn t, boolean forBasis) {
        int rel = merchantRelation(row.txn.merchant, t.merchant);
        if (rel == 1) return "、同商户";
        return "（商户一方为空）";
    }

    private static String tradeNote(ReconRow row, Txn t) {
        String rno = ReconText.normTradeNo(row.txn.tradeNo);
        String tno = ReconText.normTradeNo(t.tradeNo);
        if (!rno.isEmpty() && tno.isEmpty()) return "；账本无交易单号";
        if (rno.isEmpty() && !tno.isEmpty()) return "；文件无交易单号";
        if (!rno.isEmpty() && rno.equals(tno)) return "；交易单号一致";
        return "";
    }

    private static boolean crossChannel(String fileChannel, Txn t) {
        if (fileChannel == null || fileChannel.isEmpty() || "generic".equals(fileChannel)) return false;
        String b = ReconText.channelOfTxn(t);
        if (b == null || b.isEmpty() || "generic".equals(b)) return false;
        return !fileChannel.equals(b);
    }

    private static String crossNote(ReconRow row, Txn t) {
        if (!crossChannel(row.channel, t)) return "";
        return "；来源渠道不同（文件：" + ReconText.channelLabel(row.channel) + "，账本："
                + ReconText.channelLabel(ReconText.channelOfTxn(t)) + "），交易单号一致仍视为同一笔";
    }

    private static String exactReviewBasis(ReconRow row, List<Txn> cands, List<Txn> auto,
                                           boolean conflict, boolean cross) {
        StringBuilder sb = new StringBuilder();
        if (cands.size() > 1) sb.append("同秒同额同向有 ").append(cands.size()).append(" 条候选账本记录");
        else sb.append("同秒同额同向有 1 条候选账本记录");
        if (conflict) sb.append("，但商户不一致，不能直接视为同一笔");
        if (cross) {
            String ledgerCh = "";
            for (Txn t : cands) {
                if (crossChannel(row.channel, t)) {
                    ledgerCh = ReconText.channelLabel(ReconText.channelOfTxn(t));
                    break;
                }
            }
            sb.append("，且来源渠道不同（文件：").append(ReconText.channelLabel(row.channel))
                    .append("，账本：").append(ledgerCh.isEmpty() ? "其他平台" : ledgerCh).append("）");
        }
        if (!conflict && !cross && auto.size() > 1) sb.append("，无法唯一确定");
        sb.append("，需人工确认");
        return sb.toString();
    }

    private static String nearbyBasis(ReconRow row, List<Txn> cands) {
        long minGap = Long.MAX_VALUE;
        boolean cross = false;
        String crossLedgerCh = "";
        boolean conflict = false;
        boolean hasLedgerNo = false;
        boolean hasFileNo = !ReconText.normTradeNo(row.txn.tradeNo).isEmpty();
        for (Txn t : cands) {
            long g = Math.abs(t.ts - row.txn.ts);
            if (g < minGap) minGap = g;
            if (crossChannel(row.channel, t)) {
                cross = true;
                if (crossLedgerCh.isEmpty()) crossLedgerCh = ReconText.channelLabel(ReconText.channelOfTxn(t));
            }
            if (merchantRelation(row.txn.merchant, t.merchant) < 0) conflict = true;
            if (!ReconText.normTradeNo(t.tradeNo).isEmpty()) hasLedgerNo = true;
        }
        StringBuilder sb = new StringBuilder();
        if (cands.size() > 1) sb.append("有 ").append(cands.size()).append(" 条候选账本记录；");
        sb.append("同额同向，时间相差 ").append(ReconText.gap(row.txn.ts, row.txn.ts + minGap));
        if (conflict) sb.append("；商户不一致，不能仅凭同额合并");
        if (cross) {
            sb.append("；存在其他平台记录（文件：").append(ReconText.channelLabel(row.channel))
                    .append("，账本：").append(crossLedgerCh.isEmpty() ? "其他平台" : crossLedgerCh).append("）");
        }
        if (hasFileNo && !hasLedgerNo) sb.append("；账本无交易单号");
        if (!hasFileNo && hasLedgerNo) sb.append("；文件无交易单号");
        sb.append("；仅候选，需人工判断");
        return sb.toString();
    }

    private static List<Txn> nearbyCandidates(ReconRow row, List<Txn> byTs, Map<Long, String> claimed) {
        List<Txn> out = new ArrayList<Txn>();
        long from = row.txn.ts - NEARBY_MS;
        long to = row.txn.ts + NEARBY_MS;
        int i = lowerBound(byTs, from);
        String rno = ReconText.normTradeNo(row.txn.tradeNo);
        for (; i < byTs.size(); i++) {
            Txn t = byTs.get(i);
            if (t.ts > to) break;
            if (claimed.containsKey(Long.valueOf(t.id))) continue;
            if (t.cents != row.txn.cents || t.kind != row.txn.kind) continue;
            String tno = ReconText.normTradeNo(t.tradeNo);
            if (!rno.isEmpty() && !tno.isEmpty() && !rno.equals(tno)) continue; // 交易单号冲突
            out.add(t);
        }
        return out;
    }

    /** 疑似重复行的可选用候选：同交易单号（任意时间）或 ±3 分钟内同额同向、交易单号不冲突；排除已占用。 */
    private static List<Txn> looseCandidates(ReconRow row, Map<Long, List<Txn>> bySecond,
                                             List<Txn> byTs, Map<String, List<Txn>> byTradeNo,
                                             Map<Long, String> claimed) {
        List<Txn> out = new ArrayList<Txn>();
        Set<Long> seen = new HashSet<Long>();
        String rno = ReconText.normTradeNo(row.txn.tradeNo);
        if (!rno.isEmpty()) {
            List<Txn> same = byTradeNo.get(rno);
            if (same != null) {
                for (Txn t : same) {
                    if (claimed.containsKey(Long.valueOf(t.id))) continue;
                    if (seen.add(Long.valueOf(t.id))) out.add(t);
                }
            }
        }
        for (Txn t : nearbyCandidates(row, byTs, claimed)) {
            if (seen.add(Long.valueOf(t.id))) out.add(t);
        }
        List<Txn> sec = bySecond.get(Long.valueOf(row.txn.ts / 1000L));
        if (sec != null) {
            for (Txn t : sec) {
                if (claimed.containsKey(Long.valueOf(t.id))) continue;
                if (t.cents != row.txn.cents || t.kind != row.txn.kind) continue;
                String tno = ReconText.normTradeNo(t.tradeNo);
                if (!rno.isEmpty() && !tno.isEmpty() && !rno.equals(tno)) continue;
                if (seen.add(Long.valueOf(t.id))) out.add(t);
            }
        }
        Collections.sort(out, new Comparator<Txn>() {
            @Override
            public int compare(Txn a, Txn b) {
                return a.ts < b.ts ? -1 : (a.ts == b.ts ? 0 : 1);
            }
        });
        return out;
    }

    private static int lowerBound(List<Txn> list, long ts) {
        int lo = 0;
        int hi = list.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (list.get(mid).ts < ts) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    // =====================================================================
    // 快照比对 / 工具
    // =====================================================================

    /**
     * 账本记录快照是否一致（用于提交复核「被编辑」）：比较用户可见字段与匹配标识。
     * 只补空白字段不会改动金额、时间、方向与已有内容。
     */
    public static boolean sameRecord(Txn a, Txn b) {
        if (a == null || b == null) return false;
        return a.id == b.id && a.ts == b.ts && a.cents == b.cents && a.kind == b.kind
                && eq(a.category, b.category) && eq(a.merchant, b.merchant)
                && eq(a.note, b.note) && eq(a.tradeNo, b.tradeNo) && eq(a.srcCat, b.srcCat);
    }

    public static Txn copyTxn(Txn s) {
        Txn t = new Txn();
        if (s == null) return t;
        t.id = s.id;
        t.ts = s.ts;
        t.cents = s.cents;
        t.kind = s.kind;
        t.category = s.category;
        t.merchant = s.merchant;
        t.note = s.note;
        t.source = s.source;
        t.raw = s.raw;
        t.tradeNo = s.tradeNo;
        t.srcCat = s.srcCat;
        t.ocrImage = s.ocrImage;
        t.ocrRow = s.ocrRow;
        return t;
    }

    public static String actionKey(int action) {
        switch (action) {
            case ReconAction.ADD: return "ADD";
            case ReconAction.LINK: return "LINK";
            case ReconAction.ENRICH: return "ENRICH";
            case ReconAction.KEEP: return "KEEP";
            case ReconAction.IGNORE: return "IGNORE";
            default: return "SKIP";
        }
    }

    private static boolean containsId(List<Long> ids, Long id) {
        if (ids == null || id == null) return false;
        for (Long x : ids) {
            if (x != null && x.longValue() == id.longValue()) return true;
        }
        return false;
    }

    private static boolean eq(String a, String b) {
        return (a == null ? "" : a).equals(b == null ? "" : b);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(p);
        }
        return sb.toString();
    }

    // ---- 账期整月判断 ----

    private static long dayStart(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static long dayEnd(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        c.set(Calendar.HOUR_OF_DAY, 23);
        c.set(Calendar.MINUTE, 59);
        c.set(Calendar.SECOND, 59);
        c.set(Calendar.MILLISECOND, 999);
        return c.getTimeInMillis();
    }

    static boolean isFullMonth(long from, long to) {
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(from);
        if (a.get(Calendar.DAY_OF_MONTH) != 1) return false;
        if (a.get(Calendar.HOUR_OF_DAY) != 0 || a.get(Calendar.MINUTE) != 0
                || a.get(Calendar.SECOND) != 0 || a.get(Calendar.MILLISECOND) != 0) return false;
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(to);
        if (b.get(Calendar.YEAR) != a.get(Calendar.YEAR) || b.get(Calendar.MONTH) != a.get(Calendar.MONTH)) {
            return false;
        }
        Calendar n = (Calendar) b.clone();
        n.add(Calendar.DAY_OF_MONTH, 1);
        return n.get(Calendar.DAY_OF_MONTH) == 1;
    }
}
