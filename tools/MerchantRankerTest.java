import com.dsh.autoledger.MerchantRanker;
import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** 统计页商户支出排行聚合测试。 */
public class MerchantRankerTest {

    static int pass = 0, fail = 0;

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

    static long time(int y, int m, int d, int hh, int mm) {
        Calendar c = Calendar.getInstance();
        c.set(y, m - 1, d, hh, mm, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static Txn txn(String merchant, long cents, int kind, long ts) {
        Txn t = new Txn();
        t.merchant = merchant;
        t.cents = cents;
        t.kind = kind;
        t.ts = ts;
        return t;
    }

    public static void main(String[] args) {
        long from = time(2026, 4, 1, 0, 0);
        long to = time(2026, 5, 1, 0, 0);
        List<Txn> data = new ArrayList<Txn>();
        data.add(txn("甲店", 2400, 0, time(2026, 4, 10, 9, 0)));
        data.add(txn("甲店", 2200, 0, time(2026, 4, 10, 10, 0)));
        data.add(txn("乙店", 3800, 0, time(2026, 4, 10, 11, 0)));
        data.add(txn("甲店", 1000, 1, time(2026, 4, 10, 12, 0)));   // 收入不抵支出
        data.add(txn("", 600, 0, time(2026, 4, 10, 13, 0)));        // 未填写商户
        data.add(txn("丙店", 50, 0, time(2026, 4, 10, 14, 0)));
        data.add(txn("丁店", 50, 0, time(2026, 4, 10, 15, 0)));
        data.add(txn("戊店", 50, 0, time(2026, 4, 10, 16, 0)));
        data.add(txn("己店", 50, 0, time(2026, 4, 10, 17, 0)));

        MerchantRanker.Result r = MerchantRanker.expense(data, from, to);
        check("商户数（不含空商户）", r.merchants.size(), 6);
        check("甲店第一", r.merchants.get(0).name, "甲店");
        check("甲店金额 46.00", r.merchants.get(0).cents, 4600L);
        check("甲店 2 笔", r.merchants.get(0).count, 2);
        check("乙店第二", r.merchants.get(1).name, "乙店");
        check("乙店金额 38.00", r.merchants.get(1).cents, 3800L);
        check("空商户单列", r.blank == null ? "null" : r.blank.name, "未填写商户");
        check("空商户金额 6.00", r.blank == null ? 0L : r.blank.cents, 600L);
        check("空商户不计商户数", r.merchants.size() == 6, true);
        check("总支出 9,200 分", r.totalExpense, 9200L);
        long sum = r.blank == null ? 0 : r.blank.cents;
        for (MerchantRanker.Entry e : r.merchants) sum += e.cents;
        check("商户+空商户=总支出", sum, r.totalExpense);
        check("同额按商户名排序", r.merchants.get(2).name, "丁店");

        // 跨月记录不计入；只保留范围内支出。
        List<Txn> cross = new ArrayList<Txn>();
        cross.add(txn("店", 100, 0, time(2026, 3, 31, 23, 59)));
        cross.add(txn("店", 200, 0, time(2026, 4, 1, 0, 0)));
        MerchantRanker.Result cr = MerchantRanker.expense(cross, from, to);
        check("跨月排除", cr.totalExpense, 200L);

        // 只有空商户也能得到可展示结果。
        List<Txn> blanks = new ArrayList<Txn>();
        blanks.add(txn(null, 300, 0, time(2026, 4, 2, 9, 0)));
        blanks.add(txn("   ", 500, 0, time(2026, 4, 2, 10, 0)));
        MerchantRanker.Result br = MerchantRanker.expense(blanks, from, to);
        check("全空无排名商户", br.merchants.isEmpty(), true);
        check("全空仍可查账", br.blank == null ? 0 : br.blank.count, 2);
        check("全空金额", br.blank == null ? 0L : br.blank.cents, 800L);

        // 只有收入/无支出。
        List<Txn> incomeOnly = new ArrayList<Txn>();
        incomeOnly.add(txn("工资", 9000, 1, time(2026, 4, 2, 9, 0)));
        MerchantRanker.Result ir = MerchantRanker.expense(incomeOnly, from, to);
        check("无支出无榜", ir.merchants.isEmpty() && ir.blank == null && ir.totalExpense == 0, true);

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
