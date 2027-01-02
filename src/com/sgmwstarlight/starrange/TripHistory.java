package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 行程池（原 TripHistory 升级）：最近 1000 趟已完成行程（行驶 ≥1 km 才记）。
 * 每趟一行摘要：起止时间、总里程、纯电里程/净耗电、HEV 里程、仪表平均油耗；
 * v2 追加：起始月份（季节分层用）、起止精确 SOC、起止可用电量、附件电耗、本趟耗油。
 * 用途：行程记录、按「场景（市区/混合/高速）× 季节」的纯电电耗修正、后续燃油/SOH 的样本池。
 * 环形滚动：满 1000 条删除最旧一条。无 Android 依赖，状态只在采样线程访问。
 */
final class TripHistory {
    private static final int MAGIC = 0x53544801, VERSION = 2, MAX = 1000, OLD_MAX = 30;
    static final int CITY = 0, MIXED = 1, HIGHWAY = 2;
    static final int SPRING = 0, SUMMER = 1, AUTUMN = 2, WINTER = 3;
    /** 季节分层的衰减半衰期：180 天。老样本仍参与但权重每半年减半。 */
    static final double HALF_LIFE_DAYS = 180.0;
    /** 某场景×季节至少要有这么多纯电里程才单独出值，否则回退到全季节场景均值。 */
    static final double SEASON_MIN_KM = 8.0;

    static final class Trip {
        final long start, end;
        final double km, evKm, evKwh, hevKm, fuel;
        // v2 附加字段（未知为 NaN / 0）：月份 1..12、起止 SOC/可用电量、附件电耗 kWh、本趟耗油 L
        final int month;
        final double socStart, socEnd, availStart, availEnd, auxKwh, fuelL;

        Trip(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel) {
            this(start, end, km, evKm, evKwh, hevKm, fuel, 0,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        }

        Trip(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel,
             int month, double socStart, double socEnd, double availStart, double availEnd,
             double auxKwh, double fuelL) {
            this.start = start; this.end = end; this.km = km;
            this.evKm = evKm; this.evKwh = evKwh; this.hevKm = hevKm; this.fuel = fuel;
            this.month = month;
            this.socStart = socStart; this.socEnd = socEnd;
            this.availStart = availStart; this.availEnd = availEnd;
            this.auxKwh = auxKwh; this.fuelL = fuelL;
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

    /** 12、1、2 月=冬；3–5 春；6–8 夏；9–11 秋；0/非法=未知。 */
    static int seasonOfMonth(int month) {
        if (month < 1 || month > 12) return -1;
        return month == 12 || month <= 2 ? WINTER : month <= 5 ? SPRING : month <= 8 ? SUMMER : AUTUMN;
    }

    static int seasonOf(long timeMs) {
        if (timeMs <= 0) return -1;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(timeMs);
        return seasonOfMonth(c.get(Calendar.MONTH) + 1);
    }

    /** 本地月份 1..12；时间无效返回 0。 */
    static int monthOf(long timeMs) {
        if (timeMs <= 0) return 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(timeMs);
        return c.get(Calendar.MONTH) + 1;
    }

    /** 时间衰减权重：半衰期 180 天；未来时间按 1。 */
    static double decay(long time, long now) {
        if (now <= 0 || time >= now) return 1;
        return Math.pow(0.5, (now - time) / 86400000.0 / HALF_LIFE_DAYS);
    }

    private static boolean optional(double v, double lo, double hi) {
        return Double.isNaN(v) || (v >= lo && v <= hi);
    }

    private static boolean valid(Trip t) {
        return t.start > 0 && t.end >= t.start && t.km >= 1 && t.km < 2000
                && t.evKm >= 0 && t.evKm <= t.km + 1e-6 && t.hevKm >= 0 && t.hevKm <= t.km + 1e-6
                && (Double.isFinite(t.evKwh) || Double.isNaN(t.evKwh))
                && (Double.isNaN(t.fuel) || (t.fuel >= 0 && t.fuel <= 50))
                && t.month >= 0 && t.month <= 12
                && optional(t.socStart, 0, 100) && optional(t.socEnd, 0, 100)
                && optional(t.availStart, 0, 120) && optional(t.availEnd, 0, 120)
                && optional(t.auxKwh, -5, 60) && optional(t.fuelL, -1, 100);
    }

    void add(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel) {
        add(start, end, km, evKm, evKwh, hevKm, fuel, 0,
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
    }

    void add(long start, long end, double km, double evKm, double evKwh, double hevKm, double fuel,
             int month, double socStart, double socEnd, double availStart, double availEnd,
             double auxKwh, double fuelL) {
        Trip t = new Trip(start, end, km, evKm, evKwh, hevKm, fuel, month, socStart, socEnd,
                availStart, availEnd, auxKwh, fuelL);
        if (!valid(t)) return;
        trips.add(t);
        while (trips.size() > MAX) trips.remove(0);
    }

    int size() { return trips.size(); }

    /** 池内累计里程（展示「已学习 N 趟 · X km」用）。 */
    double totalKm() {
        double km = 0;
        for (Trip t : trips) km += t.km;
        return km;
    }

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

    /**
     * 某场景 × 当前季节的纯电电耗（按纯电里程 × 时间衰减加权）；样本不足时 NaN，调用方回退 scenarioRate。
     * 只统计带月份的新记录（旧数据与测试构造 month=0 不参与季节分层）。
     */
    double scenarioRateSeason(int scene, int season, long now) {
        if (season < 0) return Double.NaN;
        double rawKm = 0, km = 0, kwh = 0;
        for (Trip t : trips) {
            if (t.scene() != scene || t.month <= 0 || seasonOfMonth(t.month) != season
                    || !Double.isFinite(t.rate()) || t.evKm < 1) continue;
            double w = decay(t.end, now);
            rawKm += t.evKm;
            km += t.evKm * w;
            kwh += t.evKwh * w;
        }
        if (rawKm < SEASON_MIN_KM || km <= 0) return Double.NaN;
        double rate = 100 * kwh / km;
        return rate >= 3 && rate <= 100 ? rate : Double.NaN;
    }

    /** 某场景 × 季节的有效里程（时间衰减后），给修正权重 share = min(0.35, km/100) 用。 */
    double scenarioKmSeason(int scene, int season, long now) {
        if (season < 0) return 0;
        double km = 0;
        for (Trip t : trips) {
            if (t.scene() != scene || t.month <= 0 || seasonOfMonth(t.month) != season
                    || !Double.isFinite(t.rate()) || t.evKm < 1) continue;
            km += t.evKm * decay(t.end, now);
        }
        return km;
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
            out.writeInt(t.month);
            out.writeDouble(t.socStart);
            out.writeDouble(t.socEnd);
            out.writeDouble(t.availStart);
            out.writeDouble(t.availEnd);
            out.writeDouble(t.auxKwh);
            out.writeDouble(t.fuelL);
        }
    }

    static TripHistory read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad trip history");
        int version = in.readInt(), count = in.readInt();
        boolean old = version == 1;
        if ((!old && version != VERSION) || count < 0 || count > (old ? OLD_MAX : MAX))
            throw new IOException("bad trip history version");
        TripHistory h = new TripHistory();
        for (int i = 0; i < count; i++) {
            long start = in.readLong(), end = in.readLong();
            double km = in.readDouble(), evKm = in.readDouble(), evKwh = in.readDouble();
            double hevKm = in.readDouble(), fuel = in.readDouble();
            Trip t;
            if (old) {
                t = new Trip(start, end, km, evKm, evKwh, hevKm, fuel);
            } else {
                int month = in.readInt();
                double socStart = in.readDouble(), socEnd = in.readDouble();
                double avStart = in.readDouble(), avEnd = in.readDouble();
                double aux = in.readDouble(), fuelL = in.readDouble();
                t = new Trip(start, end, km, evKm, evKwh, hevKm, fuel, month,
                        socStart, socEnd, avStart, avEnd, aux, fuelL);
            }
            if (!valid(t)) throw new IOException("bad trip record");
            h.trips.add(t);
        }
        return h;
    }
}
