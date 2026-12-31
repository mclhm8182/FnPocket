package com.fnpocket.installer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

/**
 * 容量刻度文字：与 SeekBar 使用同一套坐标公式定位，保证每个档位文字的中心正对滑块停留的位置。
 *
 * SeekBar 画滑块时，中心 x = paddingLeft + (width - paddingLeft - paddingRight) * progress / max，
 * 所以这里按相同左右边距和相同比例摆放文字；不用 LinearLayout 等分格子（等分会让文字落在
 * 相邻两个滑块停靠点中间，出现“8 GB 文字偏右、滑块压在 4 与 8 之间”的错位）。
 */
public class TickLabelsView extends View {

    private static final int COLOR_SELECTED = Color.parseColor("#1D4ED8");
    private static final int COLOR_NORMAL = Color.parseColor("#6B7280");
    private static final int COLOR_DISABLED = Color.parseColor("#D1D5DB");

    private final String[] labels;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    private int edgeLeft;
    private int edgeRight;
    private int selected;
    private int maxUsable;

    public TickLabelsView(Context context, String[] labels) {
        super(context);
        this.labels = labels;
        this.density = context.getResources().getDisplayMetrics().density;
        // 档位多（大容量手机）时适当缩小字号，避免两端的刻度文字互相挤压或被裁切
        float sp = labels.length <= 5 ? 11f : (labels.length <= 7 ? 10f : 9f);
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp,
                context.getResources().getDisplayMetrics()));
        paint.setTextAlign(Paint.Align.CENTER);
    }

    /** 传入 SeekBar 实际的左右内边距，刻度按同样的轨道起止点摆放。 */
    public void setEdges(int left, int right) {
        edgeLeft = left;
        edgeRight = right;
        invalidate();
    }

    public void setState(int selectedIndex, int maxUsableIndex) {
        selected = selectedIndex;
        maxUsable = maxUsableIndex;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        Paint.FontMetrics fm = paint.getFontMetrics();
        int h = (int) Math.ceil(fm.descent - fm.ascent)
                + (int) (density * 6 + 0.5f)
                + getPaddingTop() + getPaddingBottom();
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int n = labels.length;
        if (n == 0) return;
        int avail = Math.max(0, getWidth() - edgeLeft - edgeRight);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = getPaddingTop() + density * 4 - fm.ascent;
        for (int i = 0; i < n; i++) {
            boolean on = i == selected;
            boolean usable = i <= maxUsable;
            paint.setColor(on ? COLOR_SELECTED : (usable ? COLOR_NORMAL : COLOR_DISABLED));
            paint.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            float cx = n == 1 ? getWidth() / 2f : edgeLeft + avail * i / (float) (n - 1);
            canvas.drawText(labels[i], cx, baseline, paint);
        }
    }
}
