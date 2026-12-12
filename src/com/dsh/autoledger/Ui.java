package com.dsh.autoledger;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 极简 UI 工具类：统一配色、间距、圆角。 */
public class Ui {

    // 颜色随主题切换（夜间 / 日间），所以不是 final，切换后重建界面即可生效
    public static int BG = 0xFF0F1115;
    public static int CARD = 0xFF171A21;
    public static int CARD2 = 0xFF1D2230;
    public static int TEXT = 0xFFF2F5FA;
    public static int SUB = 0xFF8A93A6;
    public static int HINT = 0xFF5C6478;
    public static int EXP = 0xFFF87171;
    public static int INC = 0xFF4ADE80;
    public static int ACC = 0xFF7C9CFF;
    public static int LINE = 0xFF232936;

    private static boolean dark = true;

    public static boolean isDark() {
        return dark;
    }

    /** 切换配色：夜间（默认）/ 日间 */
    public static void applyTheme(boolean isDark) {
        dark = isDark;
        if (isDark) {
            BG = 0xFF0F1115;
            CARD = 0xFF171A21;
            CARD2 = 0xFF1D2230;
            TEXT = 0xFFF2F5FA;
            SUB = 0xFF8A93A6;
            HINT = 0xFF5C6478;
            EXP = 0xFFF87171;
            INC = 0xFF4ADE80;
            ACC = 0xFF7C9CFF;
            LINE = 0xFF232936;
        } else {
            BG = 0xFFF4F5F7;
            CARD = 0xFFFFFFFF;
            CARD2 = 0xFFEDF0F5;
            TEXT = 0xFF15181E;
            SUB = 0xFF5B6472;
            HINT = 0xFF98A0AE;
            EXP = 0xFFD64545;
            INC = 0xFF16A34A;
            ACC = 0xFF3B66E0;
            LINE = 0xFFE3E7EF;
        }
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static TextView tv(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    public static GradientDrawable round(Context c, int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundPx(Context c, int fill, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static GradientDrawable stroke(Context c, int fill, int strokeColor, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1)), strokeColor);
        return g;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        return v;
    }

    public static LinearLayout.LayoutParams mp(Context c, int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static void pad(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
    }

    /** 分 → "1,234.56" */
    public static String money(long cents) {
        long abs = Math.abs(cents);
        String s = String.format(java.util.Locale.US, "%,d.%02d", abs / 100, abs % 100);
        return s;
    }

    /** 分 → "1234.56"（用于输入框回填） */
    public static String plain(long cents) {
        return String.format(java.util.Locale.US, "%d.%02d", Math.abs(cents) / 100, Math.abs(cents) % 100);
    }
}
