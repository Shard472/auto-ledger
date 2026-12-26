package com.dsh.autoledger;

import android.app.Activity;
import android.app.Dialog;
import android.app.DialogFragment;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** One optional introduction. Recovery notifications keep their direct settings link. */
public final class ReadingGuide extends DialogFragment {
    private static final String TAG = "reading-guide";
    private static final String SEEN = "reading_guide_seen";
    private static final int FULL = -1, WRAP = -2;
    private boolean expanded;
    private TextView status, go;

    private static SharedPreferences prefs(Activity a) {
        return a.getSharedPreferences(AutoStatus.PREF, 0);
    }

    static void open(Activity a, boolean replay) {
        if (a.isFinishing() || a.isDestroyed() || a.getFragmentManager().isStateSaved()
                || a.getFragmentManager().findFragmentByTag(TAG) != null) return;
        boolean enabled = Notify.a11yState(a) == A11yAlertLogic.OBS_ON;
        if (replay || GuidePolicy.offer(prefs(a).getBoolean(SEEN,false),
                Notify.hasUsedReader(a), enabled)) {
            new ReadingGuide().show(a.getFragmentManager(), TAG);
        } else {
            AutoStatusPage.launchReaderSettings(a);
        }
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("expanded", expanded);
    }

    @Override public Dialog onCreateDialog(Bundle saved) {
        final Activity a = getActivity();
        expanded = saved != null && saved.getBoolean("expanded");
        final Dialog dialog = new Dialog(a, Ui.isDark()
                ? android.R.style.Theme_Material_Dialog_NoActionBar
                : android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        dialog.setCanceledOnTouchOutside(true);
        Window win = dialog.getWindow();
        win.setGravity(Gravity.BOTTOM);
        win.setBackgroundDrawable(new ColorDrawable(0));
        win.setDimAmount(.38f);
        win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        LinearLayout panel = column(a);
        GradientDrawable bg = Ui.round(a, Ui.CARD, 0);
        float r = Ui.dp(a,24);
        bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        panel.setBackground(bg);
        Ui.pad(panel,a,20,8,20,12);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        boolean lan = LanCompanion.selected(a);
        boolean show = prefs(a).getBoolean("show_character",true);
        if (show) {
            ImageView picture = new ImageView(a);
            picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (lan) picture.setImageBitmap(LanCompanion.image(a,LanCompanion.BOOK));
            else {
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = 4;
                picture.setImageBitmap(BitmapFactory.decodeResource(getResources(),
                        R.drawable.character_review,opt));
            }
            top.addView(picture,Ui.dp(a,44),Ui.dp(a,54));
        }
        LinearLayout title = column(a);
        Ui.pad(title,a,show?10:0,2,0,2);
        title.addView(Ui.tv(a,"自动记账使用指南",17,Ui.TEXT,true));
        if (show && prefs(a).getBoolean("show_bubble",true))
            title.addView(Ui.tv(a,lan?"把账本交给我就好。":"让我帮你记账吧！",12,Ui.SUB,false));
        top.addView(title,new LinearLayout.LayoutParams(0,WRAP,1));
        TextView close = Ui.tv(a,"关闭",14,Ui.ACC,true);
        close.setContentDescription("关闭指南");
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ dismiss(); } });
        top.addView(close,Ui.dp(a,52),Ui.dp(a,48));
        panel.addView(top,FULL,WRAP);

        final ScrollView sv = new ScrollView(a);
        sv.setScrollbarFadingEnabled(false);
        LinearLayout body = column(a);
        sv.addView(body,FULL,WRAP);
        panel.addView(sv,new LinearLayout.LayoutParams(FULL,0,1));
        add(body,"两种权限，按需开启",true);
        add(body,"通知读取可查看通知，用支付消息记账。无障碍读屏可读取支持应用的屏幕文字，从付款结果页识别金额和商户。",false);
        add(body,"仅在本机处理。不开权限也能手记和导入。",false);
        add(body,"如何开启读屏？",true);
        add(body,"进入系统无障碍设置 → 已下载的应用或服务 → 小账。阅读提示后开启，随时可在原处关闭。",false);
        GuidePolicy.Tips tips = GuidePolicy.tips(Build.BRAND, Build.MANUFACTURER);
        final TextView toggle = Ui.tv(a,"",14,Ui.ACC,true);
        toggle.setMinHeight(Ui.dp(a,48));
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setFocusable(true);
        toggle.setBackground(Ui.round(a,Ui.CARD2,12));
        Ui.pad(toggle,a,12,9,12,9);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL,WRAP);
        lp.topMargin=Ui.dp(a,8);
        body.addView(toggle,lp);
        final TextView help = add(body,tips.text+"\n\n菜单可能随系统版本变化。放宽限制可能增加耗电，也不能保证服务始终开启。请保留支付安全保护。",false);
        final Runnable update = new Runnable(){ public void run(){
            toggle.setText(tips.name+" · 后台设置建议  "+(expanded ? "收起 ▴" : "展开 ▾"));
            help.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }};
        update.run();
        toggle.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){
            expanded = !expanded;
            update.run();
            if(expanded) sv.post(new Runnable(){ public void run(){ sv.smoothScrollTo(0,toggle.getTop()); }});
        }});
        status = Ui.tv(a,"",12,Ui.SUB,false);
        status.setGravity(Gravity.CENTER);
        Ui.pad(status,a,0,8,0,8);
        panel.addView(status,FULL,WRAP);
        go = Ui.primaryButton(a,"前往开启无障碍");
        go.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){
            dismiss();
            AutoStatusPage.launchReaderSettings(a);
        }});
        panel.addView(go,FULL,WRAP);
        dialog.setContentView(panel);
        return dialog;
    }

    @Override public void onStart() {
        super.onStart();
        Activity a = getActivity();
        View host = a.getWindow().getDecorView();
        int h = host.getHeight();
        if (h <= 0) h = getResources().getDisplayMetrics().heightPixels;
        int target = Math.min((int)(h*.91f), Math.max(Ui.dp(a,438),(int)(h*.58f)));
        int w = host.getWidth();
        if(w<=0) w=getResources().getDisplayMetrics().widthPixels;
        getDialog().getWindow().setLayout(Math.min(w,Ui.dp(a,560)),target);
        prefs(a).edit().putBoolean(SEEN,true).apply();
    }

    @Override public void onResume() {
        super.onResume();
        int state = Notify.a11yState(getActivity());
        boolean enabled = state == A11yAlertLogic.OBS_ON;
        status.setText(state == A11yAlertLogic.OBS_UNKNOWN ? "读屏权限待确认" :
                !enabled ? "当前未开启读屏" : ScreenReaderService.sConnected
                ? "读屏已开启 · 服务已连接" : "读屏已开启 · 连接情况请查看运行状态");
        go.setText(state == A11yAlertLogic.OBS_OFF ? "前往开启无障碍" : "查看系统无障碍设置");
    }

    private static LinearLayout column(Activity a) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private static TextView add(LinearLayout col,String text,boolean title) {
        Activity a = (Activity)col.getContext();
        TextView t=Ui.tv(a,text,title?15:14,title?Ui.TEXT:Ui.SUB,title);
        t.setLineSpacing(Ui.dp(a,2),1);
        Ui.pad(t,a,0,title?9:3,0,1);
        col.addView(t,FULL,WRAP);
        return t;
    }
}
