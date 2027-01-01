package com.sgmwstarlight.starrange;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.function.Consumer;

/** Pixel geometry matches the 1920 x 1080, 160 dpi F511C launcher. */
final class GaugeView extends FrameLayout {
    static final int WIDTH = 300, HEIGHT = 48, CARD_WIDTH = 400;
    static final int CARD_HEIGHT = 271, CARD_WITH_HINT = 310;
    private static final int MODE_TOP = 198, MODE_HEIGHT = 54, MODE_INSET = 20;
    private static final int MODE_WIDTH = (CARD_WIDTH - 2 * MODE_INSET) / 2;
    // 享境 PHEV 在详情卡里多出「实测油耗」「纯电续航」「预估燃油」「表显燃油」四行，卡片相应加高 4 行。
    private static final int ROW = 60;

    static int cardHeight(boolean hint, boolean fuel) {
        return (hint ? CARD_WITH_HINT : CARD_HEIGHT) + (fuel ? 4 * ROW : 0);
    }
    static final int PULSE_MS = 2400;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Path path = new Path();
    private final RectF bounds = new RectF();
    private final Rect glyphs = new Rect();
    private final boolean card;
    private Reading r = Reading.MISSING;
    private boolean night, cltc;
    private TextView instrumentOption, estimateOption;
    private Consumer<Boolean> onSelect;
    private int ink, secondary;
    private long pulseStart;
    private boolean capsule, opaque;
    private final Matrix sweepPosition = new Matrix();
    private final Path capsulePath = new Path();
    private LinearGradient sweep;

    GaugeView(Context c, boolean card) {
        super(c);
        this.card = card;
        setWillNotDraw(false);
        setClickable(true);
        setSoundEffectsEnabled(false);
        if (card) {
            instrumentOption = option(true, MODE_INSET);
            estimateOption = option(false, MODE_INSET + MODE_WIDTH);
        }
    }

    // Separate child buttons consume their own taps. The rest of the card
    // keeps its normal click action, including accessibility activation.
    private TextView option(boolean instrument, int left) {
        TextView button = new TextView(getContext());
        button.setText(Reading.title(instrument, false));
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
        button.setSoundEffectsEnabled(false);
        button.setOnClickListener(v -> { if (onSelect != null) onSelect.accept(instrument); });
        LayoutParams layout = new LayoutParams(MODE_WIDTH, MODE_HEIGHT);
        layout.leftMargin = left;
        layout.topMargin = MODE_TOP;
        addView(button, layout);
        return button;
    }

    void onModeSelected(Consumer<Boolean> listener) { onSelect = listener; }

    private void styleOption(TextView option, boolean selected) {
        option.setSelected(selected);
        option.setTextColor(selected ? ink : secondary);
        option.setTypeface(selected ? MEDIUM : Typeface.DEFAULT);
    }

    private static void placeOption(TextView option, int left, int top) {
        LayoutParams lp = (LayoutParams) option.getLayoutParams();
        if (lp.leftMargin == left && lp.topMargin == top) return;
        lp.leftMargin = left;
        lp.topMargin = top;
        option.setLayoutParams(lp);
    }

    boolean isCapsule() { return capsule; }

    void setSolidBackground(boolean value) {
        if (opaque == value) return;
        opaque = value;
        invalidate();
    }

    void setCapsule(boolean value) {
        if (card || capsule == value) return;
        capsule = value;
        pulseStart = SystemClock.uptimeMillis();
        invalidate();
    }

    void update(Reading reading, boolean lightText, boolean instrument) {
        if (!card && reading.charging && !r.charging) pulseStart = SystemClock.uptimeMillis();
        r = reading;
        cltc = instrument;
        if (night != lightText) sweep = null;
        night = lightText;
        ink = lightText ? 0xffffffff : 0xff172333;
        secondary = lightText ? 0xccebf3fd : 0xca24364a;
        if (card) {
            styleOption(instrumentOption, cltc);
            styleOption(estimateOption, !cltc);
            // 混动车型的两种模式叫「纯电续航 / 综合续航」，燃油信号第一次到达时要换标签。
            String left = Reading.title(true, r.hybrid), right = Reading.title(false, r.hybrid);
            if (!instrumentOption.getText().equals(left)) instrumentOption.setText(left);
            if (!estimateOption.getText().equals(right)) estimateOption.setText(right);
            // 切换按钮是子 View，位置要跟着行数走：享境多四行时整体下移。
            int top = MODE_TOP + (r.hybrid ? 4 * ROW : 0);
            placeOption(instrumentOption, MODE_INSET, top);
            placeOption(estimateOption, MODE_INSET + MODE_WIDTH, top);
        }
        setContentDescription(card
                ? "打开续航及里程。近期电耗 " + r.avg + " 千瓦时每百公里，"
                  + (r.hybrid ? "实测油耗 " + r.fuelRate + " 升每百公里，纯电续航 " + r.remaining
                          + " 公里，预估燃油续航 " + r.fuelEst + " 公里，表显燃油续航 " + r.fuelKm
                          + " 公里，油量 " + r.fuelPct + "%，" : "")
                  + "当日里程 " + r.today + " 公里，自上次充电后里程 " + r.since + " 公里"
                : Reading.title(cltc, r.hybrid) + " " + r.distance(cltc) + " 公里，电量 " + r.percent + "%");
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        paintFrame(c, SystemClock.uptimeMillis() - pulseStart);
        if (!card && r.charging && isAttachedToWindow() && isShown()) postInvalidateDelayed(40);
    }

    void paintFrame(Canvas c, long elapsed) {
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        // The window still needs transparent corners. Lay a solid 300 x 48
        // silhouette under both styles, including their antialiased borders,
        // progress fill and charging animation.
        if (opaque && !card) {
            fill(night ? 0xff1c2c40 : 0xfff9fbfd);
            c.drawRoundRect(0, 0, getWidth(), getHeight(), 24, 24, p);
        }
        if (card) drawDetails(c);
        else if (capsule) drawCapsule(c, elapsed);
        else drawGauge(c, elapsed);
    }

    private void fill(int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
    }

    private void line(int color, float width) {
        p.setStyle(Paint.Style.STROKE);
        p.setColor(color);
        p.setStrokeWidth(width);
    }

    // All text aligned optically by the centers of the digits and CJK glyphs.
    private float label(Canvas c, String text, float x, float center, float size, int color,
                        boolean medium, boolean right) {
        fill(color);
        p.setTypeface(medium ? MEDIUM : Typeface.DEFAULT);
        p.setTextSize(size);
        p.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);
        c.drawText(text, x, center - (p.ascent() + p.descent()) / 2, p);
        return p.measureText(text);
    }

    private void glass(Canvas c, float radius) {
        if (card) {
            int background = night ? 0xf2223042 : 0xf5f8fafd;
            fill(opaque ? background | 0xff000000 : background);
        } else fill(night ? 0x75122235 : 0x65ffffff);
        bounds.set(0.5f, 0.5f, getWidth() - 0.5f, getHeight() - 0.5f);
        c.drawRoundRect(bounds, radius, radius, p);
        line(night ? 0x29ffffff : 0x52ffffff, 1);
        c.drawRoundRect(bounds, radius, radius, p);
        if (isPressed()) {
            fill(night ? 0x1fffffff : 0x17001020);
            c.drawRoundRect(bounds, radius, radius, p);
        }
    }

    private int accent() {
        if (r.soc < 5) return night ? 0xfaff6868 : 0xf2e9373e;
        if (r.soc <= 20) return night ? 0xfaffe060 : 0xf5f7b800;
        return night ? 0xe637e6a2 : 0xe200ae70;
    }

    private int chargingColor(long elapsed) {
        int from = night ? Color.WHITE : 0xff596474;
        int green = night ? 0xff37e6a2 : 0xff00ae70;
        double t = 0.5 - 0.5 * Math.cos(2 * Math.PI * (elapsed % PULSE_MS) / PULSE_MS);
        return Color.rgb(blend(Color.red(from), Color.red(green), t),
                blend(Color.green(from), Color.green(green), t),
                blend(Color.blue(from), Color.blue(green), t));
    }

    private static int blend(int a, int b, double t) {
        return (int)Math.round(a + (b - a) * t);
    }

    private int capsuleColor() {
        if (r.soc < 5) return night ? 0xdeaa3249 : 0xbdfa6064;
        if (r.soc <= 20) return night ? 0xdb95620c : 0xd2ffc343;
        return night ? 0xec17a978 : 0xb72edb99;
    }

    // The outside is a fixed pill. A straight fill boundary gives the actual SOC,
    // including at 1% and 99%. The moving highlight never changes that boundary.
    private void drawCapsule(Canvas c, long elapsed) {
        float w = getWidth(), h = getHeight(), radius = h / 2;
        bounds.set(0.5f,0.5f,w-0.5f,h-0.5f);
        capsulePath.rewind();
        capsulePath.addRoundRect(bounds,radius,radius,Path.Direction.CW);
        fill(night ? 0xba122235 : 0xbff5f9fd);
        c.drawPath(capsulePath,p);
        float edge = w * Math.max(0, r.soc) / 100f;
        c.save();
        c.clipPath(capsulePath);
        if (edge > 0) {
            fill(capsuleColor());
            c.drawRect(0,0,edge,h,p);
        }
        if (r.charging) {
            if (sweep == null) {
                sweep = new LinearGradient(0,0,150,0,
                        new int[]{0x0000e195, night ? 0x6748eba7 : 0x4a48eba7,
                                night ? 0x83acffda : 0xb4f6fff9, 0x0000e195},
                        new float[]{0,0.38f,0.65f,1}, Shader.TileMode.CLAMP);
            }
            float phase = (elapsed % PULSE_MS) / (float) PULSE_MS;
            sweepPosition.setTranslate((w + 150) * phase - 150, 0);
            sweep.setLocalMatrix(sweepPosition);
            fill(Color.WHITE);
            p.setShader(sweep);
            c.drawRect(0,0,w,h,p);
            p.setShader(null);
        }
        if (isPressed()) c.drawColor(night ? 0x20ffffff : 0x15001020);
        c.restore();
        line(night ? 0x29ffffff : 0x59ffffff,1);
        c.drawPath(capsulePath,p);
        symbol(c,30,24,0,ink);
        float n = label(c,r.distance(cltc),53,23.5f,26,ink,true,false);
        label(c,"km",57+n,26,19,ink,true,false);
        float percent = label(c,"%",w-21,25.5f,18,ink,true,true);
        label(c,r.percent,w-23-percent,23.5f,26,ink,true,true);
    }

    private void drawGauge(Canvas c, long elapsed) {
        glass(c, 23.5f);
        symbol(c, 30, 24, 0, r.charging ? chargingColor(elapsed) : ink);
        float start = 55, end = 213;
        String title = Reading.title(cltc, r.hybrid);
        fill(ink);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(14);
        p.getTextBounds(title, 0, title.length(), glyphs);
        // Align actual ink to the bar's left edge and to the arc's top at y=11.
        c.drawText(title, start - glyphs.left, 11 - glyphs.top, p);
        p.setTypeface(MEDIUM);
        p.setTextSize(16);
        p.getTextBounds("km", 0, 2, glyphs);
        float kmLeft = end - glyphs.right;
        c.drawText("km", kmLeft, 18.5f - (p.ascent() + p.descent()) / 2, p);
        label(c, r.distance(cltc), kmLeft - 4, 16.5f, 22, ink, true, true);

        fill(night ? 0x40ffffff : 0x32203143);
        c.drawRoundRect(start, 32.5f, end, 38.5f, 3, 3, p);
        if (r.soc > 0) {
            fill(accent());
            c.drawRoundRect(start, 32.5f, start + Math.max(2, (end - start) * r.soc / 100f), 38.5f, 3, 3, p);
        }
        float size = r.soc == 100 ? 22 : 25;
        p.setTypeface(MEDIUM);
        p.setTextSize(size);
        float digits = p.measureText(r.percent);
        p.setTextSize(17);
        float right = 254 + (digits + 1 + p.measureText("%")) / 2;
        float percentW = label(c, "%", right, 25, 17, ink, true, true);
        label(c, r.percent, right - percentW - 1, 23.5f, size, ink, true, true);
    }

    private void drawDetails(Canvas c) {
        glass(c, 24);
        boolean fuel = r.hybrid;
        int rows = fuel ? 7 : 3;
        int modeTop = MODE_TOP + (rows - 3) * ROW;
        int separator = night ? 0x23ffffff : 0x170f263f;
        line(separator, 1);
        for (int i = 1; i < rows; i++) {
            float y = 69.5f + (i - 1) * ROW;
            c.drawLine(24, y, getWidth() - 24, y, p);
        }
        int y = 40;
        symbol(c, 36, y, 0, ink);
        label(c, "近期电耗", 62, y, 20, ink, false, false);
        value(c, r.avg, "kWh/100km", y);
        if (fuel) {
            y += ROW;
            symbol(c, 36, y, 3, ink);
            label(c, "实测油耗", 62, y, 20, ink, false, false);
            value(c, r.fuelRate, "L/100km", y);
            y += ROW;
            symbol(c, 36, y, 0, ink);
            label(c, "纯电续航", 62, y, 20, ink, false, false);
            value(c, r.remaining, "km", y);
            y += ROW;
            symbol(c, 36, y, 4, ink);
            label(c, "预估燃油", 62, y, 20, ink, false, false);
            value(c, r.fuelEst, "km", y);
            y += ROW;
            symbol(c, 36, y, 3, ink);
            label(c, "表显燃油", 62, y, 20, ink, false, false);
            value(c, r.fuelKm, "km", y);
        }
        y += ROW;
        symbol(c, 36, y, 1, ink);
        label(c, "当日里程", 62, y, 20, ink, false, false);
        value(c, r.today, "km", y);
        y += ROW;
        symbol(c, 36, y, 2, ink);
        label(c, "自上次充电后里程", 62, y, 20, ink, false, false);
        value(c, r.since, "km", y);

        fill(night ? 0x66091322 : 0x1412243a);
        c.drawRoundRect(MODE_INSET, modeTop, CARD_WIDTH - MODE_INSET,
                modeTop + MODE_HEIGHT, 27, 27, p);
        int x = MODE_INSET + (cltc ? 0 : MODE_WIDTH);
        fill(night ? 0xff40536b : 0xffffffff);
        c.drawRoundRect(x + 4, modeTop + 4, x + MODE_WIDTH - 4, modeTop + MODE_HEIGHT - 4, 23, 23, p);
        if (getHeight() == cardHeight(true, fuel)) {
            String text = Reading.message(cltc, fuel);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(17);
            label(c, text, (getWidth() - p.measureText(text)) / 2, modeTop + 82, 17, secondary, false, false);
        }
    }

    private void value(Canvas c, String n, String units, float y) {
        float x = getWidth() - 24;
        float unitWidth = label(c, units, x, y + 3, 16, secondary, false, true);
        label(c, n, x - unitWidth - 8, y, 27, ink, true, true);
    }

    private void symbol(Canvas c, float x, float y, int id, int color) {
        c.save();
        c.translate(x, y);
        line(color, 2.2f);
        if (id == 0) {
            bounds.set(-12, -11.5f, 12, 12.5f);
            c.drawArc(bounds, 137, 266, false, p);
            path.reset();
            path.moveTo(2, -7); path.lineTo(-5.5f, 2);
            path.lineTo(-1, 2); path.lineTo(-3, 10);
            path.lineTo(6, -1); path.lineTo(1, -1); path.close();
            fill(color);
            c.drawPath(path, p);
        } else if (id == 1) {
            c.drawRoundRect(-10, -9, 10, 10, 4, 4, p);
            c.drawLine(-5, -11.5f, -5, -6, p);
            c.drawLine(5, -11.5f, 5, -6, p);
            c.drawLine(-10, -2.5f, 10, -2.5f, p);
            fill(color);
            c.drawCircle(-4.5f, 3.5f, 1.45f, p);
            c.drawCircle(0.5f, 3.5f, 1.45f, p);
        } else if (id == 3) {
            // 加油机：机身 + 显示窗 + 油枪软管
            c.drawRoundRect(-10, -9, 2, 11, 3, 3, p);
            c.drawRoundRect(-7, -6, 0, -1, 1.5f, 1.5f, p);
            c.drawLine(-7, 4, 0, 4, p);
            path.reset();
            path.moveTo(2, -3); path.lineTo(8, -3); path.lineTo(8, 5);
            path.cubicTo(8, 9, 6, 11, 3, 11);
            c.drawPath(path, p);
        } else if (id == 4) {
            // 续航：透视道路（两边线向远处收拢 + 中间虚线）
            c.drawLine(-9, 11, -1, -10, p);
            c.drawLine(9, 11, 1, -10, p);
            c.drawLine(-1.5f, 5, -0.5f, 1.5f, p);
            c.drawLine(1.5f, 5, 0.5f, 1.5f, p);
        } else {
            c.drawLine(-4, -11, -4, -5, p); c.drawLine(4, -11, 4, -5, p);
            c.drawLine(-9, -5, 9, -5, p);
            path.reset();
            path.moveTo(-7, -5); path.lineTo(-7, -1);
            path.cubicTo(-7, 8, 7, 8, 7, -1); path.lineTo(7, -5);
            c.drawPath(path, p);
            c.drawLine(0, 6, 0, 11, p);
        }
        c.restore();
    }
}
