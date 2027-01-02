package com.sgmwstarlight.starrange;

import java.util.Locale;

/** Immutable values for both modes so switching never waits for another vehicle sample. */
final class Reading {
    final String remaining, instrument, percent, avg, today, since;
    final String monthly, used, odometer, full, learned, longRate, cycles, available, rated;
    // 享境 PHEV 燃油读数：表显油耗 L/100km、表显燃油续航 km、油量 %、实测 HEV 油耗、预估燃油续航 km。
    // combined = 纯电预估 + 燃油（优先用预估，退化为表显）；纯电车型等于 remaining。
    final String fuel, fuelKm, fuelPct, fuelRate, fuelEst, combined;
    // 电池健康度（估算，百分比字符串）与“电池与充电”页需要读取的模型对象（未采样时为 null）。
    final String soh;
    final ChargeHistory chargeLog;
    final HealthEstimator healthLog;
    final FuelModel fuelLog;
    final ChargeCurve curve;
    final TripHistory tripLog;
    // 学习置信度与误差回执：行程池趟数/里程、纯电与燃油的「预测 vs 实际」平均绝对误差。
    final String learnedPoolKm, evError, fuelError;
    final int learnedTrips;
    // 充电实时页的当前读数（功率取绝对值、电流取绝对值显示，原符号在电池页说明）。
    final String chargePower, chargeCurrent, chargeVoltage;
    final boolean hybrid;
    final int soc;
    final boolean charging;
    // 顶部胶囊三条进度条用的百分比（0~100，未知为 -1）：
    // 纯电 = 纯电预估 ÷ 满电续航（按当前电耗）；燃油 = 燃油预估 ÷ 满油续航（按当前油耗）；
    // 综合 = 当前综合 ÷（满电续航 + 满油续航）。分母随电耗/油耗动态变化，不是官方 CLTC。
    final int evPercent, fuelPercent, combPercent;
    static final Reading MISSING = new Reading(null);

    private static String decimal(double x) {
        return Double.isFinite(x) ? String.format(Locale.US, "%.1f", x) : "—";
    }

    Reading(RangeModel m) {
        soc = m == null ? -1 : (int)Math.round(m.lastSoc);
        percent = m == null ? "—" : Integer.toString(soc);
        remaining = m == null ? "—" : Long.toString(Math.round(m.remainingKm()));
        instrument = m == null || !Double.isFinite(m.instrumentKm) ? "—" : Integer.toString((int)m.instrumentKm);
        charging = m != null && m.charging;
        avg = m == null ? "—" : decimal(m.average());
        today = m == null ? "—" : decimal(m.dailyKm);
        since = m == null ? "—" : decimal(m.sinceKm);
        monthly = m == null ? "—" : decimal(m.monthlyKm);
        used = m == null || !m.monthMeasured ? "—" : decimal(Math.max(0,m.monthlyKwh));
        odometer = m == null ? "—" : String.format(Locale.US, "%,.1f", m.lastOdo);
        full = m == null ? "—" : Long.toString(Math.round(m.fullKm()));
        learned = m == null ? "—" : decimal(m.history.distance());
        longRate = m == null ? "—" : decimal(m.history.average());
        cycles = m == null ? "—" : Integer.toString(m.cycles);
        available = m == null ? "—" : decimal(m.availableKwh);
        rated = m == null ? "—" : decimal(m.ratedKwh);
        fuel = m == null ? "—" : decimal(m.fuelAvg);
        fuelKm = m == null || !Double.isFinite(m.fuelKm) ? "—" : Long.toString(Math.round(m.fuelKm));
        fuelPct = m == null || !Double.isFinite(m.fuelPct) ? "—" : Integer.toString((int)Math.round(m.fuelPct));
        double est = m == null ? Double.NaN : m.fuelEstimateKm();
        fuelEst = Double.isFinite(est) ? Long.toString(Math.round(est)) : "—";
        fuelRate = m == null ? "—" : decimal(m.fuel.learnedRate());
        double sohValue = m == null ? Double.NaN : m.soh();
        soh = Double.isFinite(sohValue) ? Long.toString(Math.round(sohValue)) : "—";
        chargeLog = m == null ? null : m.charges;
        healthLog = m == null ? null : m.health;
        fuelLog = m == null ? null : m.fuel;
        curve = m == null ? null : m.curve;
        tripLog = m == null ? null : m.trips;
        learnedTrips = tripLog == null ? 0 : tripLog.size();
        learnedPoolKm = tripLog == null ? "—" : decimal(tripLog.totalKm());
        double evErr = m == null || m.trips == null ? Double.NaN : m.trips.evError(m.lastTime);
        evError = Double.isFinite(evErr) ? String.format(Locale.US, "±%.1f%%", evErr) : "—";
        double fuelErr = m == null || m.trips == null ? Double.NaN : m.trips.fuelError(m.lastTime);
        fuelError = Double.isFinite(fuelErr) ? String.format(Locale.US, "±%.1f%%", fuelErr) : "—";
        chargePower = m == null || !Double.isFinite(m.lastKw) ? "—" : decimal(Math.abs(m.lastKw));
        chargeCurrent = m == null || !Double.isFinite(m.lastAmp) ? "—" : decimal(Math.abs(m.lastAmp));
        chargeVoltage = m == null || !Double.isFinite(m.lastVolt) ? "—" : decimal(m.lastVolt);
        hybrid = m != null && (Double.isFinite(m.fuelAvg) || Double.isFinite(m.fuelKm) || Double.isFinite(m.fuelPct));
        double ev = m == null ? Double.NaN : m.remainingKm();
        double oil = Double.isFinite(est) ? est : m == null ? Double.NaN : m.fuelKm;
        combined = !Double.isFinite(ev) ? "—"
                : !Double.isFinite(oil) ? Long.toString(Math.round(ev))
                : Long.toString(Math.round(ev + oil));
        double fullEv = m == null ? Double.NaN : m.fullKm();
        double fullFuel = m == null ? Double.NaN : m.fuel.fullKm();
        evPercent = percent(ev, fullEv);
        fuelPercent = percent(oil, fullFuel);
        combPercent = percent(ev + oil, fullEv + fullFuel);
    }

    private static int percent(double value, double full) {
        if (!Double.isFinite(value) || !Double.isFinite(full) || full <= 0) return -1;
        long pct = Math.round(value / full * 100);
        return (int)Math.max(0, Math.min(100, pct));
    }

    // 混动车型的“预估”模式显示综合续航（纯电预估 + 预估燃油），“表显”模式显示仪表纯电续航。
    String distance(boolean cltc) { return cltc ? instrument : (hybrid ? combined : remaining); }
    static String title(boolean cltc, boolean hybrid) {
        if (hybrid) return cltc ? "表显续航" : "综合续航";
        return cltc ? "表显续航" : "预估续航";
    }
    static String message(boolean cltc, boolean hybrid) {
        if (hybrid) return cltc ? "将显示车辆仪表屏的表显纯电续航里程" : "将显示纯电预估加预估燃油续航的综合里程";
        return cltc ? "将显示车辆仪表屏续航里程" : "将根据车辆实时状态显示预估续航里程";
    }

    boolean matches(Reading other) {
        return other != null && soc == other.soc && charging == other.charging
                && hybrid == other.hybrid && fuel.equals(other.fuel) && fuelKm.equals(other.fuelKm)
                && fuelPct.equals(other.fuelPct) && fuelRate.equals(other.fuelRate)
                && fuelEst.equals(other.fuelEst) && soh.equals(other.soh)
                && remaining.equals(other.remaining)
                && combined.equals(other.combined)
                && chargePower.equals(other.chargePower) && chargeCurrent.equals(other.chargeCurrent)
                && chargeVoltage.equals(other.chargeVoltage)
                && learnedTrips == other.learnedTrips && learnedPoolKm.equals(other.learnedPoolKm)
                && evError.equals(other.evError) && fuelError.equals(other.fuelError)
                && evPercent == other.evPercent && fuelPercent == other.fuelPercent && combPercent == other.combPercent
                && avg.equals(other.avg) && today.equals(other.today) && since.equals(other.since)
                && instrument.equals(other.instrument);
    }
}
