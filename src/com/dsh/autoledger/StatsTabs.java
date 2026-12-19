package com.dsh.autoledger;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Owns chip styling only. The page keeps its scroll position and summary. */
final class StatsTabs {
    interface OnSelect { void select(int index); }
    private static final String[] LABELS = {"支出分类", "收入分类", "趋势"};
    private StatsTabs() {}

    static View create(Context context, int selected, final OnSelect listener) {
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Ui.pad(row, context, 0, 0, 0, 8);
        float scale = context.getResources().getDisplayMetrics().density;
        for (int i = 0; i < LABELS.length; i++) {
            final int index = i;
            TextView chip = Ui.tv(context, LABELS[i], 13, Ui.SUB, false);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(Math.round(48 * scale));
            Ui.pad(chip, context, 4, 4, 4, 4);
            style(chip, i == selected);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = lp.rightMargin = Math.round(2 * scale);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    if (view.isSelected()) return;
                    for (int n = 0; n < row.getChildCount(); n++) {
                        TextView item = (TextView) row.getChildAt(n);
                        if (item.isSelected() != (n == index)) style(item, n == index);
                    }
                    listener.select(index);
                }
            });
            row.addView(chip, lp);
        }
        return row;
    }

    private static void style(TextView chip, boolean selected) {
        chip.setSelected(selected);
        Ui.styleChip(chip, selected);
    }
}
