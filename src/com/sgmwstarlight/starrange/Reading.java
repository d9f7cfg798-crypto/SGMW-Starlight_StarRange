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
    final boolean hybrid;
    final int soc;
    final boolean charging;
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
        hybrid = m != null && (Double.isFinite(m.fuelAvg) || Double.isFinite(m.fuelKm) || Double.isFinite(m.fuelPct));
        double ev = m == null ? Double.NaN : m.remainingKm();
        double oil = Double.isFinite(est) ? est : m == null ? Double.NaN : m.fuelKm;
        combined = !Double.isFinite(ev) ? "—"
                : !Double.isFinite(oil) ? Long.toString(Math.round(ev))
                : Long.toString(Math.round(ev + oil));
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
                && avg.equals(other.avg) && today.equals(other.today) && since.equals(other.since)
                && instrument.equals(other.instrument);
    }
}
