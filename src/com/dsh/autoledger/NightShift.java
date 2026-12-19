package com.dsh.autoledger;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.Random;

final class NightShift {
    private static final String UNLOCK="night_open", SEEN="night_marks";
    private static final int WHITE=0xfff4f3ff, LILAC=0xffc7c7ff, GOLD=0xffffdc9e;
    private static final int FULL=-1, AUTO=-2;
    private final Activity host;
    private final SharedPreferences prefs;
    private final LedgerSounds sound;
    private Dialog window;
    private LinearLayout panel,actions;
    private TextView hint, speaker, text, step;
    private ImageView lan, whale;
    private int index,route=-1;
    private boolean choice,finished;

    private NightShift(Activity a,LedgerSounds sounds){
        host=a; sound=sounds; prefs=a.getSharedPreferences("app",0);
    }
    static void about(Activity a,String version,LedgerSounds sounds){
        new NightShift(a,sounds).credits(version);
    }
    private int dp(float v){return Math.round(v*host.getResources().getDisplayMetrics().density);}
    private LinearLayout column(){
        LinearLayout l=new LinearLayout(host);l.setOrientation(LinearLayout.VERTICAL);return l;
    }
    private TextView label(String s,int size,int color,boolean bold){
        TextView v=Ui.tv(host,s,size,color,bold);
        v.setSingleLine(false); v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private TextView button(String s,int bg,int fg){
        TextView b=label(s,14,fg,true);
        b.setGravity(Gravity.CENTER);b.setMinHeight(dp(48));
        b.setBackground(Ui.round(host,bg,14));b.setSoundEffectsEnabled(false);
        Ui.pad(b,host,10,8,10,8);b.setFocusable(true);
        return b;
    }
    private void open(int color){
        window=new Dialog(host);
        window.requestWindowFeature(Window.FEATURE_NO_TITLE);
        window.setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        ScrollView scroll=new ScrollView(host);
        panel=column();
        Ui.pad(panel,host,18,16,18,14);
        scroll.addView(panel,new ScrollView.LayoutParams(FULL,AUTO));
        window.setContentView(scroll);
        Window win=window.getWindow();
        win.setBackgroundDrawable(Ui.round(host,color,22));
        window.setCanceledOnTouchOutside(true);
    }
    private void show(){
        window.show();
        int width=host.getResources().getDisplayMetrics().widthPixels;
        window.getWindow().setLayout(Math.min(dp(420),width-dp(28)),AUTO);
    }
    private void credits(String version){
        open(Ui.CARD);
        panel.addView(label("关于小账 · 形象鸣谢",18,Ui.TEXT,true));
        TextView bio=label("小账 "+version+"\n本地记账 · 数据不出手机\n无网络权限 · 数据仅存本机\n\n形象鸣谢：B站up主@这个刀子真甜\n主创：Shard472\n程序开发：一条大肥鱼",14,Ui.TEXT,false);
        bio.setLineSpacing(dp(4),1);Ui.pad(bio,host,0,12,0,0);panel.addView(bio);
        final NightStory lock=new NightStory();
        final TextView credit=label("UI 方案：白龙",14,Ui.TEXT,false);
        credit.setMinHeight(dp(48));credit.setSoundEffectsEnabled(false);credit.setFocusable(true);
        panel.addView(credit,new LinearLayout.LayoutParams(FULL,AUTO));
        panel.addView(label("软件测试：一条防御性肥龙",14,Ui.TEXT,false));
        hint=label("",12,Ui.ACC,false);hint.setMinHeight(dp(32));
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(hint);
        View.OnClickListener key=new View.OnClickListener(){
            public void onClick(View v){
                if(prefs.getBoolean(UNLOCK,false) || lock.knock(SystemClock.uptimeMillis())){
                    prefs.edit().putBoolean(UNLOCK,true).apply();
                    window.dismiss(); theatre();
                }else if(lock.remaining()<=2){
                    hint.setText("门里传来翻书声……再敲 "+lock.remaining()+" 下");
                }
            }
        };
        credit.setOnClickListener(key);
        if(prefs.getBoolean(UNLOCK,false)){
            TextView replay=button("白龙来值夜班  ·  重看  "+marks()+"/3",Ui.SELECTED,Ui.ACC);
            replay.setOnClickListener(key);panel.addView(replay);gap(panel,8);
        }
        TextView ok=button("知道了",Ui.PRIMARY,Ui.ON_PRIMARY);
        ok.setOnClickListener(new View.OnClickListener(){public void onClick(View v){window.dismiss();}});
        panel.addView(ok);show();
    }
    private void gap(LinearLayout parent,int height){parent.addView(new Space(host),FULL,dp(height));}
    private int marks(){return Integer.bitCount(prefs.getInt(SEEN,0)&7);}
    private void theatre(){
        open(0xff141932);
        LinearLayout head=new LinearLayout(host);head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tag=label("北境图书馆    /    夜班剧场",12,GOLD,true);
        tag.setLetterSpacing(.04f);
        head.addView(tag,new LinearLayout.LayoutParams(0,AUTO,1));
        TextView close=button("×",0xff232b4d,WHITE);close.setTextSize(22);
        close.setContentDescription("关闭小剧场");
        close.setOnClickListener(new View.OnClickListener(){public void onClick(View v){window.dismiss();}});
        head.addView(close,dp(48),dp(48));panel.addView(head);
        panel.addView(label("白龙来值夜班",21,WHITE,true));gap(panel,10);
        FrameLayout stage=new FrameLayout(host);
        stage.addView(new Library(host),new FrameLayout.LayoutParams(FULL,FULL));
        LinearLayout cast=new LinearLayout(host);
        cast.setGravity(Gravity.BOTTOM);
        Ui.pad(cast,host,3,14,3,11);
        lan=actor(R.drawable.lan_night,"岚和泡芙",cast);
        whale=actor(R.drawable.character_review,"ds鲸鱼娘",cast);
        stage.addView(cast,new FrameLayout.LayoutParams(FULL,FULL));
        panel.addView(stage,FULL,dp(174));
        gap(panel,10);
        LinearLayout bubble=column();bubble.setBackground(Ui.round(host,0xff232b4d,16));
        Ui.pad(bubble,host,14,12,14,12);
        LinearLayout row=new LinearLayout(host);
        speaker=label("",14,GOLD,true);step=label("",12,LILAC,false);
        row.addView(speaker,new LinearLayout.LayoutParams(0,AUTO,1));row.addView(step);
        bubble.addView(row);gap(bubble,6);
        text=label("",15,WHITE,false);text.setLineSpacing(dp(3),1);
        text.setMinLines(3);text.setGravity(Gravity.TOP);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bubble.addView(text);panel.addView(bubble);gap(panel,10);
        actions=column();panel.addView(actions);
        lan.setSoundEffectsEnabled(false);lan.setFocusable(true);
        lan.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){
                if(choice) branch(2);
                else {emphasize(lan);sound.play(LedgerSounds.BELL);}
            }
        });
        sound.play(LedgerSounds.BELL);drawLine();show();
    }
    private ImageView actor(int res,String name,LinearLayout parent){
        ImageView v=new ImageView(host);
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=2;
        v.setImageBitmap(BitmapFactory.decodeResource(host.getResources(),res,opts));
        v.setScaleType(ImageView.ScaleType.FIT_END);v.setContentDescription(name);
        parent.addView(v,new LinearLayout.LayoutParams(0,FULL,1));return v;
    }
    private void emphasize(ImageView v){
        if(!prefs.getBoolean("char_anim",true)|| !ValueAnimator.areAnimatorsEnabled())return;
        v.animate().cancel();v.setTranslationY(-dp(5));
        v.animate().translationY(0).setDuration(260).start();
    }
    private void branch(int n){
        route=n;index=0;choice=false;lan.setContentDescription("岚和泡芙");
        sound.play(n==2 ? LedgerSounds.SPLASH : LedgerSounds.BELL);
        drawLine();
    }
    private void control(String title,boolean light,View.OnClickListener listener){
        if(actions.getChildCount()>0)gap(actions,7);
        TextView b=button(title,light?0xffc6ceff:0xff303b63,light?0xff172241:WHITE);
        b.setOnClickListener(listener);actions.addView(b,FULL,AUTO);
    }
    private void drawLine(){
        String[][] script=route<0 ? NightStory.OPEN : NightStory.END[route];
        actions.removeAllViews();
        boolean left=script[index][0].equals("0");
        speaker.setText(NightStory.NAMES[left?0:1]);
        step.setText((route<0?"序幕":NightStory.TITLES[route])+"   "+(index+1)+" / "+script.length);
        text.setText(script[index][1]);
        lan.setAlpha(left?1f:.72f);whale.setAlpha(left?.72f:1f);
        emphasize(left?lan:whale);
        if(index==script.length-1 && route<0){
            choose();return;
        }
        final boolean last=index==script.length-1;
        control(last?"收下书签":"下一句  ›",true,new View.OnClickListener(){
            public void onClick(View v){
                if(last){end();return;}
                index++;sound.play(LedgerSounds.POP);drawLine();
            }
        });
    }
    private void choose(){
        choice=true;finished=false;
        lan.setAlpha(1f);whale.setAlpha(1f);
        lan.setContentDescription("询问泡芙");
        step.setText("轮到你了");
        for(int i=0;i<2;i++){
            final int n=i;
            boolean seen=(prefs.getInt(SEEN,0)&(1<<n))!=0;
            control(NightStory.CHOICES[n]+(seen?"  ✓":""),i==0,new View.OnClickListener(){
                public void onClick(View v){branch(n);}
            });
        }
    }
    private void end(){
        if(finished)return;
        finished=true;
        int mask=NightStory.mask(prefs.getInt(SEEN,0),route);
        prefs.edit().putInt(SEEN,mask).apply();sound.play(LedgerSounds.BELL);
        speaker.setText("书签  ·  "+NightStory.TITLES[route]);step.setText("收藏  "+marks()+" / 3");
        lan.setAlpha(1f);whale.setAlpha(1f);
        text.setText(mask==7?"三枚书签齐了。翻到背面，挤着三种笔迹：岚、鲸鱼娘，还有一枚蓝色的小爪印。":
            (mask&4)==0?"还有一位目击者。下次做决定时，碰一碰趴在书上的那朵云。":"泡芙把书签夹好了。再回去看看，另外两条线索通向哪儿？");
        actions.removeAllViews();
        control("换条线索",true,new View.OnClickListener(){
            public void onClick(View v){route=-1;index=NightStory.OPEN.length-1;drawLine();}
        });
        if(mask==7 && host instanceof MainActivity) ((MainActivity)host).bookmarksReady(window);
        control("收工，回小账",false,new View.OnClickListener(){
            public void onClick(View v){window.dismiss();}
        });
    }

    /** A small arched window, bookcases and a reading desk, drawn at device scale. */
    private static final class Library extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path arch=new Path();
        final float[] stars=new float[46];
        Shader sky;
        Library(Activity host){
            super(host);Random r=new Random(472);
            for(int i=0;i<stars.length;i++)stars[i]=r.nextFloat();
            setBackground(Ui.round(host,0xff2a3157,16));setClipToOutline(true);
        }
        protected void onSizeChanged(int w,int h,int oldW,int oldH){
            sky=new LinearGradient(0,0,0,h,0xff182049,0xff766fbc,Shader.TileMode.CLAMP);
            arch.reset();
            arch.addRoundRect(w*.12f,h*.026f,w*.88f,h*1.55f,w*.38f,h*.36f,Path.Direction.CW);
        }
        protected void onDraw(Canvas c){
            float w=getWidth(),h=getHeight();
            c.save();c.clipPath(arch);
            p.setShader(sky);c.drawRect(0,0,w,h,p);p.setShader(null);
            p.setColor(0xffeeeaff);
            for(int i=0;i<stars.length;i+=2)c.drawCircle(w*stars[i],h*stars[i+1],h*(i%3==0?.006f:.003f),p);
            p.setColor(0xffffe6af);c.drawCircle(w*.5f,h*.19f,h*.089f,p);
            p.setColor(0xff2c315e);c.drawCircle(w*.52f,h*.16f,h*.081f,p);
            p.setColor(0xff393a72);
            for(int i=0;i<16;i++)c.drawRect(i*w/16,h*(.62f+stars[i]*.2f),(i+1)*w/16,h,p);
            p.setColor(0xffb59785);
            for(float x:new float[]{.33f,.67f})c.drawRect(w*x,0,w*x+1.8f,h,p);
            c.drawRect(0,h*.38f,w,h*.39f,p);c.restore();
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(h*.009f);c.drawPath(arch,p);p.setStyle(Paint.Style.FILL);
            int[] colors={0xff5365a1,0xff886288,0xff527799,0xff83709e,0xffb3816b};
            for(int side=0;side<2;side++){
                c.save();if(side==1)c.scale(-1,1,w/2,0);
                for(int k=1;k<=4;k++){
                    float base=h*k*.215f;
                    for(int n=0;n<6;n++){
                        float x=n*w*.025f;
                        p.setColor(colors[(n+side+k)%5]);
                        c.drawRect(x,base-h*(.11f+.085f*stars[n+6*k]),x+w*.021f,base,p);
                        p.setColor(0xffe4bf98);c.drawRect(x,base-h*.05f,x+w*.021f,base-h*.043f,p);
                    }
                    p.setColor(0xff5d516f);c.drawRect(0,base,w*.16f,base+h*.017f,p);
                }
                c.restore();
            }
            p.setColor(0xff624d66);c.drawRect(0,h*.90f,w,h,p);
            p.setColor(0xffd7a687);c.drawRect(0,h*.90f,w,h*.913f,p);
        }
    }
}
