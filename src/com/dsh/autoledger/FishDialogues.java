package com.dsh.autoledger;

/**
 * 小账的嘴（v5 预览稿，未定稿）。
 *
 * 纯 Java 决策层：不依赖 Android / 网络 / 数据库，方便单测与后续定稿替换。
 * 首页沿用捧碗立绘（character_review），统计沿用坐姿整图（character_sit_review）；
 * 本类只管理“说什么、什么时候能再说、当前是哪个场景”，不负责图片与布局。
 *
 * 文案基调：贪吃打工鱼。只报数、陪吃饭、不评价用户消费；预算紧时先安抚、不指责。
 * 所有台词均标记为预览稿，岚接入时可整段替换，不影响状态机接口。
 */
public final class FishDialogues {

    private FishDialogues() {
    }

    /** 预览稿标记；设置页、截图与交付文档都应保留这个说明。 */
    public static final String COPY_STATUS = "预览稿，未定稿";
    public static final boolean PREVIEW = true;

    /** SharedPreferences 键：是否允许点击角色换台词。 */
    public static final String K_TAP_ENABLED = "fish_tap_enabled";
    /** SharedPreferences 键：点击冷却毫秒数（3/6/12 秒）。 */
    public static final String K_COOLDOWN_MS = "fish_cooldown_ms";

    public static final boolean DEFAULT_TAP_ENABLED = true;
    public static final long DEFAULT_COOLDOWN_MS = 6000L;

    private static final long[] COOLDOWN_OPTIONS = {3000L, 6000L, 12000L};
    private static final String[] COOLDOWN_LABELS = {"3 秒", "6 秒", "12 秒"};

    /** 场景：首页（捧碗）或统计（坐姿）。 */
    public enum Scene {
        HOME, STATS
    }

    /** 心情/情境：空账、日常、有结余、预算紧。只影响默认台词，不评价用户。 */
    public enum Mood {
        EMPTY, NORMAL, POSITIVE, OVER_BUDGET
    }

    /** 点击结果：换到下一句 / 冷却中 / 开关关闭。 */
    public enum Reason {
        LINE, COOLDOWN, DISABLED
    }

    private static final String[] HOME_EMPTY = {
            "账本还空着，小鱼先替你守着饭盆。",
            "今天还没开张？先记一笔，小鱼就有数了。",
            "空账本不怕，小鱼陪你从第一笔开始。"
    };

    private static final String[] HOME_NORMAL = {
            "今天也在认真搬砖，先吃口热的再算账。",
            "饭要一口一口吃，账要一笔一笔记。",
            "小鱼守着饭盆，你慢慢记，不着急。"
    };

    private static final String[] HOME_POSITIVE = {
            "结余冒泡啦，给小鱼加个鸡腿庆祝一下？",
            "这个月有余粮，小鱼尾巴都翘起来了。",
            "攒下的每一口，都是下班的底气。"
    };

    private static final String[] HOME_OVER_BUDGET = {
            "预算有点紧，这月先跟小鱼吃食堂，下月再战。",
            "超出的部分小鱼先记着，饭还是要好好吃。",
            "钱包在减肥，小鱼陪你慢慢找回来。"
    };

    private static final String[] HOME_TAP = {
            "戳到饭盆啦，今天的饭还没吃完呢。",
            "别戳啦，鱼鳞要掉进账本里了。",
            "小鱼在干饭，有事慢慢说。"
    };

    private static final String[] STATS_EMPTY = {
            "这个周期还没开饭，小鱼坐着等第一笔。",
            "没有流水也不慌，先记一笔就能开席。",
            "账本空空的，小鱼的饭盆也空空的。"
    };

    private static final String[] STATS_NORMAL = {
            "坐着看账，小鱼把每一口都数清楚啦。",
            "这个周期的饭钱都排好队了，慢慢看。",
            "不催你，小鱼坐这儿陪你翻账本。"
    };

    private static final String[] STATS_POSITIVE = {
            "结余在冒泡，小鱼坐着都闻到鸡腿味。",
            "这个周期有剩，给自己留一口甜的。",
            "攒下的余粮，是下顿加餐的底气。"
    };

    private static final String[] STATS_OVER_BUDGET = {
            "预算见底了，先坐一会儿，小鱼陪你想想下顿。",
            "数字有点紧，但饭点不能省，慢慢调整就好。",
            "超出的部分先放这儿，小鱼不催也不怪。"
    };

    private static final String[] STATS_TAP = {
            "坐着也被戳到了，账本会记你一下哦。",
            "戳一下小鱼，本周的账也不会少一笔。",
            "小鱼在歇脚，账都替你数好啦。"
    };

    /** 返回某场景/心情的默认台词池（副本，外部可安全修改）。 */
    public static String[] lines(Scene scene, Mood mood) {
        Scene s = scene == null ? Scene.HOME : scene;
        Mood m = mood == null ? Mood.NORMAL : mood;
        if (s == Scene.HOME) {
            switch (m) {
                case EMPTY: return HOME_EMPTY.clone();
                case POSITIVE: return HOME_POSITIVE.clone();
                case OVER_BUDGET: return HOME_OVER_BUDGET.clone();
                default: return HOME_NORMAL.clone();
            }
        }
        switch (m) {
            case EMPTY: return STATS_EMPTY.clone();
            case POSITIVE: return STATS_POSITIVE.clone();
            case OVER_BUDGET: return STATS_OVER_BUDGET.clone();
            default: return STATS_NORMAL.clone();
        }
    }

    /** 返回某场景的点击反馈台词池（副本）；点击反馈与默认场景台词分开。 */
    public static String[] tapLines(Scene scene) {
        return (scene == Scene.STATS ? STATS_TAP : HOME_TAP).clone();
    }

    public static String defaultLine(Scene scene, Mood mood) {
        return lines(scene, mood)[0];
    }

    /**
     * 根据当前页面和账目状态选“心情”：
     * 空账优先 → 预算超限 → 有结余 → 日常。只用于选台词，不参与预算计算。
     */
    public static Mood moodFor(Scene scene, long balance, long spent, long income, long budget) {
        if (spent == 0L && income == 0L) return Mood.EMPTY;
        if (budget > 0L && balance < -budget) return Mood.OVER_BUDGET;
        if (balance > 0L) return Mood.POSITIVE;
        return Mood.NORMAL;
    }

    /**
     * 页面重新渲染时对齐场景/心情：
     * 同场景同心情保留当前台词与点击进度；换了场景或心情则回到该组默认台词，
     * 但 lastTapAt 保留，因此跨页面仍受同一个点击冷却约束。
     */
    public static State select(Scene scene, Mood mood, State state) {
        Scene s = scene == null ? Scene.HOME : scene;
        Mood m = mood == null ? Mood.NORMAL : mood;
        if (state != null && state.scene == s && state.mood == m) return state;
        long last = state == null ? 0L : state.lastTapAt;
        return new State(s, m, -1, last, lines(s, m)[0]);
    }

    public static State initial(Scene scene, Mood mood) {
        return select(scene, mood, null);
    }

    /** 距下一次可点击还剩多少毫秒；0 表示可以点。 */
    public static long cooldownRemaining(long lastTapAt, long nowMs, long cooldownMs) {
        long cd = Math.max(0L, cooldownMs);
        if (lastTapAt <= 0L) return 0L;
        long until = lastTapAt + cd;
        return nowMs >= until ? 0L : until - nowMs;
    }

    /**
     * 点击角色：开关关闭 → 无变化；冷却中 → 无变化并返回剩余冷却；
     * 可点 → 按当前场景的点击台词池循环下一句，并记录时间。
     */
    public static Tap onTap(Scene scene, Mood mood, State state, long nowMs,
                            boolean tapEnabled, long cooldownMs) {
        State current = select(scene, mood, state);
        if (!tapEnabled) {
            return new Tap(current, false, 0L, Reason.DISABLED);
        }
        long remaining = cooldownRemaining(current.lastTapAt, nowMs, cooldownMs);
        if (remaining > 0L) {
            return new Tap(current, false, remaining, Reason.COOLDOWN);
        }
        String[] pool = tapLines(current.scene);
        int next = (current.tapIndex + 1) % pool.length;
        State changed = new State(current.scene, current.mood, next, nowMs, pool[next]);
        return new Tap(changed, true, 0L, Reason.LINE);
    }

    /** 将任意存储值归一成 3/6/12 秒之一；非法值回落默认 6 秒。 */
    public static long normalizeCooldown(long ms) {
        for (long option : COOLDOWN_OPTIONS) {
            if (option == ms) return option;
        }
        return DEFAULT_COOLDOWN_MS;
    }

    public static long[] cooldownOptions() {
        return COOLDOWN_OPTIONS.clone();
    }

    public static String[] cooldownLabels() {
        return COOLDOWN_LABELS.clone();
    }

    public static int cooldownIndex(long ms) {
        long v = normalizeCooldown(ms);
        for (int i = 0; i < COOLDOWN_OPTIONS.length; i++) {
            if (COOLDOWN_OPTIONS[i] == v) return i;
        }
        return 1;
    }

    public static String cooldownLabel(long ms) {
        return COOLDOWN_LABELS[cooldownIndex(ms)];
    }

    public static String sceneLabel(Scene scene) {
        return scene == Scene.STATS ? "统计（坐姿）" : "首页（捧碗）";
    }

    public static String moodLabel(Mood mood) {
        if (mood == null) return "日常";
        switch (mood) {
            case EMPTY: return "空账";
            case POSITIVE: return "有结余";
            case OVER_BUDGET: return "预算紧";
            default: return "日常";
        }
    }

    /** 预览稿说明：没有定稿的台词只作预览，接入时可整体替换文案。 */
    public static String previewNotice() {
        return COPY_STATUS + "；首页沿用捧碗立绘，统计沿用坐姿整图；只报数，不评价消费。";
    }

    /** 不可变状态：当前场景/心情、点击台词进度、上次点击时间、当前展示的台词。 */
    public static final class State {
        public final Scene scene;
        public final Mood mood;
        public final int tapIndex;
        public final long lastTapAt;
        public final String line;

        private State(Scene scene, Mood mood, int tapIndex, long lastTapAt, String line) {
            this.scene = scene;
            this.mood = mood;
            this.tapIndex = tapIndex;
            this.lastTapAt = lastTapAt;
            this.line = line;
        }
    }

    /** 点击结果；changed=false 时 state 不变，remainingMs 说明还要等多久。 */
    public static final class Tap {
        public final State state;
        public final boolean changed;
        public final long remainingMs;
        public final Reason reason;

        private Tap(State state, boolean changed, long remainingMs, Reason reason) {
            this.state = state;
            this.changed = changed;
            this.remainingMs = remainingMs;
            this.reason = reason;
        }

        public String line() {
            return state.line;
        }
    }
}
