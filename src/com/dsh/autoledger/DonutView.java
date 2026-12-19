package com.dsh.autoledger;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** 分类占比环形图。只画分段环，中心文字由外部叠放。 */
public class DonutView extends View {

    private long[] values = new long[0];
    private int[] colors = new int[0];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public DonutView(Context c) {
        super(c);
        paint.setStyle(Paint.Style.STROKE);
    }

    public void setData(long[] values, int[] colors) {
        this.values = values == null ? new long[0] : values;
        this.colors = colors == null ? new int[0] : colors;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float size = Math.min(w, h);
        float stroke = size * 0.17f;
        float r = (size - stroke) / 2f;
        rect.set((w - size) / 2f + stroke / 2f, (h - size) / 2f + stroke / 2f,
                (w + size) / 2f - stroke / 2f, (h + size) / 2f - stroke / 2f);
        paint.setStrokeWidth(stroke);
        paint.setStrokeCap(Paint.Cap.BUTT);

        paint.setColor(Ui.LINE);
        canvas.drawCircle(w / 2f, h / 2f, r, paint);

        long total = 0;
        for (long v : values) if (v > 0) total += v;
        if (total <= 0) return;
        float start = -90f;
        for (int i = 0; i < values.length; i++) {
            if (values[i] <= 0) continue;
            float sweep = 360f * values[i] / total;
            paint.setColor(colors.length == 0 ? Ui.BLUE : colors[i % colors.length]);
            float gap = values.length > 1 && sweep > 2.2f ? 1.2f : 0f;
            canvas.drawArc(rect, start + gap / 2f, sweep - gap, false, paint);
            start += sweep;
        }
    }
}
