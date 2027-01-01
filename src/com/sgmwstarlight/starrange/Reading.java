package com.sgmwstarlight.starrange;

import java.util.Locale;

/** Immutable values for both modes so switching never waits for another vehicle sample. */
final class Reading {
    final String remaining, instrument, percent, avg, today, since;
    final String monthly, used, odometer, full, learned, longRate, cycles, available, rated;
    // 享境 PHEV 仪表燃油读数：平均油耗 L/100km、燃油续航 km、油量 %。星光纯电都为 “—”。
    // combined = 纯电预估 + 燃油续航（综合续航，纯电车型等于 remaining）。
    final String fuel, fuelKm, fuelPct, combined;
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
        hybrid = m != null && (Double.isFinite(m.fuelAvg) || Double.isFinite(m.fuelKm) || Double.isFinite(m.fuelPct));
        double ev = m == null ? Double.NaN : m.remainingKm(), oil = m == null ? Double.NaN : m.fuelKm;
        combined = !Double.isFinite(ev) ? "—"
                : !Double.isFinite(oil) ? Long.toString(Math.round(ev))
                : Long.toString(Math.round(ev + oil));
    }

    // 混动车型的“预估”模式显示综合续航（纯电预估 + 燃油续航）；“CLTC”模式显示仪表纯电续航。
    String distance(boolean cltc) { return cltc ? instrument : (hybrid ? combined : remaining); }
    static String title(boolean cltc, boolean hybrid) {
        if (hybrid) return cltc ? "纯电续航" : "综合续航";
        return cltc ? "CLTC续航" : "预估续航";
    }
    static String message(boolean cltc, boolean hybrid) {
        if (hybrid) return cltc ? "将显示车辆仪表屏的纯电续航里程" : "将显示纯电预估加燃油续航的综合里程";
        return cltc ? "将显示车辆仪表屏续航里程" : "将根据车辆实时状态显示预估续航里程";
    }

    boolean matches(Reading other) {
        return other != null && soc == other.soc && charging == other.charging
                && hybrid == other.hybrid && fuel.equals(other.fuel) && fuelKm.equals(other.fuelKm)
                && fuelPct.equals(other.fuelPct) && remaining.equals(other.remaining)
                && combined.equals(other.combined)
                && avg.equals(other.avg) && today.equals(other.today) && since.equals(other.since)
                && instrument.equals(other.instrument);
    }
}
