package com.dsh.autoledger;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.util.SparseBooleanArray;

/** One foreground activity owns this pool. Never started by either background service. */
public final class LedgerSounds {
    public static final String TOUCH="sound_touch", BOOK="sound_book", VOLUME="sound_volume";
    static final String KEYS="sound_keys", FOLLOW="sound_follow_ringer";
    static final int KEY=11, BACK=12, ENTER=13;
    static final int DEFAULT_VOLUME=50;
    static final int ICE=14,PAGE=15,CHIME=16,WIND=17,CLOUD=18;
    private int stroke;
    static final int POP=0, DOUBLE=1, SPLASH=2, POUT=3, BELL=4, SWIPE=5;
    public static final int EXPENSE=6, INCOME=7, DELETE=8, DONE=9, ERROR=10;
    private static final int[] FILES={R.raw.fx_bubble,R.raw.fx_double_drop,R.raw.fx_splash,
        R.raw.fx_pout,R.raw.fx_bell,R.raw.fx_swoop,R.raw.fx_expense,R.raw.fx_income,
        R.raw.fx_paper,R.raw.fx_complete,R.raw.fx_warning,R.raw.fx_key,R.raw.fx_back,R.raw.fx_enter,
        R.raw.fx_ice,R.raw.fx_page,R.raw.fx_chime,R.raw.fx_wind,R.raw.fx_cloud};
    private final int[] ids=new int[FILES.length];
    private final SparseBooleanArray loaded=new SparseBooleanArray();
    private SoundPool pool;
    private Context app;
    private int previous;
    public void resume(Context context) {
        pause();
        app=context.getApplicationContext();
        if(context instanceof android.app.Activity)
            ((android.app.Activity)context).setVolumeControlStream(AudioManager.STREAM_MUSIC);
        try {
            AudioAttributes attr=new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            pool=new SoundPool.Builder().setMaxStreams(5).setAudioAttributes(attr).build();
            pool.setOnLoadCompleteListener(new SoundPool.OnLoadCompleteListener(){
                public void onLoadComplete(SoundPool owner,int id,int status){
                    if(owner==pool && status==0) loaded.put(id,true);
                }
            });
            for(int n=0;n<FILES.length;n++) ids[n]=pool.load(app,FILES[n],1);
        } catch(RuntimeException unavailable){ pause(); }
    }
    public void pause() {
        SoundPool old=pool;
        pool=null;
        previous=0;
        loaded.clear();
        if(old!=null) old.release();
    }
    public void batch(int written,int failed) {
        if(failed>0) play(ERROR);
        else if(written>0) play(DONE);
    }
    public void play(int cue) { attempt(cue); }

    // A successful stream ID confirms submission, not the physical audio route.
    String preview(int cue){
        String why=attempt(cue);
        return why==null ? "已请求播放，若无声请检查媒体输出设备" : why;
    }

    private String attempt(int cue) {
        try {
            if(pool==null) return "音效引擎未启动，请重新打开小账";
            if(ids[cue]==0) return "音效资源加载失败";
            if(!loaded.get(ids[cue])) return "音效尚未就绪，请稍后再试";
            SharedPreferences prefs=app.getSharedPreferences("app",Context.MODE_PRIVATE);
            boolean key=cue>=KEY && cue<=ENTER;
            boolean touch=cue<EXPENSE || cue>=ICE;
            String channel=key ? KEYS : touch ? TOUCH : BOOK;
            int percent=Math.min(100,prefs.getInt(VOLUME,DEFAULT_VOLUME));
            AudioManager audio=app.getSystemService(AudioManager.class);
            NotificationManager notifications=app.getSystemService(NotificationManager.class);
            if(audio==null || notifications==null) return "系统音频服务不可用";
            boolean follow=prefs.getBoolean(FOLLOW,false);
            String blocked=SoundPolicy.blocked(prefs.getBoolean(channel,true),percent,
                notifications.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL,
                follow,!follow || audio.getRingerMode()==AudioManager.RINGER_MODE_NORMAL,
                audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            if(blocked!=null) return blocked;
            float gain=percent*.01f*(key ? .76f : 1f);
            float pitch=cue==KEY ? .96f+((stroke++ & 3)*.026f) : 1f;
            if(touch && previous!=0) pool.stop(previous);
            int stream=pool.play(ids[cue],gain,gain,key ? 0 : touch ? 1 : 2,0,pitch);
            if(touch) previous=stream;
            return stream==0 ? "系统未能播放，请重试" : null;
        } catch(RuntimeException unavailable){ return "音频服务异常，记账不受影响"; }
    }
}
