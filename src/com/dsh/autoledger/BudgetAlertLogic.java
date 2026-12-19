package com.dsh.autoledger;

/**
 * A11 预算提醒状态机（纯 Java，可桌面单测）。
 *
 * 月结余 = 收入 - 支出；预算剩余 = 月预算 + 月结余；剩余为负才超限。
 *  - 未设置/预算为 0：不除零、不提醒；若之前处于超限态则撤销并复位。
 *  - 未超限：撤销旧通知并复位（wasOver -> CLEAR），不发提醒。
 *  - 超限且此前未超限：ALERT 一次。
 *  - 超限且此前已超限：NONE（重复刷新不刷屏；已提醒过，即使通知被划掉也不重发）。
 * 只应传入当前自然月完整账本的收入/支出（分）。历史月变动不参与本判断。
 */
public final class BudgetAlertLogic {

    private BudgetAlertLogic() {
    }

    public static final int ACT_NONE = 0;
    public static final int ACT_ALERT = 1;
    public static final int ACT_CLEAR = 2;

    public static final class Step {
        public int action = ACT_NONE;
        public boolean over = false;
        public boolean wasOver = false;
        public long budget = 0;
        public long income = 0;
        public long expense = 0;
        public long balance = 0;
        public long remaining = 0;
        public long overAmount = 0;
        public String title = "";
        public String text = "";
        public String bigText = "";
    }

    /**
     * @param budget  月预算（分）；<=0 表示未设置/关闭
     * @param income  当前自然月总收入（分）
     * @param expense 当前自然月总支出（分）
     * @param wasOver 上一次已提交状态是否处于超限（已提醒）
     */
    public static Step evaluate(long budget, long income, long expense, boolean wasOver) {
        Step s = new Step();
        s.budget = budget;
        s.income = income;
        s.expense = expense;
        s.wasOver = wasOver;
        if (budget <= 0) {
            s.action = wasOver ? ACT_CLEAR : ACT_NONE;
            return s;
        }
        s.balance = BalanceMath.balance(income, expense);
        s.remaining = BalanceMath.remaining(budget, s.balance);
        s.over = BalanceMath.over(budget, s.balance);
        s.overAmount = BalanceMath.overAmount(budget, s.balance);
        if (!s.over) {
            s.action = wasOver ? ACT_CLEAR : ACT_NONE;
            return s;
        }
        if (wasOver) {
            // 已提醒过：不重复提醒，不刷屏。
            s.action = ACT_NONE;
            return s;
        }
        s.action = ACT_ALERT;
        s.title = "本月预算已超限";
        s.text = "已超出 " + BalanceMath.yuan(s.overAmount)
                + "（月预算 " + BalanceMath.yuan(budget)
                + "，本月结余 " + BalanceMath.signedYuan(s.balance) + "）";
        s.bigText = "按「月预算 + 月结余」计算，剩余为负才超限。当前 "
                + BalanceMath.remainingText(budget, s.balance)
                + "；月预算 " + BalanceMath.yuan(budget)
                + "，本月结余 " + BalanceMath.signedYuan(s.balance) + "。";
        return s;
    }
}
