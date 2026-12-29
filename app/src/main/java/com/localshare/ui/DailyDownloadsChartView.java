package com.localshare.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import com.localshare.R;
import com.localshare.server.ServerRuntime;

import java.util.ArrayList;
import java.util.List;

/** Downloads per day as bars. Today is drawn in the accent colour. */
public class DailyDownloadsChartView extends View {
    private static final int MIN_SCALE = 5;
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<ServerRuntime.DayStat> stats = new ArrayList<>();

    public DailyDownloadsChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12, getResources().getDisplayMetrics()));
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setStats(List<ServerRuntime.DayStat> list) {
        stats = list;
        StringBuilder description = new StringBuilder("Downloads per day.");
        for (ServerRuntime.DayStat day : list) description.append(' ').append(day.dayName).append(' ').append(day.downloadCount).append('.');
        setContentDescription(description);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (stats.isEmpty()) return;
        float dp = getResources().getDisplayMetrics().density;
        float labelHeight = textPaint.getTextSize() + 8 * dp;
        float baseline = getHeight() - labelHeight;
        int max = MIN_SCALE;
        for (ServerRuntime.DayStat day : stats) max = Math.max(max, day.downloadCount);
        float slot = (float) getWidth() / stats.size();
        float barWidth = Math.min(28 * dp, slot * 0.6f);
        for (int i = 0; i < stats.size(); i++) {
            ServerRuntime.DayStat day = stats.get(i);
            boolean today = i == stats.size() - 1;
            float center = slot * (i + 0.5f);
            float height = Math.max(3 * dp, (baseline - labelHeight) * day.downloadCount / max);
            barPaint.setColor(getContext().getColor(day.downloadCount == 0 ? R.color.outline : today ? R.color.primary : R.color.text_muted));
            canvas.drawRoundRect(center - barWidth / 2, baseline - height, center + barWidth / 2, baseline, 3 * dp, 3 * dp, barPaint);
            textPaint.setColor(getContext().getColor(R.color.text));
            if (day.downloadCount > 0) canvas.drawText(String.valueOf(day.downloadCount), center, baseline - height - 4 * dp, textPaint);
            textPaint.setColor(getContext().getColor(today ? R.color.text : R.color.text_muted));
            canvas.drawText(today ? "Today" : day.dayName, center, getHeight() - 3 * dp, textPaint);
        }
    }
}
