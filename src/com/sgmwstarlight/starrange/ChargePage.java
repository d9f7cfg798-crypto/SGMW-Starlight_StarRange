package com.sgmwstarlight.starrange;

import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import static com.sgmwstarlight.starrange.MileageUi.*;

/**
 * 充电页面：充电时显示功率/电流/电压实时曲线与本次充电摘要；未充电时显示最近一次充电。
 * 数据来自 Reading（当前读数 / 进行中的充电会话 / 最近一次充电曲线快照）。
 */
final class ChargePage extends LinearLayout {
    private final MileageUi ui;
    private final TextView pill, sub;
    private final TextView[] values = new TextView[5], notes = new TextView[5];
    private final TextView sumHead, sumLine1, sumLine2;
    private ChargeChart powerChart, ampChart, voltChart;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dateTime = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);

    ChargePage(MileageUi ui) {
        super(ui.c);
        this.ui = ui;
        setOrientation(VERTICAL);

        LinearLayout header = ui.line(false);
        header.setPadding(6, 0, 8, 0);
        header.addView(ui.text("充电实时", 30, ui.ink, true), lp(WRAP, MATCH));
        ui.gap(header, 16, 1);
        pill = ui.text("未在充电", 21, ui.muted, true);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(18, 0, 18, 0);
        pill.setBackground(round(ui.soft, 20));
        header.addView(pill, lp(WRAP, 40));
        ui.gap(header, 14, 1);
        sub = ui.text("", 21, ui.muted, false);
        header.addView(sub, weighted(0, MATCH, 1));
        addView(header, lp(MATCH, 58));
        ui.gap(this, 1, 8);

        // ---- 5 个实时读数卡 ----
        LinearLayout kpis = ui.line(false);
        String[] labels = {"当前功率", "电池电流", "电池电压", "电量", "已充入"};
        String[] units = {"kW", "A", "V", "%", "kWh"};
        int[] colors = {ui.good, ui.blue, ui.brand, ui.ink, ui.warm};
        for (int i = 0; i < labels.length; i++) {
            if (i > 0) ui.gap(kpis, 14, 1);
            LinearLayout card = ui.line(true);
            card.setBackground(round(ui.sheet, 18));
            card.setPadding(18, 10, 16, 8);
            card.addView(ui.text(labels[i], 18, ui.muted, false), lp(MATCH, 24));
            LinearLayout row = ui.line(false);
            values[i] = ui.text("—", 34, colors[i], true);
            values[i].setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            row.addView(values[i], lp(WRAP, 44));
            ui.gap(row, 6, 1);
            TextView unit = ui.text(units[i], 18, ui.muted, false);
            row.addView(unit, lp(WRAP, 26));
            card.addView(row, lp(MATCH, 44));
            notes[i] = ui.text("", 16, ui.muted, false);
            card.addView(notes[i], lp(MATCH, 22));
            kpis.addView(card, weighted(0, MATCH, 1));
        }
        addView(kpis, lp(MATCH, 114));
        ui.gap(this, 1, 12);

        // ---- 曲线区：左边主图（功率 + 电量），右边上下两张小图（电流 / 电压）----
        LinearLayout charts = ui.line(false);
        LinearLayout mainCard = chartCard();
        LinearLayout mainHead = ui.line(false);
        mainHead.addView(ui.text("充电功率 & 电量曲线", 21, ui.ink, true), lp(WRAP, MATCH));
        ui.gap(mainHead, 14, 1);
        mainHead.addView(ui.text("绿色 = 功率 kW　蓝色 = 电量 %", 16, ui.muted, false), weighted(0, MATCH, 1));
        mainCard.addView(mainHead, lp(MATCH, 30));
        powerChart = new ChargeChart(ui);
        mainCard.addView(powerChart, weighted(MATCH, 0, 1));
        charts.addView(mainCard, weighted(0, MATCH, 1));
        ui.gap(charts, 14, 1);

        LinearLayout col = ui.line(true);
        col.addView(smallCard("电池电流（A）", ui.blue, 1), weighted(MATCH, 0, 1));
        ui.gap(col, 1, 12);
        col.addView(smallCard("电池电压（V）", ui.brand, 2), weighted(MATCH, 0, 1));
        charts.addView(col, lp(380, MATCH));
        addView(charts, lp(MATCH, 420));
        ui.gap(this, 1, 12);

        // ---- 底部：本次充电 / 最近一次充电摘要 ----
        LinearLayout summary = ui.line(true);
        summary.setBackground(round(ui.sheet, 18));
        summary.setPadding(24, 12, 24, 12);
        sumHead = ui.text("本次充电", 23, ui.ink, true);
        summary.addView(sumHead, lp(MATCH, 34));
        sumLine1 = ui.text("—", 23, ui.ink, false);
        summary.addView(sumLine1, lp(MATCH, 36));
        sumLine2 = ui.text("", 19, ui.muted, false);
        summary.addView(sumLine2, lp(MATCH, 28));
        addView(summary, lp(MATCH, WRAP));

        update(Reading.MISSING);
    }

    private LinearLayout chartCard() {
        LinearLayout card = ui.line(true);
        card.setBackground(round(ui.sheet, 18));
        card.setPadding(18, 10, 16, 8);
        return card;
    }

    /** 右侧小图卡：which=1 电流 / 2 电压；图表在构造后由 update() 绑定。 */
    private LinearLayout smallCard(String title, int color, int which) {
        LinearLayout card = chartCard();
        card.addView(ui.text(title, 20, ui.ink, true), lp(MATCH, 28));
        ChargeChart chart = new ChargeChart(ui);
        if (which == 1) ampChart = chart;
        else voltChart = chart;
        card.addView(chart, weighted(MATCH, 0, 1));
        return card;
    }

    private static void text(TextView v, String s) {
        if (!s.contentEquals(v.getText())) v.setText(s);
    }

    private static void text(TextView v, String s, int color) {
        text(v, s);
        if (v.getCurrentTextColor() != color) v.setTextColor(color);
    }

    private static String dec(double x) {
        return Double.isFinite(x) ? String.format(Locale.US, "%.1f", x) : "—";
    }

    private static double parse(String s) {
        try { return Double.parseDouble(s); } catch (RuntimeException e) { return Double.NaN; }
    }

    private static String pct(double v) { return Double.isFinite(v) ? Long.toString(Math.round(v)) + "%" : "—"; }

    void update(Reading r) {
        ChargeHistory ch = r.chargeLog;
        boolean charging = r.charging;
        ChargeHistory.Charge live = charging && ch != null
                ? ch.live(System.currentTimeMillis(), r.soc, parse(r.available), parse(r.instrument)) : null;

        if (charging) {
            boolean fast = live != null && live.fast;
            text(pill, fast ? "正在充电 · 快充" : "正在充电", ui.brand);
            if (live != null) {
                text(sub, String.format(Locale.US, "开始 %s · 已充 %s 分钟",
                        clock.format(new Date(live.start)), live.minutes() >= 1 ? Long.toString(Math.round(live.minutes())) : "0"));
            } else {
                text(sub, "正在充电中");
            }
        } else {
            text(pill, "未在充电", ui.muted);
            text(sub, "插枪后自动显示实时曲线");
        }

        // ---- KPI 五卡 ----
        if (charging) {
            text(values[0], r.chargePower);
            text(notes[0], live != null && Double.isFinite(live.peakKw) && live.peakKw > 0
                    ? "峰值 " + dec(live.peakKw) + " kW" : "实时功率");
            text(values[1], r.chargeCurrent);
            text(notes[1], "充电为负，取绝对值显示");
            text(values[2], r.chargeVoltage);
            text(notes[2], "电池包母线电压");
        } else {
            text(values[0], "—"); text(notes[0], "未在充电");
            text(values[1], "—"); text(notes[1], "未在充电");
            text(values[2], "—"); text(notes[2], "未在充电");
        }
        text(values[3], r.percent);
        text(notes[3], "可用 " + r.available + " kWh");
        ChargeHistory.Charge last = ch == null ? null : ch.last();
        ChargeHistory.Charge shown = live != null ? live : last;
        if (shown != null && Double.isFinite(shown.bmsKwh())) {
            text(values[4], dec(shown.bmsKwh()));
            text(notes[4], pct(shown.socStart) + " → " + pct(shown.socEnd)
                    + (Double.isFinite(shown.kmAdded()) ? " · 表显 +" + dec(shown.kmAdded()) + " km" : ""));
        } else {
            text(values[4], "—"); text(notes[4], charging ? "充电中" : "未在充电");
        }

        // ---- 曲线 ----
        ChargeCurve.Snap snap = r.curve == null ? null : r.curve.snap();
        powerChart.show(ChargeChart.POWER, snap);
        ampChart.show(ChargeChart.CURRENT, snap);
        voltChart.show(ChargeChart.VOLTAGE, snap);

        // ---- 摘要 ----
        double rated = parse(r.rated);
        if (live != null) {
            text(sumHead, "本次充电");
            text(sumLine1, String.format(Locale.US, "开始 %s · %s → %s · BMS +%s kWh · 平均 %s kW",
                    clock.format(new Date(live.start)), pct(live.socStart), pct(live.socEnd),
                    dec(live.bmsKwh()), dec(live.avgKw())));
            text(sumLine2, compare(live, rated));
        } else if (last != null) {
            text(sumHead, "最近一次充电");
            String when = last.complete()
                    ? dateTime.format(new Date(last.start)) + " – " + clock.format(new Date(last.end))
                    : "开始时间未记录（休眠期间完成）";
            text(sumLine1, String.format(Locale.US, "%s · %s → %s · %s · %s · 平均 %s kW",
                    when, pct(last.socStart), pct(last.socEnd), (last.fast ? "快充" : "慢充"),
                    "+" + dec(last.bmsKwh()) + " kWh", dec(last.avgKw())));
            text(sumLine2, compare(last, rated));
        } else {
            text(sumHead, "充电记录");
            text(sumLine1, "暂无充电记录");
            text(sumLine2, "插枪充电后自动记录起止时间、充入电量与 1 秒曲线");
        }
    }

    private static String compare(ChargeHistory.Charge c, double rated) {
        return String.format(Locale.US,
                "BMS %s · App积分 %s · SOC推算 %s · 表显 +%s km · 每度 %s km · 桩端≈%s kWh（估算）",
                dec(c.bmsKwh()), dec(c.intKwh), dec(c.socKwh(rated)), dec(c.kmAdded()),
                dec(c.kmPerKwh()), dec(c.wallKwh()));
    }
}
