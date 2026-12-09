package com.solfege.master;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public class MusicStaffView extends View {
    private Paint linePaint;
    private Paint notePaint;
    private Paint clefPaint;
    private Paint labelPaint;

    private List<Integer> notesToDraw = new ArrayList<>();
    private boolean showNoteNames = true;
    private String clefSymbol = "𝄞";

    public MusicStaffView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setColor(Color.parseColor("#D9C98E"));
        linePaint.setStrokeWidth(3f);

        notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        notePaint.setColor(Color.parseColor("#2F6B4F"));
        notePaint.setStyle(Paint.Style.FILL);

        clefPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        clefPaint.setColor(Color.parseColor("#E08A1E"));
        clefPaint.setTextSize(130f);

        labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        labelPaint.setColor(Color.parseColor("#8A7A4A"));
        labelPaint.setTextSize(28f);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        notesToDraw.add(4);
    }

    public void setNotes(List<Integer> notes, boolean showNames, String clef) {
        this.notesToDraw = new ArrayList<>(notes);
        this.showNoteNames = showNames;
        this.clefSymbol = clef;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        float startX = 40f;
        float endX = width - 40f;
        float lineSpacing = 24f;
        float topLineY = (height / 2f) - (2 * lineSpacing);

        for (int i = 0; i < 5; i++) {
            float y = topLineY + (i * lineSpacing);
            canvas.drawLine(startX, y, endX, y, linePaint);
        }

        canvas.drawText(clefSymbol, startX + 10f, topLineY + (3.6f * lineSpacing), clefPaint);

        if (notesToDraw == null || notesToDraw.isEmpty()) return;

        float usableWidth = (endX - (startX + 140f));
        float stepX = usableWidth / (notesToDraw.size() + 1);
        String[] names = {"Do", "Ré", "Mi", "Fa", "Sol", "La", "Si"};

        float bottomLineY = topLineY + (4 * lineSpacing);
        float halfStepY = lineSpacing / 2f;

        boolean bass = "𝄢".equals(clefSymbol);
        for (int i = 0; i < notesToDraw.size(); i++) {
            int noteIdx = notesToDraw.get(i);
            // Position en demi-interlignes depuis la ligne du bas.
            // Clé de Sol : ligne du bas = Mi4 (Do4 = -2). Clé de Fa : ligne du bas = Sol2 (Do3 = +3).
            int pos = bass ? noteIdx + 3 : noteIdx - 2;
            float cx = startX + 130f + ((i + 1) * stepX);
            float cy = bottomLineY - (pos * halfStepY);

            for (int l = -2; l >= pos; l -= 2) {
                float ly = bottomLineY - (l * halfStepY);
                canvas.drawLine(cx - 24f, ly, cx + 24f, ly, linePaint);
            }
            for (int l = 10; l <= pos; l += 2) {
                float ly = bottomLineY - (l * halfStepY);
                canvas.drawLine(cx - 24f, ly, cx + 24f, ly, linePaint);
            }

            canvas.save();
            canvas.rotate(-20f, cx, cy);
            canvas.drawOval(cx - 15f, cy - 10f, cx + 15f, cy + 10f, notePaint);
            canvas.restore();

            if (pos < 4) {
                canvas.drawLine(cx + 13f, cy, cx + 13f, cy - 55f, notePaint);
            } else {
                canvas.drawLine(cx - 13f, cy, cx - 13f, cy + 55f, notePaint);
            }

            if (showNoteNames && noteIdx >= 0 && noteIdx < names.length) {
                canvas.drawText(names[noteIdx], cx, height - 15f, labelPaint);
            }
        }
    }
}
