package com.dsh.autoledger;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** UI 工具：2.0 蓝白配色、间距、圆角、按钮与金额格式。 */
public class Ui {

    // 颜色随主题切换（夜间 / 日间），所以不是 final，切换后重建界面即可生效
    public static int BG = 0xFFF3F7FF;
    public static int CARD = 0xFFFFFFFF;
    public static int CARD2 = 0xFFE6F1FF;
    public static int TEXT = 0xFF183653;
    public static int SUB = 0xFF5D7694;
    public static int HINT = 0xFF546D8A;
    public static int EXP = 0xFFC2525B;
    public static int INC = 0xFF2D8A6A;
    public static int ACC = 0xFF405497;
    public static int LINE = 0xFFDCE7F7;
    public static int PRIMARY = 0xFF405497;
    public static int ON_PRIMARY = 0xFFFFFFFF;
    public static int SELECTED = 0xFFE6F1FF;
    public static int GOLD = 0xFFEAB96F;
    public static int BLUE = 0xFF75A8E9;

    private static boolean dark = false;

    public static boolean isDark() {
        return dark;
    }

    /** 切换配色：夜间 / 日间。 */
    public static void applyTheme(boolean isDark) {
        dark = isDark;
        if (isDark) {
            BG = 0xFF10172D;
            CARD = 0xFF1C2849;
            CARD2 = 0xFF24385F;
            TEXT = 0xFFF4F7FF;
            SUB = 0xFFB1C3DE;
            HINT = 0xFF9CADC8;
            EXP = 0xFFFF8B8B;
            INC = 0xFF7ADFAC;
            ACC = 0xFF86D8FF;
            LINE = 0xFF2A3C61;
            PRIMARY = 0xFF405497;
            ON_PRIMARY = 0xFFFFFFFF;
            SELECTED = 0xFF24385F;
            GOLD = 0xFFEAB96F;
            BLUE = 0xFF75A8E9;
        } else {
            BG = 0xFFF3F7FF;
            CARD = 0xFFFFFFFF;
            CARD2 = 0xFFE6F1FF;
            TEXT = 0xFF183653;
            SUB = 0xFF5D7694;
            HINT = 0xFF546D8A;
            EXP = 0xFFC2525B;
            INC = 0xFF2D8A6A;
            ACC = 0xFF405497;
            LINE = 0xFFDCE7F7;
            PRIMARY = 0xFF405497;
            ON_PRIMARY = 0xFFFFFFFF;
            SELECTED = 0xFFE6F1FF;
            GOLD = 0xFFEAB96F;
            BLUE = 0xFF75A8E9;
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
        if (bold) t.setTypeface(null, Typeface.BOLD);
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

    public static GradientDrawable strokePx(Context c, int fill, int strokeColor, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        g.setStroke(Math.max(1, dp(c, 1)), strokeColor);
        return g;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(c, 1))));
        return v;
    }

    public static LinearLayout.LayoutParams mp(Context c, int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static void pad(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
    }

    /** 主按钮：靛蓝底、白字、足够大的触控区。 */
    public static TextView primaryButton(Context c, String s) {
        TextView t = tv(c, s, 15, ON_PRIMARY, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        Ui.pad(t, c, 16, 12, 16, 12);
        t.setBackground(round(c, PRIMARY, 14));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** 小号选中/未选中胶囊。 */
    public static void styleChip(TextView chip, boolean selected) {
        chip.setTextColor(selected ? ACC : SUB);
        chip.setBackground(selected ? round(chip.getContext(), SELECTED, 12)
                : stroke(chip.getContext(), 0x00000000, LINE, 12));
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
