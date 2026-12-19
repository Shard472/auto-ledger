package com.dsh.autoledger;

import android.animation.*;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.Calendar;
import static com.dsh.autoledger.WhaleLines.*;

final class FishBubbles {
    private final LanLines lanLines=new LanLines();
    String incomeLine(){return lanLines.pick(LanLines.INCOME);}
    private final WhaleLines lines=new WhaleLines();
    private final Bitmap[] faces=new Bitmap[4];
    private long lastSpeech;
    private Binding active;
    void pause(){ if(active!=null) active.stop(); active=null; }

    void bind(ImageView image,TextView label,FishDialogues.Scene scene,long income,long spent,
              long budget,long cooldown,boolean touch,boolean animate,LedgerSounds sounds){
        pause();
        FishDialogues.Mood mood=FishDialogues.moodFor(scene,BalanceMath.balance(income,spent),spent,income,budget);
        if(label!=null){
            label.setText(LanCompanion.selected(image.getContext()) ?
                    lanLines.pick(LanLines.scene(scene==FishDialogues.Scene.STATS,income,spent,budget))
                    : FishDialogues.defaultLine(scene,mood));
            label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        if(!touch && !animate) return;
        active=new Binding((WhaleView)image,label,scene==FishDialogues.Scene.STATS,cooldown,
                animate && ValueAnimator.areAnimatorsEnabled(),sounds);
        active.install(touch);
    }

    private class Binding implements View.OnTouchListener,View.OnAttachStateChangeListener {
        final WhaleView view;
        final TextView label;
        final LedgerSounds sounds;
        final boolean stats,motion;
        final long cooldown;
        final int slop;
        final boolean lan;
        float x,y,delta;
        boolean down,horizontal,held;
        long lastClick,idleSince;
        int count,gesture;
        AnimatorSet anim;
        final android.graphics.drawable.Drawable rest;
        Binding(WhaleView v,TextView l,boolean seated,long delay,boolean move,LedgerSounds fx){
            view=v; label=l; stats=seated; cooldown=delay; motion=move; sounds=fx;
            lan=LanCompanion.selected(v.getContext());
            rest=v.getDrawable();
            slop=ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        }
        void install(boolean touch){
            view.addOnAttachStateChangeListener(this);
            if(!touch) return;
            view.setSoundEffectsEnabled(false);
            view.setFocusable(true);
            view.setContentDescription(lan?"白龙·岚，点击或长按互动，右侧是泡芙":"ds鲸鱼娘，点击或长按互动");
            view.setOnClickListener(new View.OnClickListener(){
                public void onClick(View v){
                    long now=SystemClock.uptimeMillis();
                    count=now-lastClick<=360 && count<5 ? count+1 : 1;
                    lastClick=now;
                    react(taps(count),1);
                }
            });
            view.setOnLongClickListener(new View.OnLongClickListener(){
                public boolean onLongClick(View v){ react(HOLD,1); return true; }
            });
            view.setOnTouchListener(this);
        }
        public void onViewAttachedToWindow(View v){ schedule(); }
        public void onViewDetachedFromWindow(View v){ stop(); if(active==this) active=null; }
        void stop(){
            down=false;
            view.removeCallbacks(hold); view.removeCallbacks(say);
            view.removeCallbacks(idle); view.removeCallbacks(restore);
            reset();
            view.removeOnAttachStateChangeListener(this);
        }
        void reset(){
            if(anim!=null){ anim.cancel(); anim=null; }
            view.setRotation(0); view.setScaleX(1); view.setScaleY(1); view.setTranslationX(0);
            view.setSwing(0);
            if(view.getDrawable()!=rest) view.setImageDrawable(rest);
        }
        void face(int i){
            if(stats) return;
            if(faces[i]==null){
                Bitmap atlas=BitmapFactory.decodeResource(view.getResources(),R.drawable.whale_faces);
                if(atlas==null) return;
                int w=atlas.getWidth()/2,h=atlas.getHeight()/2;
                // Match the resting portrait aspect and baseline within each transparent cell.
                int frameH=h*96/100, frameW=frameH*81/100;
                for(int n=0;n<4;n++){
                    int left=n%2*w+(w-frameW)/2+(n%2==0 ? w/55 : -w/55);
                    faces[n]=Bitmap.createBitmap(atlas,left,n/2*h,frameW,frameH);
                }
            }
            view.setImageBitmap(faces[i]);
        }
        final Runnable restore=new Runnable(){ public void run(){ reset(); }};
        void schedule(){
            view.removeCallbacks(idle);
            idleSince=SystemClock.uptimeMillis();
            if(motion) view.postDelayed(idle,4900);
        }
        final Runnable idle=new Runnable(){
            public void run(){
                if(active!=Binding.this || !view.isAttachedToWindow()) return;
                if(!down && view.hasWindowFocus() && view.getGlobalVisibleRect(new Rect())){
                    if(stats) move(TAP,1);
                    else if(lan){
                        long age=SystemClock.uptimeMillis()-idleSince;
                        if(age>=30000){portrait(LanCompanion.NAP);return;}
                        if(age>=9500) portrait(LanCompanion.TEA);
                    } else if(SystemClock.uptimeMillis()-idleSince>=30000){
                        face(1);
                        return;
                    } else {
                        face(1); view.postDelayed(restore,140);
                    }
                }
                view.postDelayed(this,stats ? 9200 : 5100);
            }
        };
        final Runnable hold=new Runnable(){ public void run(){
            if(down && !horizontal){ held=true; view.performLongClick(); }
        }};
        public boolean onTouch(View v,MotionEvent event){
            float dx=event.getX()-x,dy=event.getY()-y;
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    down=true; held=false; horizontal=false; delta=0;
                    x=event.getX(); y=event.getY();
                    view.removeCallbacks(idle);
                    view.removeCallbacks(restore); reset();
                    view.postDelayed(hold,ViewConfiguration.getLongPressTimeout());
                    break;
                case MotionEvent.ACTION_MOVE:
                    if(!down || held) break;
                    if(!horizontal && Math.abs(dy)>slop && Math.abs(dy)>=Math.abs(dx)){
                        cancelTouch(); break;
                    }
                    if(Math.abs(dx)>slop){
                        horizontal=true; view.removeCallbacks(hold);
                        if(Math.abs(dx)>Math.abs(delta)) delta=dx;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if(!down) break;
                    down=false; view.removeCallbacks(hold);
                    if(held) break;
                    if(horizontal){
                        react(y<view.getHeight()*.45f ? PET : SLIDE,delta<0 ? -1 : 1);
                    } else if(Math.abs(dx)<=slop && Math.abs(dy)<=slop){
                        if(lan && LanLines.puff(x/view.getWidth(),y/view.getHeight())) react(LanLines.PUFF,1);
                        else view.performClick();
                    }
                    else schedule();
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL: cancelTouch(); break;
            }
            return true;
        }
        void cancelTouch(){ down=false; view.removeCallbacks(hold); schedule(); }
        final Runnable say=new Runnable(){ public void run(){
            long now=SystemClock.elapsedRealtime();
            if(active!=Binding.this || label==null || !view.hasWindowFocus()
                    || FishDialogues.cooldownRemaining(lastSpeech,now,cooldown)>0) return;
            lastSpeech=now;
            int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            label.setText(lan?lanLines.next(gesture,stats,hour):lines.next(gesture,stats,hour));
        }};
        void react(int action,int direction){
            if(active!=this) return;
            if(action>=HOLD) count=0;
            gesture=action;
            view.removeCallbacks(say);
            if(label!=null) view.postDelayed(say,action<=POUT ? 370 : 0);
            int[] cues={LedgerSounds.POP,LedgerSounds.DOUBLE,LedgerSounds.SPLASH,LedgerSounds.POUT,
                    LedgerSounds.BELL,LedgerSounds.BELL,LedgerSounds.SWIPE};
            if(lan){
                int[] notes={LedgerSounds.PAGE,LedgerSounds.ICE,LedgerSounds.WIND,LedgerSounds.ICE,
                        LedgerSounds.CHIME,LedgerSounds.CHIME,LedgerSounds.WIND};
                sounds.play(action==LanLines.PUFF?LedgerSounds.CLOUD:notes[action]);
            } else sounds.play(cues[action]);
            if(motion) move(action,direction);
            schedule();
        }
        void portrait(int pose){view.setImageBitmap(LanCompanion.image(view.getContext(),pose));}
        void move(int a,int sign){
            view.removeCallbacks(restore); reset();
            if(lan){
                if(a==LanLines.PUFF) PuffSpark.show(view);
                if(!stats)portrait(a==GUARD ? LanCompanion.SURPRISE : a==POUT ? LanCompanion.POUT :
                        a==DOUBLE ? LanCompanion.LENS : a==SLIDE ? LanCompanion.BOOK :
                        a==TAP ? LanCompanion.TEA : LanCompanion.SMILE);
            }else if(!stats) face(a==GUARD ? 2 : a==POUT ? 3 : a==HOLD ? 1 : 0);
            float angle=lan && a==DOUBLE ? -10 : a==SLIDE ? 11*sign : a==DOUBLE ? 7 : a==PET ? 6*sign : a==TAP ? 0 : 3;
            float shift=a==SLIDE ? view.getWidth()*.09f*sign : lan && a==GUARD ? -view.getWidth()*.08f : 0;
            float squash=a==GUARD ? .87f : a==HOLD ? .95f : .92f;
            view.setPivotX(view.getWidth()*.5f);
            view.setPivotY(view.getHeight()*(stats ? .78f : .94f));
            anim=new AnimatorSet();
            anim.playTogether(ObjectAnimator.ofFloat(view,"rotation",0,angle,-angle*.7f,angle*.35f,0),
                ObjectAnimator.ofFloat(view,"translationX",0,shift,-shift*.28f,0),
                ObjectAnimator.ofFloat(view,"scaleY",1,squash,1.035f,.99f,1),
                ObjectAnimator.ofFloat(view,"scaleX",1,a==POUT ? 1.11f : 1.035f,.98f,1),
                ObjectAnimator.ofFloat(view,"swing",0,stats ? .34f : 0,stats ? -.29f : 0,0));
            anim.setDuration(a==TAP ? 440 : a==HOLD ? 960 : 620);
            anim.start();
            view.postDelayed(restore,a==TAP ? (lan?980:500) : 1450);
        }
    }
}
