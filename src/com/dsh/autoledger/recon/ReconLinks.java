package com.dsh.autoledger.recon;

import java.util.Map;

/**
 * 对账关联映射的持久化接口：rowFp（稳定行指纹）→ 已处理的账本记录或忽略决定。
 * Android 端用独立 SQLite（ReconStore，不动账本 Db）；桌面测试用内存实现。
 *
 * 映射是本机数据：只保存匹配必需的交易单号/时间/金额/商户等，不保存账单正文，不写诊断与日志。
 */
public interface ReconLinks {

    final class Link {
        public String rowFp = "";
        public String fileFp = "";
        public int lineNo;
        public String tradeNo = "";
        public long ts;
        public long cents;
        public int kind;
        public String merchant = "";
        public int action = ReconAction.SKIP;
        public long ledgerId;
        public long updated;

        public Link() {
        }

        public Link(String rowFp, String fileFp, int lineNo, String tradeNo, long ts, long cents,
                    int kind, String merchant, int action, long ledgerId) {
            this.rowFp = rowFp;
            this.fileFp = fileFp;
            this.lineNo = lineNo;
            this.tradeNo = tradeNo == null ? "" : tradeNo;
            this.ts = ts;
            this.cents = cents;
            this.kind = kind;
            this.merchant = merchant == null ? "" : merchant;
            this.action = action;
            this.ledgerId = ledgerId;
            this.updated = System.currentTimeMillis();
        }
    }

    /** 全部映射；无数据时返回空 Map（不返回 null）。 */
    Map<String, Link> loadAll();

    /** 保存/覆盖一条映射；失败时抛运行时异常，由提交逻辑记为失败。 */
    void save(Link link);
}
