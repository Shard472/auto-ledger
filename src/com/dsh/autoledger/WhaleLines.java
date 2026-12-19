package com.dsh.autoledger;

import java.util.Random;

final class WhaleLines {
    static final int TAP=0, DOUBLE=1, GUARD=2, POUT=3, HOLD=4, PET=5, SLIDE=6, STATS=7, EARLY=8, DAY=9, NIGHT=10, RARE=11;
    static final String[][] GROUPS={
        {"单击","嗯？叫我呀？","我在，碗也在。","有人敲了敲海面。","噗噜，收到。","要翻哪一页？","我刚把米饭拢成一座山。","今天也来查岗啦？","这里有一条值班鲸。","筷子放好了，你说。","听到了，两只耳朵都听到了。"},
        {"双击","咚咚，谁在敲碗？","两声，暗号对上了。","左边一下，右边一下。","这是要打拍子吗？","回你两个泡泡。","再敲就能开饭了。","碗沿弹出了一个高音。","两下我也只算一声招呼。","你也听见回声啦？","第二下有点痒。"},
        {"护碗","等一下，饭要洒了！","先让我端稳。","米饭正在紧急避险。","这碗有点烫！","差点把饭扣到头上。","慢点，我只有两只手。","给碗系个安全带吧。","我先护住这一口。","刚才有一粒米起飞了。","浪有点大，抓紧碗！"},
        {"鼓脸","再戳就要变河豚了。","我鼓的是脸，没生气。","鲸鱼也有脾气的。","暂停一下，数米数乱了。","我宣布，碗归我保管。","呆毛都被你戳弯了。","我要潜水三秒钟。","哼，给你看我的圆脸。","不许拿我练手速。","碗底都快被敲通了。"},
        {"长按","再靠一小会儿。","让我眯一下眼。","风小了，好舒服。","这里刚好可以打个盹。","今天的海面很安静。","嘘，我在听潮声。","先把肩膀放松吧。","就这样，停一停。","我数到三就睁眼。","小憩一下，饭还热着。"},
        {"摸头","呆毛要往这边梳。","好啦，刘海整齐了。","头顶有一阵小小的风。","发带没歪吧？","轻一点，会痒。","唔，今天是顺毛鲸。","蓝蝴蝶结系好啦。","别把米粒梳进头发里。","这根呆毛有自己的想法。","你找到我的开关了。"},
        {"滑动","借过，一条鲸游过去。","转弯请扶好饭碗。","尾巴跟上来了吗？","顺着水流出发。","漂远了，游回来。","这边也有海风。","刚才是个漂亮的急转弯。","我差点游出账本。","浪头过去啦。","靠岸，停稳。"},
        {"统计","我坐在这里看数字排队。","这一页归我值班。","把时间拉长看看？","我在给小数点点名。","换个周期，换个角度。","我坐稳了，你翻吧。","这里看得见整片海。","两只脚够不到地。","坐在边上，给图表让位。","我在等下一页。"},
        {"清晨","早，海面亮起来了。","早饭的热气飘过来啦。","第一缕光照到碗里了。","早班鲸到岗。","我刚给呆毛浇了水。","今天从哪一页开始？","天亮了，伸个懒腰。","早安，睡醒了吗？","先喝口水吧。","太阳比我起得早。"},
        {"白天","午后的浪花有点懒。","阳光把碗沿照亮了。","忙里偷闲，冒个泡。","我在等一阵凉风。","窗外的云像一碗饭。","今天的海水很蓝。","摸鱼时间到，鱼是我。","刚才数过一小片云。","给眼睛放半分钟假吧。","这一页晒得暖洋洋的。"},
        {"夜间","夜班鲸来接班了。","今晚的月亮像碗沿。","给今天夹个书签吧。","灯还亮着，我也在。","晚一点的海风很轻。","今天辛苦啦。","我把泡泡吹小声一点。","困了就把这页合上吧。","星星落进饭碗里了。","打个哈欠，收工吗？"},
        {"彩蛋","本次互动消耗了 0 个 Token。","正在深度思考……中午吃什么。","此处广告位招租，限饭票。","检测到一条鱼正在摸鱼。","我的上下文里全是米。","正在加载……第二碗。","本地运行，靠米饭供能。","鲸鱼不是鱼，记一下。","今日推理结果：碗是圆的。","彩蛋里怎么没有蛋黄？"}
    };
    private final Random random=new Random();
    private final int[] cursor=new int[GROUPS.length];
    WhaleLines(){
        for(int i=0;i<cursor.length;i++) cursor[i]=random.nextInt(GROUPS[i].length-1);
    }
    static int taps(int count){ return count>=5 ? POUT : count>=3 ? GUARD : count==2 ? DOUBLE : TAP; }
    static int time(int hour){ return hour<6 || hour>=19 ? NIGHT : hour<11 ? EARLY : DAY; }
    String next(int gesture,boolean stats,int hour){
        int group=gesture;
        if(gesture==TAP){
            int draw=random.nextInt(20);
            if(draw==0) group=RARE;
            else if(draw<=6) group=time(hour);
            else if(stats) group=STATS;
        }
        String[] row=GROUPS[group];
        return row[1+(cursor[group]++ % (row.length-1))];
    }
    static void preview(StringBuilder sb,boolean stats){
        for(int i=0;i<GROUPS.length;i++){
            if(i==(stats ? TAP : STATS)) continue;
            String[] row=GROUPS[i];
            sb.append("\n【").append(row[0]).append("】\n");
            for(int k=1;k<row.length;k++) sb.append("· ").append(row[k]).append("\n");
        }
    }
}
