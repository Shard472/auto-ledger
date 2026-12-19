package com.dsh.autoledger;
import java.util.*;
public final class LanLinesTest {
    static int checks;
    static void check(boolean value){if(!value)throw new AssertionError(checks);checks++;}
    public static void main(String[] args){
        Set<String> seen=new HashSet<String>();
        LanLines lines=new LanLines();
        for(int i=0;i<8;i++)check(LanLines.unlocked(i)==(i==7));
        for(int i=0;i<18;i++){
            for(int n=0;n<10;n++){
                String line=lines.pick(i);
                check(seen.add(line)&&!line.isEmpty() && line.length()<=32);
            }
        }
        check(seen.size()==180);
        check(LanLines.scene(false,0,0,100)==16);
        check(LanLines.scene(false,300,200,1000)==17);
        check(LanLines.scene(false,500,1100,1000)==13);
        check(LanLines.scene(false,500,1300,1000)==15);
        check(LanLines.scene(false,0,1100,1000)==15);
        check(LanLines.scene(true,0,0,0)==7);
        check(LanLines.puff(.76f,.42f));check(!LanLines.puff(.41f,.45f));
        for(int n=0;n<100;n++) check(!Arrays.asList(LanLines.ROWS[14]).contains(lines.next(0,false,n%24)));
        System.out.println("PASS="+checks+" FAIL=0");
    }
}
