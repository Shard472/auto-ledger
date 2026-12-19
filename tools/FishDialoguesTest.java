import com.dsh.autoledger.FishDialogues;
import com.dsh.autoledger.FishDialogues.Mood;
import com.dsh.autoledger.FishDialogues.Reason;
import com.dsh.autoledger.FishDialogues.Scene;

import java.util.HashSet;
import java.util.Set;

/**
 * FishDialogues 纯 Java 单测（无 Android / 无网络）。
 * 覆盖：预览标记、首页/统计台词分组、无指责语气、空账/结余/预算紧/日常场景选择、
 * 首页/统计切换、点击反馈、冷却边界、冷却开关、跨场景冷却、默认台词与点击池循环。
 */
public class FishDialoguesTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL  " + name);
        }
    }

    private static void eq(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (!ok) {
            System.out.println("FAIL  " + name + " :: expected=" + expected + " actual=" + actual);
            fail++;
        } else {
            pass++;
        }
    }

    private static final Scene[] SCENES = {Scene.HOME, Scene.STATS};
    private static final Mood[] MOODS = {Mood.EMPTY, Mood.NORMAL, Mood.POSITIVE, Mood.OVER_BUDGET};

    private static final String[] BANNED = {
            "乱花", "省着", "超支", "浪费", "败家", "不该", "又买", "嘴馋", "克制", "忍住", "少花", "抠门", "败"
    };

    private static void checkNoBlame(String label, String[] lines) {
        for (String line : lines) {
            for (String bad : BANNED) {
                check(label + " 不出现指责词「" + bad + "」: " + line, line.indexOf(bad) < 0);
            }
        }
    }

    public static void main(String[] args) {
        testPreviewAndLabels();
        testPoolsAndTone();
        testMoodSelection();
        testSelectAndDefaults();
        testTapFeedbackAndCycle();
        testCooldownBoundaries();
        testDisabledAndCrossScene();
        testCooldownSettings();
        testDefensiveCopies();

        System.out.println();
        System.out.println("FishDialoguesTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    private static void testPreviewAndLabels() {
        check("预览稿标记存在", FishDialogues.PREVIEW && FishDialogues.COPY_STATUS.contains("预览"));
        check("预览说明标注未定稿/不评价", FishDialogues.previewNotice().contains("未定稿")
                && FishDialogues.previewNotice().contains("不评价"));
        check("首页场景标签为捧碗", FishDialogues.sceneLabel(Scene.HOME).contains("捧碗"));
        check("统计场景标签为坐姿", FishDialogues.sceneLabel(Scene.STATS).contains("坐姿"));
        eq("空账心情标签", FishDialogues.moodLabel(Mood.EMPTY), "空账");
        eq("有结余心情标签", FishDialogues.moodLabel(Mood.POSITIVE), "有结余");
        eq("预算紧心情标签", FishDialogues.moodLabel(Mood.OVER_BUDGET), "预算紧");
        eq("日常心情标签", FishDialogues.moodLabel(Mood.NORMAL), "日常");
        eq("null 心情回落日常", FishDialogues.moodLabel(null), "日常");
    }

    private static void testPoolsAndTone() {
        for (Scene s : SCENES) {
            String[] taps = FishDialogues.tapLines(s);
            check(s + " 点击台词至少 2 句", taps.length >= 2);
            checkNoBlame(s + " 点击台词", taps);
            Set<String> unique = new HashSet<String>();
            for (String t : taps) {
                check(s + " 点击台词非空", t != null && t.trim().length() > 0);
                check(s + " 点击台词无换行", t.indexOf('\n') < 0 && t.indexOf('\r') < 0);
                check(s + " 点击台词长度适中: " + t, t.length() <= 32);
                unique.add(t);
            }
            eq(s + " 点击台词不重复", unique.size(), taps.length);

            for (Mood m : MOODS) {
                String[] lines = FishDialogues.lines(s, m);
                check(s + "/" + m + " 至少 2 句", lines.length >= 2);
                checkNoBlame(s + "/" + m, lines);
                Set<String> seen = new HashSet<String>();
                for (String line : lines) {
                    check(s + "/" + m + " 台词非空", line != null && line.trim().length() > 0);
                    check(s + "/" + m + " 台词无换行", line.indexOf('\n') < 0 && line.indexOf('\r') < 0);
                    check(s + "/" + m + " 台词长度适中: " + line, line.length() <= 32);
                    seen.add(line);
                }
                eq(s + "/" + m + " 默认台词不重复", seen.size(), lines.length);
                eq(s + "/" + m + " 默认台词为池首", FishDialogues.defaultLine(s, m), lines[0]);
            }
        }

        // 首页与统计各自成组，避免“坐姿说捧碗”或反之的生硬串台。
        Set<String> all = new HashSet<String>();
        for (Mood m : MOODS) {
            for (String line : FishDialogues.lines(Scene.HOME, m)) {
                check("首页台词不跨入统计: " + line, !all.contains("S:" + line));
                all.add("H:" + line);
            }
            for (String line : FishDialogues.lines(Scene.STATS, m)) {
                check("统计台词不跨入首页: " + line, !all.contains("H:" + line));
                all.add("S:" + line);
            }
        }
        for (String t : FishDialogues.tapLines(Scene.HOME)) {
            for (String u : FishDialogues.tapLines(Scene.STATS)) {
                check("首页/统计点击台词不重复", !t.equals(u));
            }
        }
    }

    private static void testMoodSelection() {
        for (Scene s : SCENES) {
            eq(s + " 空账：无收支", FishDialogues.moodFor(s, 0, 0, 0, 100000), Mood.EMPTY);
            eq(s + " 空账：预算也为 0", FishDialogues.moodFor(s, 0, 0, 0, 0), Mood.EMPTY);
            eq(s + " 预算刚好用完不超限", FishDialogues.moodFor(s, -100000, 100000, 0, 100000), Mood.NORMAL);
            eq(s + " 预算超 1 分", FishDialogues.moodFor(s, -100001, 100001, 0, 100000), Mood.OVER_BUDGET);
            eq(s + " 有结余", FishDialogues.moodFor(s, 60000, 120000, 180000, 100000), Mood.POSITIVE);
            eq(s + " 结余为 0 是日常", FishDialogues.moodFor(s, 0, 120000, 120000, 100000), Mood.NORMAL);
            eq(s + " 未设预算时负结余不判超限", FishDialogues.moodFor(s, -50000, 50000, 0, 0), Mood.NORMAL);
            eq(s + " 只有收入也算有结余", FishDialogues.moodFor(s, 10000, 0, 10000, 0), Mood.POSITIVE);
        }
    }

    private static void testSelectAndDefaults() {
        for (Scene s : SCENES) {
            for (Mood m : MOODS) {
                FishDialogues.State st = FishDialogues.initial(s, m);
                eq(s + "/" + m + " 初态场景", st.scene, s);
                eq(s + "/" + m + " 初态心情", st.mood, m);
                eq(s + "/" + m + " 初态台词", st.line, FishDialogues.defaultLine(s, m));
                eq(s + "/" + m + " 初态未点击", st.tapIndex, -1);
                eq(s + "/" + m + " 初态无点击时间", st.lastTapAt, 0L);
            }
        }

        FishDialogues.State st = FishDialogues.initial(Scene.HOME, Mood.NORMAL);
        FishDialogues.Tap tap = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, st, 1000L, true, 6000L);
        check("首次点击生效", tap.changed);
        eq("点击后保留场景", tap.state.scene, Scene.HOME);
        eq("点击后保留心情", tap.state.mood, Mood.NORMAL);
        eq("首次点击取点击池第 1 句", tap.state.line, FishDialogues.tapLines(Scene.HOME)[0]);
        eq("点击后进度为 0", tap.state.tapIndex, 0);
        eq("点击后记录时间", tap.state.lastTapAt, 1000L);

        FishDialogues.State same = FishDialogues.select(Scene.HOME, Mood.NORMAL, tap.state);
        check("同场景同心情保留当前点击台词", same == tap.state);
        eq("同场景同心情不重置台词", same.line, tap.state.line);

        FishDialogues.State switched = FishDialogues.select(Scene.STATS, Mood.NORMAL, tap.state);
        eq("切换场景换默认台词", switched.line, FishDialogues.defaultLine(Scene.STATS, Mood.NORMAL));
        eq("切换场景重置点击进度", switched.tapIndex, -1);
        eq("切换场景保留冷却时间", switched.lastTapAt, 1000L);

        FishDialogues.State moodChanged = FishDialogues.select(Scene.HOME, Mood.EMPTY, tap.state);
        eq("切换心情换默认台词", moodChanged.line, FishDialogues.defaultLine(Scene.HOME, Mood.EMPTY));
        eq("切换心情重置点击进度", moodChanged.tapIndex, -1);
        eq("切换心情保留冷却时间", moodChanged.lastTapAt, 1000L);

        FishDialogues.State fromNull = FishDialogues.select(Scene.STATS, Mood.POSITIVE, null);
        eq("null 状态补默认台词", fromNull.line, FishDialogues.defaultLine(Scene.STATS, Mood.POSITIVE));
        FishDialogues.State nullMood = FishDialogues.select(null, null, null);
        eq("null 场景/心情回落首页/日常", nullMood.line, FishDialogues.defaultLine(Scene.HOME, Mood.NORMAL));
    }

    private static void testTapFeedbackAndCycle() {
        String[] pool = FishDialogues.tapLines(Scene.HOME);
        FishDialogues.State st = FishDialogues.initial(Scene.HOME, Mood.NORMAL);
        long t = 1000L;
        String previous = st.line;
        for (int i = 0; i < pool.length * 2; i++) {
            FishDialogues.Tap tap = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, st, t, true, 6000L);
            check("循环点击 " + i + " 生效", tap.changed);
            eq("循环点击 " + i + " 原因", tap.reason, Reason.LINE);
            eq("循环点击 " + i + " 剩余冷却", tap.remainingMs, 0L);
            eq("循环点击 " + i + " 取下一句", tap.state.line, pool[i % pool.length]);
            check("循环点击 " + i + " 与上一句不同", !tap.state.line.equals(previous));
            previous = tap.state.line;
            st = tap.state;
            t += 6000L;
        }

        FishDialogues.State stats = FishDialogues.initial(Scene.STATS, Mood.POSITIVE);
        FishDialogues.Tap first = FishDialogues.onTap(Scene.STATS, Mood.POSITIVE, stats, 1000L, true, 6000L);
        eq("统计点击使用坐姿点击池", first.state.line, FishDialogues.tapLines(Scene.STATS)[0]);
        eq("统计点击保留有结余心情", first.state.mood, Mood.POSITIVE);
    }

    private static void testCooldownBoundaries() {
        FishDialogues.State st = FishDialogues.initial(Scene.HOME, Mood.NORMAL);
        FishDialogues.Tap first = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, st, 1000L, true, 6000L);
        check("冷却测试首次点击成功", first.changed);
        eq("冷却测试首次剩余", first.remainingMs, 0L);

        FishDialogues.Tap blocked = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, first.state, 2000L, true, 6000L);
        check("冷却中不换台词", !blocked.changed);
        eq("冷却中原因", blocked.reason, Reason.COOLDOWN);
        eq("冷却中剩余 5 秒", blocked.remainingMs, 5000L);
        eq("冷却中状态不变", blocked.state, first.state);
        eq("冷却中台词不变", blocked.line(), first.line());

        FishDialogues.Tap nearly = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, first.state, 6999L, true, 6000L);
        check("差 1ms 仍冷却", !nearly.changed);
        eq("差 1ms 剩余 1ms", nearly.remainingMs, 1L);

        FishDialogues.Tap boundary = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, first.state, 7000L, true, 6000L);
        check("冷却边界可点", boundary.changed);
        eq("冷却边界取第 2 句", boundary.state.line, FishDialogues.tapLines(Scene.HOME)[1]);
        eq("冷却边界记录新时间", boundary.state.lastTapAt, 7000L);

        FishDialogues.Tap zero = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, boundary.state, 7000L, true, 0L);
        check("0 冷却允许立即再点", zero.changed);
        eq("0 冷却换下一句", zero.state.line, FishDialogues.tapLines(Scene.HOME)[2]);

        eq("无点击时间无冷却", FishDialogues.cooldownRemaining(0L, 12345L, 6000L), 0L);
        eq("冷却剩余不出现负数", FishDialogues.cooldownRemaining(1000L, 999999L, 6000L), 0L);
    }

    private static void testDisabledAndCrossScene() {
        FishDialogues.State st = FishDialogues.initial(Scene.HOME, Mood.NORMAL);
        FishDialogues.Tap disabled = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, st, 1000L, false, 6000L);
        check("关闭点击开关不换台词", !disabled.changed);
        eq("关闭原因", disabled.reason, Reason.DISABLED);
        eq("关闭剩余冷却为 0", disabled.remainingMs, 0L);
        eq("关闭状态不变", disabled.state, st);
        eq("关闭台词不变", disabled.line(), st.line);

        FishDialogues.Tap tapped = FishDialogues.onTap(Scene.HOME, Mood.NORMAL, st, 1000L, true, 6000L);
        check("跨场景前先点一次", tapped.changed);
        FishDialogues.State stats = FishDialogues.select(Scene.STATS, Mood.NORMAL, tapped.state);
        eq("跨场景重置为统计默认台词", stats.line, FishDialogues.defaultLine(Scene.STATS, Mood.NORMAL));

        FishDialogues.Tap across = FishDialogues.onTap(Scene.STATS, Mood.NORMAL, stats, 1200L, true, 6000L);
        check("跨场景仍共享冷却", !across.changed);
        eq("跨场景冷却原因", across.reason, Reason.COOLDOWN);
        eq("跨场景剩余 5800ms", across.remainingMs, 5800L);
        eq("跨场景被阻后台词不变", across.line(), stats.line);

        FishDialogues.Tap after = FishDialogues.onTap(Scene.STATS, Mood.NORMAL, stats, 7000L, true, 6000L);
        check("跨场景冷却后可点", after.changed);
        eq("跨场景后使用统计点击池", after.state.line, FishDialogues.tapLines(Scene.STATS)[0]);

        FishDialogues.State empty = FishDialogues.select(Scene.HOME, Mood.EMPTY, after.state);
        FishDialogues.Tap moodBlocked = FishDialogues.onTap(Scene.HOME, Mood.EMPTY, empty, 7500L, true, 6000L);
        check("换心情后仍共享冷却", !moodBlocked.changed);
        eq("换心情后冷却剩余 5500ms", moodBlocked.remainingMs, 5500L);
        eq("换心情后展示空账默认台词", moodBlocked.line(), FishDialogues.defaultLine(Scene.HOME, Mood.EMPTY));
    }

    private static void testCooldownSettings() {
        eq("默认冷却 6 秒", FishDialogues.DEFAULT_COOLDOWN_MS, 6000L);
        check("默认开启点击", FishDialogues.DEFAULT_TAP_ENABLED);
        eq("冷却选项数", FishDialogues.cooldownOptions().length, 3);
        eq("冷却标签数", FishDialogues.cooldownLabels().length, 3);
        eq("3 秒归一", FishDialogues.normalizeCooldown(3000L), 3000L);
        eq("6 秒归一", FishDialogues.normalizeCooldown(6000L), 6000L);
        eq("12 秒归一", FishDialogues.normalizeCooldown(12000L), 12000L);
        eq("非法值归一默认", FishDialogues.normalizeCooldown(5000L), 6000L);
        eq("0 归一默认", FishDialogues.normalizeCooldown(0L), 6000L);
        eq("负数归一默认", FishDialogues.normalizeCooldown(-1L), 6000L);
        eq("3 秒索引", FishDialogues.cooldownIndex(3000L), 0);
        eq("6 秒索引", FishDialogues.cooldownIndex(6000L), 1);
        eq("12 秒索引", FishDialogues.cooldownIndex(12000L), 2);
        eq("非法值索引回落默认", FishDialogues.cooldownIndex(7777L), 1);
        eq("3 秒标签", FishDialogues.cooldownLabel(3000L), "3 秒");
        eq("6 秒标签", FishDialogues.cooldownLabel(6000L), "6 秒");
        eq("12 秒标签", FishDialogues.cooldownLabel(12000L), "12 秒");
        eq("非法值标签回落默认", FishDialogues.cooldownLabel(7777L), "6 秒");
        eq("tab 键 1", FishDialogues.K_TAP_ENABLED, "fish_tap_enabled");
        eq("tab 键 2", FishDialogues.K_COOLDOWN_MS, "fish_cooldown_ms");
    }

    private static void testDefensiveCopies() {
        String[] home = FishDialogues.lines(Scene.HOME, Mood.NORMAL);
        String first = home[0];
        home[0] = "被外部改掉";
        eq("lines 返回副本", FishDialogues.lines(Scene.HOME, Mood.NORMAL)[0], first);

        String[] taps = FishDialogues.tapLines(Scene.HOME);
        String tapFirst = taps[0];
        taps[0] = "被外部改掉";
        eq("tapLines 返回副本", FishDialogues.tapLines(Scene.HOME)[0], tapFirst);

        long[] options = FishDialogues.cooldownOptions();
        options[0] = 1L;
        eq("cooldownOptions 返回副本", FishDialogues.cooldownOptions()[0], 3000L);

        String[] labels = FishDialogues.cooldownLabels();
        labels[0] = "被外部改掉";
        eq("cooldownLabels 返回副本", FishDialogues.cooldownLabels()[0], "3 秒");
    }
}
