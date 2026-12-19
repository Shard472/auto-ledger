package com.dsh.autoledger;

import java.util.Calendar;
import java.util.TimeZone;

public final class TrendSeriesTest {
    private static int passed;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("case " + (passed + 1));
        passed++;
    }
    private static long day(int y,int m,int d) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(y,m-1,d);
        return c.getTimeInMillis();
    }
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        long start=day(2024,2,1), end=day(2024,3,1);
        TrendSeries leap = new TrendSeries(start,0);
        leap.addSorted(start-1,99999);
        leap.addSorted(start,250);
        leap.addSorted(start+1,150);
        leap.addSorted(end-1,700);
        leap.addSorted(end,88888);
        check(leap.values.size()==29);
        check(leap.values.get(0)==400L);
        check(leap.values.get(28)==700L && leap.max==700);
        check(leap.labels.get(28).equals("29"));
        check(new TrendSeries(day(2025,2,1),0).values.size()==28);
        TrendSeries year = new TrendSeries(day(2026,1,1),2);
        year.addSorted(day(2026,12,31),67);
        check(year.values.size()==12 && year.values.get(11)==67L);
        check(TrendSeries.weekBoundary(day(2026,1,4),0)==day(2025,12,29));
        check(TrendSeries.weekBoundary(day(2026,1,5),0)==day(2026,1,5));
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
        long a=TrendSeries.weekBoundary(day(2025,3,9),0);
        long b=TrendSeries.weekBoundary(day(2025,3,9),1);
        check(b-a==167L*3600000);
        TrendSeries week=new TrendSeries(a,1);
        week.addSorted(b-1,46);
        week.addSorted(b,88);
        check(week.values.get(6)==46 && week.labels.get(6).equals("日"));
        check(TrendSeries.weekBoundary(day(2025,11,2),1)-TrendSeries.weekBoundary(day(2025,11,2),0)==169L*3600000);
        System.out.println("TrendSeriesTest PASS="+passed+" FAIL=0");
    }
}
