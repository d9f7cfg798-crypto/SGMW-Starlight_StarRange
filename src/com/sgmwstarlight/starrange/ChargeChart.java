package com.sgmwstarlight.starrange;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 充电实时页的曲线图：主图功率+SOC 双轴，小图电流 / 电压单轴。数据来自 ChargeCurve 快照。 */
final class ChargeChart extends View {
    static final int POWER = 0, CURRENT = 1, VOLTAGE = 2;
    private final MileageUi ui;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path(), area = new Path();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private int mode = POWER;
    private ChargeCurve.Snap snap;
    private String empty = "插枪充电后自动记录 1 秒曲线";

    ChargeChart(MileageUi ui) {
        super(ui.c);
        this.ui = ui;
        p.setTypeface(Typeface.DEFAULT);
    }

    /** 换了曲线或点数变化时重绘；同一快照重复调用直接跳过。 */
    void show(int mode, ChargeCurve.Snap s) {
        if (this.mode == mode && this.snap == s) return;
        this.mode = mode;
        this.snap = s;
        invalidate();
    }

    private void label(Canvas c, String text, float x, float y, float size, int color, Paint.Align align) {
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.DEFAULT);
        p.setColor(color);
        p.setTextSize(size);
        p.setTextAlign(align);
        c.drawText(text, x, y, p);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (snap == null || snap.n < 2) {
            label(c, empty, w / 2, h / 2 + 6, 20, ui.muted, Paint.Align.CENTER);
            return;
        }
        boolean dual = mode == POWER;
        float l = mode == POWER ? 48 : 42, r = dual ? 44 : 18, t = 12, b = 26;
        float x0 = l, x1 = w - r, y0 = t, y1 = h - b;
        float dur = Math.max(60f, snap.sec[snap.n - 1]);

        // 取值与量程
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        float smin = Float.MAX_VALUE, smax = -Float.MAX_VALUE;
        for (int i = 0; i < snap.n; i++) {
            float v = value(i);
            if (!Float.isNaN(v)) { min = Math.min(min, v); max = Math.max(max, v); }
            if (dual && !Float.isNaN(snap.soc[i])) {
                smin = Math.min(smin, snap.soc[i]);
                smax = Math.max(smax, snap.soc[i]);
            }
        }
        if (min == Float.MAX_VALUE) { min = 0; max = 1; }
        float lo, hi;
        if (mode == POWER) { lo = 0; hi = Math.max(5, nice(max)); }
        else if (mode == CURRENT) { lo = 0; hi = Math.max(10, nice(max)); }
        else {
            lo = (float)Math.floor((min - 8) / 10) * 10;
            hi = (float)Math.ceil((max + 8) / 10) * 10;
            if (hi - lo < 20) { hi += 10; lo -= 10; }
        }
        float slo = 0, shi = 100;
        if (dual) {
            slo = Math.max(0, (float)Math.floor((smin - 3) / 10) * 10);
            shi = Math.min(100, (float)Math.ceil((smax + 2) / 10) * 10);
            if (shi - slo < 20) { shi = Math.min(100, slo + 20); slo = Math.max(0, shi - 20); }
        }

        // 横向网格与纵轴刻度（左轴 4 档；双轴时右轴按同一水平线标 SOC）
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        for (int i = 0; i <= 4; i++) {
            float y = y1 - (y1 - y0) * i / 4f;
            p.setColor(ui.grid);
            c.drawLine(x0, y, x1, y, p);
            label(c, String.format(Locale.US, "%.0f", lo + (hi - lo) * i / 4f), x0 - 8, y + 4.5f, 13, ui.muted, Paint.Align.RIGHT);
            if (dual) {
                label(c, String.format(Locale.US, "%.0f", slo + (shi - slo) * i / 4f), x1 + 8, y + 4.5f, 13, ui.muted, Paint.Align.LEFT);
            }
        }
        // 时间刻度（开始时间 + 4 等分）
        if (snap.start > 0) {
            for (int i = 0; i <= 4; i++) {
                float x = x0 + (x1 - x0) * i / 4f;
                String s = clock.format(new Date(snap.start + (long)(dur * i / 4f * 1000)));
                label(c, s, x, y1 + 18, 13, ui.muted, Paint.Align.CENTER);
            }
        }

        // 主系列
        int color = mode == VOLTAGE ? ui.brand : mode == CURRENT ? ui.blue : ui.good;
        path.reset();
        area.reset();
        boolean started = false;
        int step = Math.max(1, snap.n / 700);
        float lastX = x0, lastY = y1;
        for (int i = 0; i < snap.n; i += step) {
            float v = value(i);
            if (Float.isNaN(v)) { started = false; continue; }
            float x = x0 + (x1 - x0) * Math.min(1, snap.sec[i] / dur);
            float y = y1 - (y1 - y0) * (v - lo) / (hi - lo);
            if (!started) {
                path.moveTo(x, y);
                area.moveTo(x, y1); area.lineTo(x, y);
                started = true;
            } else {
                path.lineTo(x, y);
                area.lineTo(x, y);
            }
            lastX = x; lastY = y;
        }
        // 收尾补上最后一点（步长跳过时更准）
        if (step > 1) {
            float v = value(snap.n - 1);
            if (!Float.isNaN(v) && started) {
                float x = x0 + (x1 - x0) * Math.min(1, snap.sec[snap.n - 1] / dur);
                float y = y1 - (y1 - y0) * (v - lo) / (hi - lo);
                path.lineTo(x, y); area.lineTo(x, y);
                lastX = x; lastY = y;
            }
        }
        if (mode == POWER) {
            area.lineTo(lastX, y1); area.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(ui.good);
            p.setAlpha(0x26);
            c.drawPath(area, p);
            p.setAlpha(255);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(mode == POWER ? 3.2f : 2.6f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        c.drawPath(path, p);

        // 主图第二系列：SOC（虚线蓝）
        if (dual) {
            path.reset();
            started = false;
            for (int i = 0; i < snap.n; i += step) {
                float v = snap.soc[i];
                if (Float.isNaN(v)) { started = false; continue; }
                float x = x0 + (x1 - x0) * Math.min(1, snap.sec[i] / dur);
                float y = y1 - (y1 - y0) * (v - slo) / (shi - slo);
                if (!started) { path.moveTo(x, y); started = true; } else path.lineTo(x, y);
            }
            if (step > 1 && started) {
                float v = snap.soc[snap.n - 1];
                if (!Float.isNaN(v)) {
                    path.lineTo(x0 + (x1 - x0) * Math.min(1, snap.sec[snap.n - 1] / dur),
                            y1 - (y1 - y0) * (v - slo) / (shi - slo));
                }
            }
            p.setStrokeWidth(2.4f);
            p.setColor(ui.blue);
            c.drawPath(path, p);
        }
        // 末端圆点
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawCircle(lastX, lastY, 4f, p);
    }

    private float value(int i) {
        if (mode == POWER) {
            float v = snap.kw[i];
            return Float.isNaN(v) ? Float.NaN : Math.abs(v);
        }
        return mode == CURRENT ? (Float.isNaN(snap.amp[i]) ? Float.NaN : Math.abs(snap.amp[i])) : snap.volt[i];
    }

    private static float nice(float max) {
        if (max <= 10) return (float)Math.ceil(max);
        if (max <= 50) return (float)Math.ceil(max / 5) * 5;
        return (float)Math.ceil(max / 10) * 10;
    }
}
