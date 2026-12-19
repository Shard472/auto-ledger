package com.dsh.autoledger;

/** Fiction only. No transaction objects, account identifiers or network access. */
final class NightStory {
    static final int KNOCKS=5;
    static final long GAP=1500;
    private long last;
    private int taps;
    boolean knock(long now){
        if(now<last || now-last>GAP) taps=0;
        last=now;
        return ++taps>=KNOCKS;
    }
    int remaining(){return KNOCKS-taps;}

    static final String[] NAMES={"岚","ds鲸鱼娘"};
    static final String[] CHOICES={"查一查那两张小票","看看她藏在身后的碗"};
    static final String[] TITLES={"一碗两报","深夜续饭","云朵的证词"};
    // 0 Lan, 1 whale. The third route is discovered by touching Puff's portrait.
    static final String[][] OPEN={
        {"0","嘘。北境图书馆闭馆了。你也是来接夜班的？"},
        {"1","来得正好！我就吃了一碗饭，账本上怎么有两碗？"},
        {"0","先把碗放下。你说的「一碗」，是量词，还是餐具？"},
        {"1","……我申请换一位测试员。"}
    };
    static final String[][][] END={
        {{"0","一张是收银台的小票，一张是你自己抄的。连米粒粘的位置都一样。"},
         {"1","那我是不是还剩一碗饭的预算？"},
         {"0","你算得倒快。怎么不问问我值夜班的工钱？"},
         {"1","早就记好啦。白龙一位，夜宵一份。筷子在你左手边。"}},
        {{"1","你看，真的只有一个碗。"},
         {"0","嗯。那碗底这行小字是什么？"},
         {"1","「凭此碗免费续饭一次」。"},
         {"0","所以第二碗不用付钱。等等，你怎么又去排队了？"},
         {"1","我去给你拿个碗。你刚才看了我的饭三次。"}},
        {{"0","泡芙，别躲在书里。你刚才在收银台上面飘着，看见什么了？"},
         {"1","它怎么吐出来一张……租金收据？"},
         {"0","「广告位招租，限饭票」。原来你把我的书签租出去了。"},
         {"1","租客就是泡芙。它说云上那一面，采光好。"},
         {"0","好吧。下次替我在背面写上「白龙招夜班搭档，包饭」。"}}
    };
    static int mask(int previous,int route){return (previous | (1<<route)) & 7;}
}
