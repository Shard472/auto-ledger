import com.dsh.autoledger.OcrParser;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** OCR 截图日期基准、组头、只有时分、跨年与显式日期优先级测试。 */
public class OcrDateTest {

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

    static OcrParser.Line L(String text, int y) {
        return new OcrParser.Line(text, y, y + 36, 60);
    }

    static void addTxn(List<OcrParser.Line> ls, String merchant, String amount, int y) {
        ls.add(L(merchant, y));
        ls.add(L(amount, y));
    }

    public static void main(String[] args) {
        System.out.println("== 截图基准日：今天/昨天/显式日期 ==");
        List<OcrParser.Line> ls = new ArrayList<OcrParser.Line>();
        ls.add(L("2026年4月", 40));
        addTxn(ls, "示例甲店", "-12.34", 100);
        ls.add(L("今天 09:07", 145));
        addTxn(ls, "示例乙店", "-23.45", 200);
        ls.add(L("昨天 20:15", 245));
        addTxn(ls, "示例丙店", "-34.56", 300);
        ls.add(L("2026年4月8日 12:30", 345));
        OcrParser.Bill b = OcrParser.parseBill(ls, time(2026, 4, 10, 15, 0));
        check("账单识别", b.billLike, true);
        check("笔数", b.items.size(), 3);
        check("今天按截图日", b.items.get(0).ts, time(2026, 4, 10, 9, 7));
        check("昨天按截图日", b.items.get(1).ts, time(2026, 4, 9, 20, 15));
        check("显式日期不被覆盖", b.items.get(2).ts, time(2026, 4, 8, 12, 30));
        check("有基准不需要待选", b.needsBaseDate, false);

        OcrParser.Bill noBase = OcrParser.parseBill(ls, 0);
        check("无基准标记", noBase.needsBaseDate, true);
        check("无基准相对日期不猜", noBase.items.get(0).ts, 0L);
        check("无基准时显式日期仍可用", noBase.items.get(2).ts, time(2026, 4, 8, 12, 30));
        check("无基准相对显式 source", noBase.items.get(2).dateSource, "full");

        System.out.println("\n== 日期组头 + 只有时分 + 多日期标题 + 行内显式优先 ==");
        List<OcrParser.Line> groups = new ArrayList<OcrParser.Line>();
        groups.add(L("4月10日", 100));
        addTxn(groups, "示例甲店", "-24.00", 150);
        groups.add(L("09:07", 200));
        addTxn(groups, "示例乙店", "-22.00", 250);
        groups.add(L("10:15", 300));
        groups.add(L("4月9日", 350));
        addTxn(groups, "示例丙店", "-38.00", 400);
        groups.add(L("11:20", 450));
        addTxn(groups, "示例丁店", "-6.00", 500);
        groups.add(L("2026年4月8日 12:00", 550));
        OcrParser.Bill g = OcrParser.parseBill(groups, time(2026, 4, 10, 18, 0));
        check("组头账单识别", g.billLike, true);
        check("组头笔数", g.items.size(), 4);
        check("组头 4/10 第一笔", g.items.get(0).ts, time(2026, 4, 10, 9, 7));
        check("组头 4/10 第二笔", g.items.get(1).ts, time(2026, 4, 10, 10, 15));
        check("组头切换 4/9", g.items.get(2).ts, time(2026, 4, 9, 11, 20));
        check("行内显式 4/8 覆盖组头", g.items.get(3).ts, time(2026, 4, 8, 12, 0));
        check("组头来源", g.items.get(0).dateSource, "group");
        check("显式来源", g.items.get(3).dateSource, "full");

        // 图中完全没有任何年份（也没有截图基准日）：组头月日必须等用户选整图日期。
        List<OcrParser.Line> gNoYear = new ArrayList<OcrParser.Line>();
        for (OcrParser.Line l : groups) if (!l.text.startsWith("2026年")) gNoYear.add(l);
        OcrParser.Bill gNoBase = OcrParser.parseBill(gNoYear, 0);
        check("无基准组头待选", gNoBase.needsBaseDate, true);
        check("无基准组头时间不落库", gNoBase.items.get(0).ts, 0L);

        System.out.println("\n== 跨年：1 月 1 日截图中的 12 月 31 日 ==");
        List<OcrParser.Line> cy = new ArrayList<OcrParser.Line>();
        cy.add(L("12月31日", 100));
        addTxn(cy, "示例跨年甲", "-10.00", 150);
        cy.add(L("09:00", 200));
        cy.add(L("1月1日", 250));
        addTxn(cy, "示例跨年乙", "-20.00", 300);
        cy.add(L("10:00", 350));
        OcrParser.Bill cb = OcrParser.parseBill(cy, time(2026, 1, 1, 12, 0));
        check("跨年账单识别", cb.billLike, true);
        check("12月31日归上一年", cb.items.get(0).ts, time(2025, 12, 31, 9, 0));
        check("1月1日归当年", cb.items.get(1).ts, time(2026, 1, 1, 10, 0));

        System.out.println("\n== 复核矩阵 A：月头 2025年12月 → 12月31日 → 1月1日 ==");
        List<OcrParser.Line> ma = new ArrayList<OcrParser.Line>();
        ma.add(L("2025年12月", 40));
        ma.add(L("12月31日", 90));
        addTxn(ma, "示例甲", "-10.00", 140);
        ma.add(L("09:00", 185));
        ma.add(L("1月1日", 230));
        addTxn(ma, "示例乙", "-20.00", 280);
        ma.add(L("10:00", 325));
        OcrParser.Bill ab = OcrParser.parseBill(ma, time(2026, 1, 1, 12, 0));
        check("矩阵A 12/31", ab.items.get(0).ts, time(2025, 12, 31, 9, 0));
        check("矩阵A 1/1 跨到 2026", ab.items.get(1).ts, time(2026, 1, 1, 10, 0));
        check("矩阵A 有基准不弹", ab.needsBaseDate, false);
        OcrParser.Bill ab20 = OcrParser.parseBill(ma, time(2026, 1, 20, 12, 0));
        check("矩阵A base 1/20 仍跨到 2026", ab20.items.get(1).ts, time(2026, 1, 1, 10, 0));
        OcrParser.Bill ab16 = OcrParser.parseBill(ma, time(2026, 1, 16, 12, 0));
        check("矩阵A base 1/16 仍跨到 2026", ab16.items.get(1).ts, time(2026, 1, 1, 10, 0));
        OcrParser.Bill ab0 = OcrParser.parseBill(ma, 0);
        check("矩阵A 无基准需选日期", ab0.needsBaseDate, true);
        check("矩阵A 有年份标题仍要选", ab0.needsBaseDate, true);

        System.out.println("\n== 复核矩阵 B：显式组头 2025年12月31日 → 1月1日 ==");
        List<OcrParser.Line> mb = new ArrayList<OcrParser.Line>();
        mb.add(L("2025年12月31日", 60));
        addTxn(mb, "示例甲", "-10.00", 110);
        mb.add(L("09:00", 155));
        mb.add(L("1月1日", 200));
        addTxn(mb, "示例乙", "-20.00", 250);
        mb.add(L("10:00", 295));
        OcrParser.Bill bb = OcrParser.parseBill(mb, time(2026, 1, 1, 12, 0));
        check("矩阵B 12/31", bb.items.get(0).ts, time(2025, 12, 31, 9, 0));
        check("矩阵B 1/1 跨到 2026", bb.items.get(1).ts, time(2026, 1, 1, 10, 0));
        OcrParser.Bill bb20 = OcrParser.parseBill(mb, time(2026, 1, 20, 12, 0));
        check("矩阵B base 1/20 仍跨到 2026", bb20.items.get(1).ts, time(2026, 1, 1, 10, 0));
        OcrParser.Bill bb0 = OcrParser.parseBill(mb, 0);
        check("矩阵B 无基准需选日期", bb0.needsBaseDate, true);

        System.out.println("\n== 复核矩阵 C：月头 2026年1月 → 12月31日 → 1月1日 ==");
        List<OcrParser.Line> mc = new ArrayList<OcrParser.Line>();
        mc.add(L("2026年1月", 40));
        mc.add(L("12月31日", 90));
        addTxn(mc, "示例丙", "-30.00", 140);
        mc.add(L("09:00", 185));
        mc.add(L("1月1日", 230));
        addTxn(mc, "示例丁", "-40.00", 280);
        mc.add(L("10:00", 325));
        OcrParser.Bill cc = OcrParser.parseBill(mc, time(2026, 1, 1, 12, 0));
        check("矩阵C 12/31 回上一年", cc.items.get(0).ts, time(2025, 12, 31, 9, 0));
        check("矩阵C 1/1 当年", cc.items.get(1).ts, time(2026, 1, 1, 10, 0));
        OcrParser.Bill cc0 = OcrParser.parseBill(mc, 0);
        check("矩阵C 无基准需选日期", cc0.needsBaseDate, true);

        System.out.println("\n== 老账单跨年 B2：2024年12月31日 → 1月1日 ==");
        List<OcrParser.Line> mb2 = new ArrayList<OcrParser.Line>();
        mb2.add(L("2024年12月31日", 60));
        addTxn(mb2, "示例甲", "-10.00", 110);
        mb2.add(L("09:00", 155));
        mb2.add(L("1月1日", 200));
        addTxn(mb2, "示例乙", "-20.00", 250);
        mb2.add(L("10:00", 295));
        OcrParser.Bill b2 = OcrParser.parseBill(mb2, time(2026, 4, 10, 12, 0));
        check("B2 12/31 保持 2024", b2.items.get(0).ts, time(2024, 12, 31, 9, 0));
        check("B2 1/1 跨到 2025", b2.items.get(1).ts, time(2025, 1, 1, 10, 0));

        System.out.println("\n== 边界 E：1 月 1 日基准下的 1/1、1/2 ==");
        List<OcrParser.Line> me = new ArrayList<OcrParser.Line>();
        me.add(L("1月1日", 40));
        addTxn(me, "示例戊", "-5.00", 90);
        me.add(L("09:00", 135));
        me.add(L("1月2日", 180));
        addTxn(me, "示例己", "-6.00", 230);
        me.add(L("10:00", 275));
        OcrParser.Bill eb = OcrParser.parseBill(me, time(2026, 1, 1, 12, 0));
        check("边界E 1/1", eb.items.get(0).ts, time(2026, 1, 1, 9, 0));
        check("边界E 1/2 允许多 1 天", eb.items.get(1).ts, time(2026, 1, 2, 10, 0));

        System.out.println("\n== 顶部状态栏孤立时间 + 全显式日期 + base=0 ==");
        List<OcrParser.Line> top = new ArrayList<OcrParser.Line>();
        top.add(L("11:00", 0));
        top.add(L("2026年4月", 40));
        addTxn(top, "示例庚", "-10.00", 100);
        top.add(L("2026年4月8日 12:00", 145));
        addTxn(top, "示例辛", "-20.00", 200);
        top.add(L("2026年4月9日 12:00", 245));
        OcrParser.Bill tb = OcrParser.parseBill(top, 0);
        check("顶部时间不误触发待选", tb.needsBaseDate, false);
        check("全显式日期保留1", tb.items.get(0).ts, time(2026, 4, 8, 12, 0));
        check("全显式日期保留2", tb.items.get(1).ts, time(2026, 4, 9, 12, 0));

        System.out.println("\n== 只有时分、无组头时按基准日 ==");
        List<OcrParser.Line> only = new ArrayList<OcrParser.Line>();
        addTxn(only, "示例时分甲", "-1.00", 100);
        only.add(L("09:00", 145));
        addTxn(only, "示例时分乙", "-2.00", 200);
        only.add(L("10:00", 245));
        OcrParser.Bill ob = OcrParser.parseBill(only, time(2026, 4, 10, 12, 0));
        check("只有时分也能成账单", ob.billLike, true);
        check("只有时分按基准日1", ob.items.get(0).ts, time(2026, 4, 10, 9, 0));
        check("只有时分按基准日2", ob.items.get(1).ts, time(2026, 4, 10, 10, 0));
        check("只有时分来源 base", ob.items.get(0).dateSource, "base");

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
