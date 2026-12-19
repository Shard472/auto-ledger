package com.dsh.autoledger.recon;

import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Xlsx;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能对账的文件模型：复用现有 Csv / Xlsx 解析与 ImportPlanner 的安全语义，
 * 只额外暴露账期、有效/排除/待核对行、稳定行号与指纹。
 */
public final class ReconFile {

    public String fileName = "";
    /** 文件内容 SHA-256（用于重复对账/证据定位；不写诊断）。 */
    public String fileFp = "";
    public String format = "未知";
    /** wechat / alipay / generic。 */
    public String channel = "generic";
    public String error = "";
    public boolean periodExplicit;
    public long periodFrom;
    public long periodTo;
    public String periodText = "";
    /** 有效记录的最早/最晚时间；无有效记录为 0。 */
    public long recordFrom;
    public long recordTo;
    /** 解析到的数据行（有效 + 排除 + 待核对）。 */
    public int totalRows;
    /** 完全空白/说明行（无时间且无金额），不参与任何计数。 */
    public int ignoredRows;
    public int validCount;
    public int excludedCount;
    public int uncertainCount;
    public long incomeCents;
    public long expenseCents;
    public final List<ReconRow> valid = new ArrayList<ReconRow>();
    public final List<ReconRow> uncertain = new ArrayList<ReconRow>();
    public final List<ReconRow> excluded = new ArrayList<ReconRow>();
    public final List<ReconRow> all = new ArrayList<ReconRow>();
    private final Map<String, ReconRow> byFp = new HashMap<String, ReconRow>();

    private ReconFile() {
    }

    public ReconRow findRow(String rowFp) {
        return byFp.get(rowFp);
    }

    public String channelLabel() {
        return ReconText.channelLabel(channel);
    }

    /**
     * 解析用户选择的 CSV / XLSX 账单文件并做对账行分类。全过程本地离线，不联网。
     * 解析失败时 error 非空，不抛异常。
     */
    public static ReconFile parse(byte[] data, String fileName) {
        ReconFile f = new ReconFile();
        f.fileName = fileName == null ? "" : fileName;
        if (data == null || data.length == 0) {
            f.error = "文件是空的";
            return f;
        }
        f.fileFp = sha256(data);
        try {
            Csv.Parsed p = Xlsx.looksLikeXlsx(data) ? Xlsx.parse(data) : Csv.parseBytes(data);
            return fromParsed(p, f);
        } catch (Throwable t) {
            f.error = "无法解析这个文件（" + t.getClass().getSimpleName() + "）";
            return f;
        }
    }

    /** 已有 Csv.Parsed（CSV/XLSX 共用）时直接构建；便于桌面测试与复用。 */
    public static ReconFile fromParsed(Csv.Parsed p, ReconFile f) {
        if (f == null) f = new ReconFile();
        if (p == null) {
            f.error = "文件无法解析";
            return f;
        }
        if (p.error != null && !p.error.isEmpty()) {
            f.error = p.error;
            return f;
        }
        f.format = p.format == null || p.format.isEmpty() ? "未知" : p.format;
        f.channel = channelOfFormat(f.format);
        f.periodExplicit = p.periodExplicit;
        f.periodFrom = p.periodFrom;
        f.periodTo = p.periodTo;
        f.periodText = p.periodText == null ? "" : p.periodText;
        f.ignoredRows = p.ignoredRows;
        f.totalRows = p.rows.size() + p.ignoredRows;

        Map<String, Integer> seen = new HashMap<String, Integer>();
        int seq = 0;
        for (Csv.Row r : p.rows) {
            int state;
            if (Csv.reconUncertain(r.recon)) state = ReconRow.STATE_UNCERTAIN;
            else if (Csv.reconExcluded(r.recon)) state = ReconRow.STATE_EXCLUDED;
            else state = ReconRow.STATE_VALID;

            int mySeq = 0;
            String fp = "";
            int dup = 0;
            if (state == ReconRow.STATE_VALID) {
                mySeq = ++seq;
                String key = dupKey(r);
                Integer c = seen.get(key);
                dup = c == null ? 1 : c + 1;
                seen.put(key, dup);
                fp = sha256(f.channel + "|" + key + "|#" + dup);
            }
            ReconRow row = new ReconRow(r, f.channel, mySeq, fp, dup, state);
            f.all.add(row);
            if (state == ReconRow.STATE_VALID) {
                f.valid.add(row);
                f.byFp.put(fp, row);
                f.validCount++;
                if (r.txn.kind == 1) f.incomeCents += r.txn.cents;
                else f.expenseCents += r.txn.cents;
                if (f.recordFrom == 0 || r.txn.ts < f.recordFrom) f.recordFrom = r.txn.ts;
                if (r.txn.ts > f.recordTo) f.recordTo = r.txn.ts;
            } else if (state == ReconRow.STATE_UNCERTAIN) {
                f.uncertain.add(row);
                f.uncertainCount++;
            } else {
                f.excluded.add(row);
                f.excludedCount++;
            }
        }
        return f;
    }

    public static String channelOfFormat(String format) {
        if (format == null) return "generic";
        if (format.contains("微信")) return "wechat";
        if (format.contains("支付宝")) return "alipay";
        return "generic";
    }

    /**
     * 文件内重复判定键：有交易单号按单号；没有则按 时间+金额+方向+标准化商户+标准化备注。
     * 两个独立订单若交易单号不同，即便同店同额同分钟也不会被判成重复。
     */
    static String dupKey(Csv.Row r) {
        String no = ReconText.normTradeNo(r.txn.tradeNo);
        if (!no.isEmpty()) return "no|" + no;
        return "row|" + r.txn.ts + "|" + r.txn.cents + "|" + r.txn.kind + "|"
                + ReconText.normMerchant(r.txn.merchant) + "|" + ReconText.normNote(r.txn.note);
    }

    /** SHA-256 十六进制；用于文件/行稳定指纹。 */
    public static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data == null ? new byte[0] : data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256(String s) {
        try {
            return sha256(s.getBytes("UTF-8"));
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }
}
