package com.sgmwstarlight.starrange;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import static com.sgmwstarlight.starrange.MileageUi.*;

/** 电池与充电：健康度估算、最近一次充电对比、充电记录与燃油续航估算。 */
final class BatteryPage extends LinearLayout {
    private final MileageUi ui;
    private final TextView sohValue, sohNote, capNote;
    private final LinearLayout fuelCard;
    private final TextView fuelValue, fuelNote, fuelScene;
    private final TextView poolNote;
    private final TextView chargeBadge, chargeEmpty, chargeTitle, chargeCompare;
    private final TextView chargeLive;
    private final TextView historyHead, historyList;
    private final SimpleDateFormat dateTime = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat day = new SimpleDateFormat("M月d日", Locale.CHINA);

    BatteryPage(MileageUi ui) {
        super(ui.c);
        this.ui = ui;
        setOrientation(VERTICAL);
        LinearLayout header = ui.line(false);
        header.setPadding(6, 0, 8, 0);
        header.addView(ui.text("电池与充电", 30, ui.ink, true), lp(WRAP, MATCH));
        addView(header, lp(MATCH, 58));
        ui.gap(this, 1, 6);

        ScrollView scroll = new ScrollView(ui.c);
        scroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout content = ui.line(true);
        content.setPadding(0, 0, 6, 12);
        scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        addView(scroll, weighted(MATCH, 0, 1));

        LinearLayout topRow = ui.line(false);
        // ---- 电池健康度 ----
        LinearLayout sohCard = card();
        head(sohCard, BATTERY, ui.brand, "电池健康度（估算）");
        sohValue = ui.text("—", 66, ui.ink, false);
        sohValue.setTypeface(NUMBER);
        sohCard.addView(sohValue, lp(WRAP, 78));
        sohNote = ui.text("", 21, ui.muted, false);
        sohCard.addView(sohNote, lp(MATCH, 32));
        capNote = ui.text("", 21, ui.muted, false);
        sohCard.addView(capNote, lp(MATCH, 32));
        topRow.addView(sohCard, weighted(0, WRAP, 1));

        // ---- 燃油续航估算（仅混动）----
        fuelCard = card();
        fuelCard.setPadding(30, 18, 30, 18);
        ui.gap(topRow, 18, 1);
        head(fuelCard, FUEL, ui.warm, "燃油续航估算");
        fuelValue = ui.text("—", 58, ui.ink, false);
        fuelValue.setTypeface(NUMBER);
        fuelCard.addView(fuelValue, lp(WRAP, 68));
        fuelNote = ui.text("", 21, ui.muted, false);
        fuelCard.addView(fuelNote, lp(MATCH, 32));
        fuelScene = ui.text("", 21, ui.muted, false);
        fuelCard.addView(fuelScene, lp(MATCH, 32));
        topRow.addView(fuelCard, weighted(0, WRAP, 1));
        content.addView(topRow, lp(MATCH, WRAP));
        ui.gap(content, 1, 10);
        // 学习置信度与误差回执（行程池 1000 趟）：一行说明现在学了多少、预测准不准。
        poolNote = ui.text("", 20, ui.muted, false);
        poolNote.setPadding(6, 0, 6, 0);
        content.addView(poolNote, lp(MATCH, 30));
        ui.gap(content, 1, 10);

        // ---- 最近一次充电 ----
        LinearLayout chargeCard = card();
        LinearLayout ch = head(chargeCard, CHARGED, ui.good, "最近一次充电");
        chargeBadge = ui.text("", 21, ui.good, false);
        ch.addView(chargeBadge, lp(WRAP, MATCH));
        // 正在充电时的实时一行（拔枪后隐藏，本次结束会落到下面的最近一次充电）
        chargeLive = ui.text("", 23, ui.brand, true);
        chargeLive.setVisibility(GONE);
        chargeCard.addView(chargeLive, lp(MATCH, 40));
        chargeEmpty = ui.text("插枪充电后自动记录起止时间、充入电量与续航变化", 22, ui.muted, false);
        chargeCard.addView(chargeEmpty, lp(MATCH, 46));
        chargeTitle = ui.text("", 26, ui.ink, false);
        chargeCard.addView(chargeTitle, lp(MATCH, 40));
        chargeCompare = ui.text("", 20, ui.muted, false);
        chargeCard.addView(chargeCompare, lp(MATCH, 32));
        content.addView(chargeCard, lp(MATCH, WRAP));
        ui.gap(content, 1, 16);

        // ---- 充电记录列表 ----
        LinearLayout historyCard = card();
        LinearLayout hh = head(historyCard, HISTORY, ui.blue, "充电记录");
        historyHead = ui.text("", 21, ui.muted, false);
        hh.addView(historyHead, lp(WRAP, MATCH));
        historyList = new TextView(ui.c);
        historyList.setIncludeFontPadding(false);
        historyList.setSingleLine(false);
        historyList.setTextColor(ui.ink);
        historyList.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 22);
        historyList.setLineSpacing(16, 1f);
        historyList.setPadding(0, 6, 0, 6);
        historyCard.addView(historyList, lp(MATCH, WRAP));
        content.addView(historyCard, lp(MATCH, WRAP));

        update(Reading.MISSING);
    }

    private LinearLayout card() {
        LinearLayout body = ui.line(true);
        body.setBackground(round(ui.sheet, 20));
        body.setPadding(30, 18, 30, 18);
        return body;
    }

    private LinearLayout head(LinearLayout card, int glyph, int color, String title) {
        LinearLayout h = ui.line(false);
        h.addView(ui.mark(glyph, color), lp(28, 28));
        ui.gap(h, 14, 1);
        h.addView(ui.text(title, 24, ui.ink, false), weighted(0, MATCH, 1));
        card.addView(h, lp(MATCH, 44));
        return h;
    }

    private static void text(TextView v, String s) {
        if (!s.contentEquals(v.getText())) v.setText(s);
    }

    private static String dec(double x) {
        return Double.isFinite(x) ? String.format(Locale.US, "%.1f", x) : "—";
    }

    void update(Reading r) {
        HealthEstimator he = r.healthLog;
        if (he == null || !he.ready()) {
            text(sohValue, "—");
            sohValue.setTextColor(ui.muted);
            text(sohNote, "待标定");
            text(capNote, "完成一次 ≥30% 的充电或行驶后自动计算");
        } else {
            text(sohValue, r.soh + "%");
            double soh = he.soh(parse(r.rated));
            sohValue.setTextColor(soh >= 90 ? ui.good : soh >= 80 ? ui.above : 0xffe9373e);
            text(sohNote, String.format(Locale.US, "满电可用 %s / 额定 %s kWh", dec(he.capacity()), r.rated));
            text(capNote, "样本 " + he.size() + " 次" + seasons(he) + " · 最近标定 "
                    + day.format(new Date(he.latest())));
        }

        FuelModel fm = r.fuelLog;
        if (!r.hybrid || fm == null) {
            fuelCard.setVisibility(GONE);
        } else {
            fuelCard.setVisibility(VISIBLE);
            text(fuelValue, "—".equals(r.fuelEst) ? "学习中" : r.fuelEst + " km");
            double litres = fm.litres();
            boolean learned = Double.isFinite(fm.learnedRate());
            text(fuelNote, String.format(Locale.US, "剩余油量 %s L · 实测油耗 %s · 表显燃油 %s km",
                    dec(litres), learned ? dec(fm.learnedRate()) + " L/100km" : "学习中（先用 4.8）", r.fuelKm));
            text(fuelScene, String.format(Locale.US, "累计 HEV %s km · 样本 %d 次 · 场景 市区 %s / 混合 %s / 高速 %s",
                    dec(fm.totalHevKm()), fm.samples(), scene(fm, TripHistory.CITY), scene(fm, TripHistory.MIXED),
                    scene(fm, TripHistory.HIGHWAY)));
        }

        // 学习置信度：行程池趟数/里程 + 纯电/燃油误差回执（没有样本显示「学习中」）
        String evReceipt = "—".equals(r.evError) ? "待积累" : r.evError;
        String fuelReceipt = "—".equals(r.fuelError) ? "待积累" : r.fuelError;
        text(poolNote, String.format(Locale.US, "已学习 %d 趟 · %s km · 纯电误差 %s · 燃油误差 %s",
                r.learnedTrips, r.learnedPoolKm, evReceipt, fuelReceipt));

        ChargeHistory ch = r.chargeLog;
        ChargeHistory.Charge live = r.charging && ch != null
                ? ch.live(System.currentTimeMillis(), r.soc, parse(r.available), parse(r.instrument)) : null;
        if (live == null) {
            chargeLive.setVisibility(GONE);
        } else {
            chargeLive.setVisibility(VISIBLE);
            String span = live.socEnd > live.socStart
                    ? String.format(Locale.US, "%d%% → %d%%（+%d%%）", Math.round(live.socStart),
                            Math.round(live.socEnd), Math.round(live.socEnd - live.socStart))
                    : String.format(Locale.US, "%d%%", Math.round(live.socEnd));
            text(chargeLive, String.format(Locale.US, "正在充电中 · 开始 %s · %s · 已充 +%s kWh · 平均 %s kW",
                    clock.format(new Date(live.start)), span, dec(live.bmsKwh()), dec(live.avgKw())));
        }
        ChargeHistory.Charge c = ch == null ? null : ch.last();
        if (c == null) {
            chargeEmpty.setVisibility(live == null ? VISIBLE : GONE);
            chargeTitle.setVisibility(GONE);
            chargeCompare.setVisibility(GONE);
            text(chargeBadge, "");
        } else {
            chargeEmpty.setVisibility(GONE);
            chargeTitle.setVisibility(VISIBLE);
            chargeCompare.setVisibility(VISIBLE);
            String when = c.complete()
                    ? dateTime.format(new Date(c.start)) + "–" + clock.format(new Date(c.end))
                    : "开始时间未记录（休眠期间完成）";
            text(chargeTitle, String.format(Locale.US, "%s · %d%% → %d%% · +%s kWh",
                    when, (int)Math.round(c.socStart), (int)Math.round(c.socEnd), dec(c.bmsKwh())));
            double rated = parse(r.rated);
            text(chargeCompare, String.format(Locale.US,
                    "BMS %s · App积分 %s · SOC推算 %s · 表显 +%s km · 每度 %s km · 桩端≈%s kWh（估算）",
                    dec(c.bmsKwh()), dec(c.intKwh), dec(c.socKwh(rated)), dec(c.kmAdded()),
                    dec(c.kmPerKwh()), dec(c.wallKwh())));
            text(chargeBadge, (c.fast ? "快充" : "慢充") + " · 平均 " + dec(c.avgKw()) + " kW");
        }

        if (ch == null || ch.size() == 0) {
            text(historyHead, "");
            text(historyList, "暂无充电记录");
        } else {
            text(historyHead, String.format(Locale.US, "共 %d 次 · 累计 %s kWh", ch.size(), dec(ch.totalKwh())));
            StringBuilder s = new StringBuilder();
            int rows = Math.min(8, ch.size());
            for (int i = 0; i < rows; i++) {
                ChargeHistory.Charge x = ch.at(i);
                if (i > 0) s.append('\n');
                String when = x.complete()
                        ? dateTime.format(new Date(x.start)) + " – " + clock.format(new Date(x.end))
                        : day.format(new Date(x.end)) + "（休眠）";
                String time = x.complete() ? String.format(Locale.US, "%.0f 分钟", x.minutes()) : "—";
                s.append(String.format(Locale.US, "%s   %d%% → %d%%   +%s kWh   %s   %s",
                        when, (int)Math.round(x.socStart), (int)Math.round(x.socEnd), dec(x.bmsKwh()), time,
                        x.fast ? "快充" : "慢充"));
            }
            if (ch.size() > rows) s.append("\n仅显示最近 ").append(rows).append(" 次");
            text(historyList, s.toString());
        }
    }

    /** 样本覆盖的季节（用月份推导；没有车外温度信号）：如「（冬/春）」。 */
    private static String seasons(HealthEstimator he) {
        int mask = he.seasonMask();
        if (mask == 0) return "";
        String[] names = {"春", "夏", "秋", "冬"};
        StringBuilder b = new StringBuilder("（");
        for (int i = 0; i < 4; i++) {
            if ((mask & (1 << i)) == 0) continue;
            if (b.length() > 1) b.append('/');
            b.append(names[i]);
        }
        return b.append('）').toString();
    }

    private static String scene(FuelModel fm, int scene) {
        double v = fm.sceneRate(scene);
        return Double.isFinite(v) ? dec(v) : "—";
    }

    private static double parse(String s) {
        try { return Double.parseDouble(s); } catch (RuntimeException e) { return Double.NaN; }
    }
}
