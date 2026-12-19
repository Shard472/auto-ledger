package com.dsh.autoledger;
import java.util.HashSet;
public class WhaleLinesTest {
    static int count;
    static void check(boolean b){ if(!b) throw new AssertionError(); count++; }
    public static void main(String[] args){
        HashSet<String> all=new HashSet<String>();
        for(String[] row:WhaleLines.GROUPS) for(int i=1;i<row.length;i++)
            check(!row[i].isEmpty() && row[i].length()<=22 && all.add(row[i]));
        check(all.size()==120);
        int[] actions={0,1,2,2,3};
        for(int n=1;n<=5;n++) check(WhaleLines.taps(n)==actions[n-1]);
        for(int h=0;h<24;h++) check(WhaleLines.time(h)==(h>=6 && h<=10 ? 8 : h>=11 && h<=18 ? 9 : 10));
        WhaleLines lines=new WhaleLines();
        for(int g=1;g<=6;g++){
            HashSet<String> used=new HashSet<String>();
            for(int n=0;n<10;n++) check(used.add(lines.next(g,false,15)));
        }
        System.out.println("PASS="+count+" FAIL=0");
    }
}
