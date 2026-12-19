import com.dsh.autoledger.BalanceMath;

/** A10/A11 共用结余与预算公式测试。 */
public class BalanceMathTest {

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

    static void row(String name, long income, long expense, long expectedBalance,
                    long expectedRemaining, boolean expectedOver,
                    long expectedOverAmount, String expectedRemainingText,
                    String expectedUsageText, double expectedBar) {
        long balance = BalanceMath.balance(income, expense);
        check(name + ".balance", balance, expectedBalance);
        check(name + ".remaining", BalanceMath.remaining(100000, balance), expectedRemaining);
        check(name + ".over", BalanceMath.over(100000, balance), expectedOver);
        check(name + ".overAmount", BalanceMath.overAmount(100000, balance), expectedOverAmount);
        check(name + ".remainingText", BalanceMath.remainingText(100000, balance), expectedRemainingText);
        check(name + ".usageText", BalanceMath.usageText(100000, balance), expectedUsageText);
        check(name + ".bar", BalanceMath.barPercent(100000, balance), expectedBar);
        check(name + ".usedPercent", BalanceMath.usedPercent(100000, balance) > 100d,
                expectedOver && expectedBalance < -100000);
    }

    public static void main(String[] args) {
        // A11 六组虚构数据，月预算均为 ¥1,000.00。
        row("row1 income600 expense1200", 60000, 120000, -60000, 40000, false, 0,
                "剩余 ¥400.00", "已用 60.0%", 60d);
        row("row2 income1200 expense600", 120000, 60000, 60000, 160000, false, 0,
                "剩余 ¥1,600.00", "净结余 +¥600.00", 0d);
        row("row3 income600 expense600", 60000, 60000, 0, 100000, false, 0,
                "剩余 ¥1,000.00", "已用 0.0%", 0d);
        row("row4 income600 expense1600", 60000, 160000, -100000, 0, false, 0,
                "剩余 ¥0.00", "已用 100.0%", 100d);
        row("row5 income600 expense1600.01", 60000, 160001, -100001, -1, true, 1,
                "超出 ¥0.01", "已用 100.001%", 100d);
        row("row6 income600 expense1800", 60000, 180000, -120000, -20000, true, 20000,
                "超出 ¥200.00", "已用 120.0%", 100d);

        // 带符号格式：正数加 +，负数带 -，零不带符号。
        check("signed positive", BalanceMath.signedYuan(60000), "+¥600.00");
        check("signed negative", BalanceMath.signedYuan(-60000), "-¥600.00");
        check("signed zero", BalanceMath.signedYuan(0), "¥0.00");
        check("signed large", BalanceMath.signedYuan(123456789), "+¥1,234,567.89");

        // 预算为 0/未设置：不除零、不超限、不显示进度。
        check("zero budget over", BalanceMath.over(0, -100000), false);
        check("zero budget rem", BalanceMath.remaining(0, -100000), 0L);
        check("zero budget pct", BalanceMath.usedPercent(0, -100000), 0d);
        check("zero budget bar", BalanceMath.barPercent(0, -100000), 0d);
        check("zero budget usage", BalanceMath.usageText(0, -100000), "");
        check("zero budget remText", BalanceMath.remainingText(0, -100000), "剩余 ¥0.00");

        // 正结余不封顶，剩余可高于原预算。
        check("positive remaining uncapped", BalanceMath.remainingText(100000, 60000), "剩余 ¥1,600.00");
        check("large positive balance", BalanceMath.balance(2000000, 0), 2000000L);
        check("positive usage with plus", BalanceMath.usageText(100000, 1), "净结余 +¥0.01");

        System.out.println("PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
