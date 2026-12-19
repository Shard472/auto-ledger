package com.dsh.autoledger;

import java.util.Locale;

/**
 * 三页汇总与预算的共用计算（纯 Java）。
 * 月结余 = 收入 - 支出；预算剩余 = 月预算 + 月结余；剩余为负才超限。
 * 预算只约束月结余，不参与收入/支出分类、趋势和商户排行。
 */
public final class BalanceMath {

    private BalanceMath() {
    }

    /** 结余 = 收入 - 支出。 */
    public static long balance(long income, long expense) {
        return income - expense;
    }

    /** 预算剩余 = 月预算 + 月结余。未设置预算时按 0 处理。 */
    public static long remaining(long budget, long balance) {
        if (budget <= 0) return 0;
        return budget + balance;
    }

    /** 剩余为负才超限；等于零是额度刚好用完，不算超限。 */
    public static boolean over(long budget, long balance) {
        return budget > 0 && remaining(budget, balance) < 0;
    }

    /** 超限金额 = -剩余；未超限返回 0。 */
    public static long overAmount(long budget, long balance) {
        long rem = remaining(budget, balance);
        return budget > 0 && rem < 0 ? -rem : 0;
    }

    /** 净占用：max(0, -月结余)，用于进度条分子（未封顶）。 */
    public static long netUsed(long balance) {
        return balance < 0 ? -balance : 0;
    }

    /** 进度条比例，限制在 0..100。预算 <= 0 时返回 0，不除零。 */
    public static double barPercent(long budget, long balance) {
        if (budget <= 0) return 0d;
        double pct = netUsed(balance) * 100.0 / budget;
        if (pct < 0) return 0d;
        if (pct > 100) return 100d;
        return pct;
    }

    /** 实际进度百分比（可能 >100，用于文字显示）。预算 <= 0 时返回 0。 */
    public static double usedPercent(long budget, long balance) {
        if (budget <= 0) return 0d;
        return netUsed(balance) * 100.0 / budget;
    }

    /** 绝对值金额，如 "1,234.56"；不包含 ¥。 */
    public static String money(long cents) {
        long abs = Math.abs(cents);
        return String.format(Locale.US, "%,d.%02d", abs / 100, abs % 100);
    }

    /** 无符号人民币，如 "¥1,234.56"（用于收入/支出/预算/剩余等非结余数字）。 */
    public static String yuan(long cents) {
        return "¥" + money(cents);
    }

    /**
     * 结余带符号格式化：正数 "+¥600.00"，负数 "-¥600.00"，零 "¥0.00"。
     * Ui.money 仍只格式化绝对值，本方法负责符号。
     */
    public static String signedYuan(long cents) {
        if (cents > 0) return "+¥" + money(cents);
        if (cents < 0) return "-¥" + money(cents);
        return "¥0.00";
    }

    /** 预算剩余/超出文案：剩余 "剩余 ¥400.00"，超限 "超出 ¥0.01"（不截断金额）。 */
    public static String remainingText(long budget, long balance) {
        long rem = remaining(budget, balance);
        if (budget > 0 && rem < 0) return "超出 ¥" + money(-rem);
        return "剩余 ¥" + money(rem);
    }

    /**
     * 进度/净结余文案：
     * - 正结余：显示 "净结余 +¥600.00"，替代负百分比；
     * - 零或负结余：显示 "已用 X%"，超限时保留实际比例（如 120.0% / 100.001%）。
     */
    public static String usageText(long budget, long balance) {
        if (budget <= 0) return "";
        if (balance > 0) return "净结余 " + signedYuan(balance);
        double pct = usedPercent(budget, balance);
        String pctText;
        if (pct > 100.0 && pct < 100.1) {
            pctText = String.format(Locale.US, "%.3f", pct);
        } else {
            pctText = String.format(Locale.US, "%.1f", pct);
        }
        return "已用 " + pctText + "%";
    }
}
