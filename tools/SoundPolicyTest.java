package com.dsh.autoledger;
public class SoundPolicyTest {
    public static void main(String[] args){
        for(int mask=0;mask<64;mask++){
            boolean enabled=(mask&1)>0, volume=(mask&2)>0, dnd=(mask&4)>0;
            boolean follow=(mask&8)>0, normal=(mask&16)>0, media=(mask&32)>0;
            String cause=SoundPolicy.blocked(enabled,volume?50:0,dnd,follow,normal,media?5:0);
            boolean audible=enabled && volume && !dnd && (normal || !follow) && media;
            if((cause==null)!=audible) throw new AssertionError(mask);
        }
        System.out.println("PASS=64 FAIL=0");
    }
}
