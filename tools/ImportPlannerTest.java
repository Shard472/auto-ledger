import com.dsh.autoledger.ImportPlanner;
import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 导入配对回归测试（纯 Java）。覆盖 GPT 复查报告的分批导入矩阵。 */
public class ImportPlannerTest {

    static int pass = 0;
    static int fail = 0;
    static final long T = 1800000000000L;
    static final long CENTS = 1723L;

    static void check(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static Txn row(long ts, String merchant, String tradeNo) {
        Txn t = new Txn();
        t.ts = ts;
        t.cents = CENTS;
        t.kind = 0;
        t.merchant = merchant;
        t.tradeNo = tradeNo == null ? "" : tradeNo;
        t.source = 2;
        t.raw = "csv:通用账单";
        t.category = "购物";
        return t;
    }

    static Txn existing(long id, long ts, String merchant, int source, String raw, String note, String tradeNo) {
        Txn t = row(ts, merchant, tradeNo);
        t.id = id;
        t.source = source;
        t.raw = raw == null ? "" : raw;
        t.note = note == null ? "" : note;
        return t;
    }

    static Txn find(List<Txn> db, long id) {
        for (Txn t : db) if (t.id == id) return t;
        return null;
    }

    /** 按 MainActivity 的写入语义推进内存账本：新增分配 ID，补全时不覆盖已有不同商户。 */
    static void apply(List<Txn> db, ImportPlanner.Plan plan) {
        long next = 1;
        for (Txn t : db) if (t.id >= next) next = t.id + 1;
        for (ImportPlanner.Op op : plan.ops) {
            if (op.action == ImportPlanner.ADD) {
                op.row.id = next++;
                db.add(op.row);
            } else if (op.action == ImportPlanner.ENRICH) {
                Txn target = find(db, op.targetId);
                if (target == null) {
                    fail++;
                    System.out.println("  FAIL  配对目标不存在 id=" + op.targetId);
                    continue;
                }
                String nm = op.row.merchant == null ? "" : op.row.merchant.trim();
                String tm = target.merchant == null ? "" : target.merchant.trim();
                if (!nm.isEmpty() && (tm.isEmpty() || tm.equals(nm))) target.merchant = nm;
                if ((target.note == null || target.note.isEmpty()) && op.row.note != null) {
                    target.note = op.row.note;
                }
                if ((target.category == null || target.category.isEmpty() || "其他".equals(target.category))
                        && op.row.category != null && !op.row.category.isEmpty()) {
                    target.category = op.row.category;
                }
            }
        }
    }

    static String merchants(List<Txn> db) {
        StringBuilder sb = new StringBuilder();
        for (Txn t : db) {
            if (sb.length() > 0) sb.append('|');
            sb.append(t.ts).append(':').append(t.merchant);
        }
        return sb.toString();
    }

    static List<Txn> fresh() {
        return new ArrayList<Txn>();
    }

    public static void main(String[] args) {
        System.out.println("== 无预置记录");
        List<Txn> db = fresh();
        ImportPlanner.Plan p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("A+B 一次导入：新增 2", p.added, 2);
        check("A+B 一次导入：总数 2", db.size(), 2);
        check("A 商户", db.get(0).merchant, "示例甲店");
        check("B 商户", db.get(1).merchant, "示例乙店");
        check("总额 3446", db.get(0).cents + db.get(1).cents, 3446L);

        System.out.println("\n== 分批导入 A，然后 B（报告核心反例）");
        db = fresh();
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "")), db, false);
        apply(db, p);
        p = ImportPlanner.plan(Arrays.asList(row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("先 A 后 B：总数 2", db.size(), 2);
        check("先 A 后 B：A 商户没被改写", db.get(0).merchant, "示例甲店");
        check("先 A 后 B：B 商户", db.get(1).merchant, "示例乙店");
        check("先 A 后 B：总额 3446", db.get(0).cents + db.get(1).cents, 3446L);

        System.out.println("\n== 先 A，再导 A+B");
        db = fresh();
        apply(db, ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "")), db, false));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("A+B 二次导入：总数 2", db.size(), 2);
        check("A+B 二次导入：重复 1", p.duplicates, 1);
        check("A+B 二次导入：新增 1", p.added, 1);
        check("A+B 二次导入：A 商户", find(db, 1).merchant, "示例甲店");
        check("A+B 二次导入：B 商户", find(db, 2).merchant, "示例乙店");

        System.out.println("\n== A+B 重复导入两次");
        db = fresh();
        apply(db, ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("重复导入：总数仍 2", db.size(), 2);
        check("重复导入：新增 0", p.added, 0);
        check("重复导入：重复 2", p.duplicates, 2);

        System.out.println("\n== 预置自动记录 +123 / +120123，导 A+B");
        db = fresh();
        db.add(existing(1, T + 123, "", 0, "", "", ""));
        db.add(existing(2, T + 120123, "", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("两条自动记录：总数 2", db.size(), 2);
        check("两条自动记录：新增 0", p.added, 0);
        check("两条自动记录：补全 2", p.enriched, 2);
        check("+123 补到甲店", find(db, 1).merchant, "示例甲店");
        check("+120123 补到乙店", find(db, 2).merchant, "示例乙店");

        System.out.println("\n== 预置自动记录 +123，导 A+B");
        db = fresh();
        db.add(existing(1, T + 123, "", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("一条自动记录：总数 2", db.size(), 2);
        check("一条自动记录：新增 1", p.added, 1);
        check("一条自动记录：补全 1", p.enriched, 1);

        System.out.println("\n== 预置自动记录 +0（已有商户），导 A+B");
        db = fresh();
        db.add(existing(1, T, "示例甲店", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("+0：总数 2", db.size(), 2);
        check("+0：A 商户保留甲店", find(db, 1).merchant, "示例甲店");
        check("+0：B 商户乙店", find(db, 2).merchant, "示例乙店");
        check("+0：总额 3446", db.get(0).cents + db.get(1).cents, 3446L);

        System.out.println("\n== 预置自动记录 +0（空商户），精确命中应补全");
        db = fresh();
        db.add(existing(1, T, "", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("+0 空商户：总数 2", db.size(), 2);
        check("+0 空商户：补为甲店", find(db, 1).merchant, "示例甲店");
        check("+0 空商户：B 为乙店", find(db, 2).merchant, "示例乙店");

        System.out.println("\n== 反序导入 B，然后 A");
        db = fresh();
        apply(db, ImportPlanner.plan(Arrays.asList(row(T + 120000, "示例乙店", "")), db, false));
        apply(db, ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "")), db, false));
        check("反序：总数 2", db.size(), 2);
        check("反序：各自商户", merchants(db).contains(T + ":示例甲店") && merchants(db).contains((T + 120000) + ":示例乙店"), true);

        System.out.println("\n== 商户冲突不能顺手覆盖原商户");
        db = fresh();
        db.add(existing(1, T + 123, "示例甲店", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例乙店", "")), db, false);
        apply(db, p);
        check("冲突：新增一笔，不配对", p.added, 1);
        check("冲突：原记录保留甲店", find(db, 1).merchant, "示例甲店");
        check("冲突：总数 2", db.size(), 2);

        System.out.println("\n== 文件记录不互相配对，截图记录可以");
        db = fresh();
        db.add(existing(1, T, "示例甲店", 2, "csv:通用账单", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T + 120000, "示例乙店", "")), db, false);
        apply(db, p);
        check("文件记录不配对：新增 B", p.added, 1);
        check("文件记录不配对：总数 2", db.size(), 2);

        db = fresh();
        db.add(existing(1, T + 30000, "", 2, "ocr:single", "截图识别", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "")), db, false);
        apply(db, p);
        check("截图记录可补全：新增 0", p.added, 0);
        check("截图记录可补全：补全 1", p.enriched, 1);
        check("截图记录补商户", find(db, 1).merchant, "示例甲店");

        System.out.println("\n== 稳定交易号");
        db = fresh();
        db.add(existing(1, T + 60000, "示例甲店", 2, "csv:通用账单", "", "9001"));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "9001")), db, false);
        apply(db, p);
        check("同交易号跨时间匹配：总数 1", db.size(), 1);
        check("同交易号：新增 0", p.added, 0);
        check("同交易号：记重复 1", p.duplicates, 1);

        db = fresh();
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "8001"), row(T, "示例甲店", "8002")), db, false);
        apply(db, p);
        check("同秒同额不同交易号：新增 2", p.added, 2);
        check("同秒同额不同交易号：总数 2", db.size(), 2);

        System.out.println("\n== 同一份文件里的重复行");
        db = fresh();
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", "7001"), row(T, "示例甲店", "7001")), db, false);
        apply(db, p);
        check("重复行：新增 1", p.added, 1);
        check("重复行：重复 1", p.duplicates, 1);
        check("重复行：总数 1", db.size(), 1);

        System.out.println("\n== 全部记入（强制模式）");
        db = fresh();
        db.add(existing(1, T, "示例甲店", 0, "", "", ""));
        p = ImportPlanner.plan(Arrays.asList(row(T, "示例甲店", ""), row(T + 120000, "示例乙店", "")), db, true);
        apply(db, p);
        check("强制：新增 2", p.added, 2);
        check("强制：总数 3", db.size(), 3);

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
