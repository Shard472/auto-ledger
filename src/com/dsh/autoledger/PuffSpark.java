package com.dsh.autoledger;

import android.animation.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.View;

/** A burst of bubbles above Puff. The overlay never intercepts touch. */
final class PuffSpark extends Drawable {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float time;
    static void show(final View anchor){
        final PuffSpark spark=new PuffSpark();
        spark.setBounds(0,0,anchor.getWidth(),anchor.getHeight());
        anchor.getOverlay().add(spark);
        ValueAnimator v=ValueAnimator.ofFloat(0,1);
        v.setDuration(620);
        v.addUpdateListener(new ValueAnimator.AnimatorUpdateListener(){
            public void onAnimationUpdate(ValueAnimator a){
                spark.time=(Float)a.getAnimatedValue();spark.invalidateSelf();
            }
        });
        v.addListener(new AnimatorListenerAdapter(){
            public void onAnimationEnd(Animator a){anchor.getOverlay().remove(spark);}
        });
        v.start();
    }
    public void draw(Canvas c){
        float w=getBounds().width(),h=getBounds().height();
        c.save();
        for(int i=0;i<3;i++){
            float x=w*(.77f+time*(i-1)*.14f);
            float y=h*(.395f-time*(i==1?.32f:.21f));
            float r=w*(i==1?.051f:.031f)*(1-time*.38f);
            paint.setColor(0xff92ddff);
            paint.setAlpha((int)(220*(1-time)));
            c.drawCircle(x,y,r,paint);
            paint.setColor(0xffffffff);
            paint.setAlpha((int)(255*(1-time)));
            c.drawCircle(x-r*.28f,y-r*.32f,r*.36f,paint);
        }
        c.restore();
    }
    public void setAlpha(int a){paint.setAlpha(a);}
    public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
