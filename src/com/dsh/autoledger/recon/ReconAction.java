package com.dsh.autoledger.recon;

/**
 * 智能对账的逐行动作（A09）：
 * 补记 / 关联已有记录 / 仅补空白字段 / 保留为独立交易 / 忽略 / 暂不处理。
 */
public final class ReconAction {

    /** 暂不处理：不写账、不记映射，下次对账仍会出现。默认动作。 */
    public static final int SKIP = 0;
    /** 补记：用文件行新增一条账本记录。 */
    public static final int ADD = 1;
    /** 关联已有记录：把文件行关联到用户选定的账本记录，不改账本内容。 */
    public static final int LINK = 2;
    /** 仅补空白字段：关联到账本记录，并只补空白的商户/分类/备注/来源分类/交易单号。 */
    public static final int ENRICH = 3;
    /** 保留为独立交易：疑似重复的行也作为一笔新账写入（强制新增，跳过指纹去重）。 */
    public static final int KEEP = 4;
    /** 忽略：不写账，记录「已忽略」，下次对账不再提示。 */
    public static final int IGNORE = 5;

    private ReconAction() {
    }

    public static boolean isAdd(int action) {
        return action == ADD || action == KEEP;
    }

    public static String label(int action) {
        return ReconText.actionLabel(action);
    }

    /** 一条文件行的用户决定：动作 + 目标账本记录（LINK/ENRICH 用）。 */
    public static final class Decision {
        public int action = SKIP;
        public long targetId = 0L;

        public Decision() {
        }

        public Decision(int action, long targetId) {
            this.action = action;
            this.targetId = targetId;
        }

        public static Decision of(int action) {
            return new Decision(action, 0L);
        }

        public static Decision link(long targetId) {
            return new Decision(LINK, targetId);
        }

        public static Decision enrich(long targetId) {
            return new Decision(ENRICH, targetId);
        }

        public Decision copy() {
            return new Decision(action, targetId);
        }
    }
}
