package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 已完成行程的汇总（最近 30 条）：起止时间、总里程、纯电行驶里程与净耗电、HEV 里程、
 * 结束时仪表平均油耗。只统计行驶段，不含充电。
 * 用途：行程记录（诊断可查）与按场景（市区 / 混合 / 高速）的小权重电耗修正。
 * 无 Android 依赖，状态只在采样线程访问。
 */
final class TripHistory {
    private static final int MAGIC = 0x53544801, VERSION = 1, MAX = 30;
    static final int CITY = 0, MIXED = 1, HIGHWAY = 2;

    static final class Trip {
        final long start, end;
        final double km, evKm, evKwh, hevKm, fuel;

        Trip(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel) {
            this.start = start; this.end = end; this.km = km;
            this.evKm = evKm; this.evKwh = evKwh; this.hevKm = hevKm; this.fuel = fuel;
        }

        double rate() { return evKm >= 1 && Double.isFinite(evKwh) ? 100 * evKwh / evKm : Double.NaN; }

        double speed() {
            double hours = (end - start) / 3600000.0;
            return hours > 0.02 ? km / hours : Double.NaN;
        }

        int scene() { return TripHistory.scene(speed()); }
    }

    private final List<Trip> trips = new ArrayList<>();

    static int scene(double kmh) {
        if (!Double.isFinite(kmh)) return MIXED;
        return kmh < 35 ? CITY : kmh >= 70 ? HIGHWAY : MIXED;
    }

    private static boolean valid(Trip t) {
        return t.start > 0 && t.end >= t.start && t.km >= 1 && t.km < 2000
                && t.evKm >= 0 && t.evKm <= t.km + 1e-6 && t.hevKm >= 0 && t.hevKm <= t.km + 1e-6
                && (Double.isFinite(t.evKwh) || Double.isNaN(t.evKwh))
                && (Double.isNaN(t.fuel) || (t.fuel >= 0 && t.fuel <= 50));
    }

    void add(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel) {
        Trip t = new Trip(start, end, km, evKm, evKwh, hevKm, fuel);
        if (!valid(t)) return;
        trips.add(t);
        while (trips.size() > MAX) trips.remove(0);
    }

    int size() { return trips.size(); }

    /** 最近一条已完成行程，没有时为 null。 */
    Trip last() { return trips.isEmpty() ? null : trips.get(trips.size() - 1); }

    /** 某场景下已记录的纯电里程（用于给修正权重封顶）。 */
    double scenarioKm(int scene) {
        double km = 0;
        for (Trip t : trips) {
            if (t.scene() == scene && Double.isFinite(t.rate()) && t.evKm >= 1) km += t.evKm;
        }
        return km;
    }

    /** 某场景下近若干次行程的纯电电耗均值（按纯电里程加权），证据不足时为 NaN。 */
    double scenarioRate(int scene) {
        double km = 0, kwh = 0;
        for (Trip t : trips) {
            if (t.scene() == scene && Double.isFinite(t.rate()) && t.evKm >= 1) {
                km += t.evKm;
                kwh += t.evKwh;
            }
        }
        if (km < 5) return Double.NaN;
        double rate = 100 * kwh / km;
        return rate >= 3 && rate <= 100 ? rate : Double.NaN;
    }

    void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(trips.size());
        for (Trip t : trips) {
            out.writeLong(t.start);
            out.writeLong(t.end);
            out.writeDouble(t.km);
            out.writeDouble(t.evKm);
            out.writeDouble(t.evKwh);
            out.writeDouble(t.hevKm);
            out.writeDouble(t.fuel);
        }
    }

    static TripHistory read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad trip history");
        int version = in.readInt(), count = in.readInt();
        if (version != VERSION || count < 0 || count > MAX) throw new IOException("bad trip history version");
        TripHistory h = new TripHistory();
        for (int i = 0; i < count; i++) {
            long start = in.readLong(), end = in.readLong();
            double km = in.readDouble(), evKm = in.readDouble(), evKwh = in.readDouble();
            double hevKm = in.readDouble(), fuel = in.readDouble();
            Trip t = new Trip(start, end, km, evKm, evKwh, hevKm, fuel);
            if (!valid(t)) throw new IOException("bad trip record");
            h.trips.add(t);
        }
        return h;
    }
}
