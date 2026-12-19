package com.dsh.autoledger;

import android.content.Context;
import android.graphics.Canvas;
import android.widget.ImageView;

/** The seated sprite's shoes swing below the hem while the seat stays fixed. */
public final class WhaleView extends ImageView {
    private float swing;
    public WhaleView(Context context){ super(context); }
    public void setSwing(float value){ swing=value; invalidate(); }
    @Override protected void onDraw(Canvas canvas){
        if(swing==0 || getDrawable()==null){ super.onDraw(canvas); return; }
        float h=Math.min(getHeight(),(float)getWidth()*getDrawable().getIntrinsicHeight()
                / Math.max(1,getDrawable().getIntrinsicWidth()));
        int hem=Math.round(getHeight()*.5f+h*.33f);
        canvas.save();
        canvas.clipRect(0,0,getWidth(),hem);
        super.onDraw(canvas);
        canvas.restore();
        canvas.save();
        canvas.clipRect(0,hem,getWidth(),getHeight());
        canvas.translate(0,hem);
        canvas.skew(swing,0);
        canvas.translate(0,-hem);
        super.onDraw(canvas);
        canvas.restore();
    }
}
