package com.dsh.autoledger;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;

public final class LanCompanion {
    private static final String ROLE="lan_selected", NOTICE="lan_offer_seen";
    private static final Bitmap[] art=new Bitmap[8];
    static final int BOOK=0, TEA=1, SMILE=2, SURPRISE=3, POUT=4, NAP=5, SIT=6, LENS=7;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("app",0);}
    static boolean unlocked(Context c){return LanLines.unlocked(prefs(c).getInt("night_marks",0));}
    static boolean selected(Context c){return unlocked(c)&&prefs(c).getBoolean(ROLE,false);}
    static Bitmap image(Context c,int pose){
        if(art[pose]==null){
            BitmapFactory.Options opt=new BitmapFactory.Options();
            opt.inSampleSize=2;
            int res=pose<4?R.drawable.lan_day:R.drawable.lan_evening;
            Bitmap atlas=BitmapFactory.decodeResource(c.getResources(),res,opt);
            int w=atlas.getWidth()/2,h=atlas.getHeight()/2;
            int left=w/11;
            for(int k=0;k<4;k++){
                art[(pose/4)*4+k]=Bitmap.createBitmap(atlas,(k%2)*w+left,(k/2)*h,w-2*left,h);
            }
        }
        return art[pose];
    }
    private static int dp(Context c,int size){return Math.round(c.getResources().getDisplayMetrics().density*size);}
    static void offer(final MainActivity a,final Dialog theatre){
        if(!unlocked(a)||prefs(a).getBoolean(NOTICE,false)||a.isFinishing()||a.isDestroyed())return;
        final Dialog d=new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.getWindow().setBackgroundDrawable(Ui.round(a,Ui.CARD,22));
        ScrollView scroll=new ScrollView(a);
        final LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);Ui.pad(body,a,20,22,20,16);
        scroll.addView(body);
        body.addView(Ui.tv(a,"✦   隐藏角色已解锁   ✦",14,Ui.ACC,true));
        ImageView portrait=new ImageView(a);portrait.setImageBitmap(image(a,SMILE));
        portrait.setContentDescription("岚与泡芙");Ui.pad(portrait,a,0,10,0,8);
        body.addView(portrait,-1,dp(a,188));
        body.addView(Ui.tv(a,"白龙 · 岚",22,Ui.TEXT,true));
        body.addView(Ui.tv(a,"北境图书馆贤者",13,Ui.SUB,false));
        TextView line=Ui.tv(a,"「既然夜班都值过了，白天的账本也交给我吧。」",15,Ui.TEXT,false);
        Ui.pad(line,a,2,15,2,18);line.setGravity(Gravity.CENTER);body.addView(line);
        for(int i=0;i<2;i++){
            final boolean yes=i==0;
            TextView b=Ui.tv(a,yes?"设为看板娘":"稍后再说",15,yes?Ui.ON_PRIMARY:Ui.ACC,true);
            b.setGravity(Gravity.CENTER);b.setMinHeight(dp(a,48));b.setFocusable(true);
            if(yes)b.setBackground(Ui.round(a,Ui.PRIMARY,14));
            b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){
                d.dismiss();
                if(yes){
                    if(theatre!=null)theatre.dismiss();
                    change(a,true);
                }
            }});body.addView(b,-1,-2);
        }
        d.setContentView(scroll);
        d.setCanceledOnTouchOutside(false);
        d.setOnDismissListener(new DialogInterface.OnDismissListener(){
            public void onDismiss(DialogInterface ignored){
                if(!a.isChangingConfigurations())prefs(a).edit().putBoolean(NOTICE,true).apply();
            }
        });
        d.show();d.getWindow().setLayout(Math.min(dp(a,360),a.getResources().getDisplayMetrics().widthPixels-dp(a,36)),-2);
    }
    private static void change(MainActivity a,boolean lan){
        if(!unlocked(a))return;
        if(selected(a)==lan && prefs(a).getBoolean("show_character",true))return;
        prefs(a).edit().putBoolean(ROLE,lan).putBoolean("show_character",true).putBoolean(NOTICE,true).apply();
        a.companionChanged(lan);
    }
    static void addSelector(final MainActivity a,LinearLayout look){
        if(!unlocked(a))return;
        LinearLayout row=new LinearLayout(a);
        Ui.pad(row,a,10,4,10,14);
        for(int i=0;i<2;i++){
            final boolean lan=i==1, chosen=selected(a)==lan;
            LinearLayout card=new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);card.setGravity(Gravity.CENTER);
            android.graphics.drawable.GradientDrawable bg=Ui.round(a,chosen?Ui.SELECTED:Ui.CARD2,16);
            if(chosen)bg.setStroke(dp(a,2),Ui.ACC);
            card.setBackground(bg);Ui.pad(card,a,4,10,4,10);
            ImageView face=new ImageView(a);
            if(lan)face.setImageBitmap(image(a,BOOK));else face.setImageResource(R.drawable.character_review);
            card.addView(face,-1,dp(a,94));
            String name=lan?"白龙·岚":"ds鲸鱼娘";
            TextView label=Ui.tv(a,(chosen?"✓ ":"")+name,13,chosen?Ui.ACC:Ui.TEXT,true);
            label.setGravity(Gravity.CENTER);card.addView(label);
            card.setSelected(chosen);card.setFocusable(true);
            card.setContentDescription(name+(chosen?"，当前看板娘":"，设为看板娘"));
            card.setOnClickListener(new View.OnClickListener(){
                public void onClick(View v){change(a,lan);}
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
            lp.leftMargin=lp.rightMargin=dp(a,5);row.addView(card,lp);
        }
        look.addView(row);
    }
    public static void audit(Context a,LinearLayout intro){
        if(!selected(a)||!prefs(a).getBoolean("show_character",true))return;
        LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView v=new ImageView(a);v.setImageBitmap(image(a,LENS));
        v.setContentDescription("岚在查账");row.addView(v,dp(a,78),dp(a,94));
        if(prefs(a).getBoolean("show_bubble",true)){
            TextView line=Ui.tv(a,"放大镜准备好了。先看差异，再决定怎么记。",13,Ui.SUB,false);
            Ui.pad(line,a,10,0,0,0);row.addView(line,new LinearLayout.LayoutParams(0,-2,1));
        }
        intro.addView(row);
    }
}
