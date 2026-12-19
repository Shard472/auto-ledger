package com.dsh.autoledger;
import java.util.*;
public class NightStoryTest {
    static int n;
    static void expect(boolean ok){ if(!ok)throw new AssertionError(n); n++; }
    public static void main(String[] args){
        NightStory g=new NightStory();
        for(int k=1;k<=4;k++)expect(!g.knock(100*k));
        expect(!g.knock(2000)); expect(g.remaining()==4);
        for(int k=1;k<=4;k++)expect(g.knock(2000+200*k)==(k==4));
        expect(NightStory.END.length==3 && NightStory.TITLES.length==3);
        int mask=0;
        for(int route=0;route<3;route++){
            mask=NightStory.mask(mask,route);
            expect(Integer.bitCount(mask)==route+1);
            expect(mask==NightStory.mask(mask,route));
            Set<String> names=new HashSet<String>();
            for(String[] line:NightStory.END[route]){
                names.add(NightStory.NAMES[Integer.parseInt(line[0])]);
                expect(line[1].length()>0 && line[1].length()<56);
            }
            expect(names.size()==2);
        }
        expect(mask==7);
        System.out.println("PASS="+n+" FAIL=0");
    }
}
