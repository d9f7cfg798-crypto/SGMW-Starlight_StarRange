package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 充电会话记录：最近 30 次，含 BMS 充入电量、App 积分、SOC 推算与仪表续航增量。
 * 无 Android 依赖；状态只在采样线程访问。进行中的会话不持久化，车机休眠后由
 * RangeModel 的 missedCharge 重建为“开始时间未知”的记录。
 */
final class ChargeHistory {
    private static final int MAGIC = 0x53434801, VERSION = 1, MAX = 30;
    /** 油箱容量 53 L：厂家参数，不是车机信号（享境 PHEV）。 */
    static final double TANK_L = 53;
    /** 充电桩端估算效率（车机拿不到桩端电量，按常见值估算并注明）。 */
    static final double SLOW_EFFICIENCY = 0.88, FAST_EFFICIENCY = 0.93;
    static final double FAST_KW = 20;

    static final class Charge {
        final long start, end;          // start=0：开始时间未记录（车机休眠期间完成）
        final double socStart, socEnd;   // 0..100（优先 0.1% 原始 SOC）
        final double availStart, availEnd; // BMS 可用电量 kWh（无效为 NaN）
        final double intKwh;             // App 按功率积分，NaN 表示未记录
        final double peakKw;             // 峰值功率 kW，NaN 表示未记录
        final double kmStart, kmEnd;     // 仪表纯电续航 km（无效为 NaN）
        final boolean fast;

        Charge(long start, long end, double socStart, double socEnd, double availStart, double availEnd,
               double intKwh, double peakKw, double kmStart, double kmEnd, boolean fast) {
            this.start = start; this.end = end;
            this.socStart = socStart; this.socEnd = socEnd;
            this.availStart = availStart; this.availEnd = availEnd;
            this.intKwh = intKwh; this.peakKw = peakKw;
            this.kmStart = kmStart; this.kmEnd = kmEnd; this.fast = fast;
        }

        /** BMS 电量差（主口径），无效时为 NaN。 */
        double bmsKwh() {
            return Double.isFinite(availStart) && Double.isFinite(availEnd)
                    ? Math.max(0, availEnd - availStart) : Double.NaN;
        }

        /** 按 SOC 差与额定容量推算，额定无效或 SOC 无效时为 NaN。 */
        double socKwh(double rated) {
            if (!(rated > 0) || !Double.isFinite(socStart) || !Double.isFinite(socEnd)) return Double.NaN;
            return Math.max(0, socEnd - socStart) / 100 * rated;
        }

        double minutes() { return start > 0 && end >= start ? (end - start) / 60000.0 : Double.NaN; }

        /** 平均功率（BMS 电量 ÷ 时长），时长或电量无效时为 NaN。 */
        double avgKw() {
            double m = minutes(), kwh = bmsKwh();
            return Double.isFinite(m) && m >= 1 && Double.isFinite(kwh) ? kwh / (m / 60) : Double.NaN;
        }

        /** 仪表纯电续航增量，无效时为 NaN。 */
        double kmAdded() {
            return Double.isFinite(kmStart) && Double.isFinite(kmEnd) ? Math.max(0, kmEnd - kmStart) : Double.NaN;
        }

        /** 每充入 1 kWh 增加的表显续航 km。 */
        double kmPerKwh() {
            double km = kmAdded(), kwh = bmsKwh();
            return Double.isFinite(km) && kwh > 0.2 ? km / kwh : Double.NaN;
        }

        /** 桩端估算（含充电损耗），仅作估算标注。 */
        double wallKwh() {
            double kwh = bmsKwh();
            if (!Double.isFinite(kwh)) return Double.NaN;
            return kwh / (fast ? FAST_EFFICIENCY : SLOW_EFFICIENCY);
        }

        boolean complete() { return start > 0; }
    }

    private final List<Charge> list = new ArrayList<>();
    // 进行中的会话（不持久化）
    private boolean open;
    private long beginTime, lastAt;
    private double beginSoc, beginAvail, beginKm, beginInt, beginPeak;
    private long sampledCount;

    void begin(long time, double soc, double avail, double km, double kw) {
        open = true;
        beginTime = lastAt = time;
        beginSoc = soc; beginAvail = avail; beginKm = km;
        beginInt = 0;
        beginPeak = Double.isFinite(kw) && kw < 0 ? -kw : 0;
        sampledCount = 0;
    }

    void extend(long time, double soc, double avail, double km, double kw) {
        if (!open) return;
        long dt = time - lastAt;
        if (dt > 0 && dt <= 600000) {
            if (Double.isFinite(kw) && kw < 0) beginInt += -kw * dt / 3600000.0;
            if (Double.isFinite(kw) && -kw > beginPeak) beginPeak = -kw;
        }
        if (Double.isFinite(kw)) sampledCount++;
        lastAt = time;
    }

    /** 结束进行中的充电并写入记录；充入太少或时间太短则不记，返回 null。 */
    Charge finish(long time, double soc, double avail, double km) {
        if (!open) return null;
        open = false;
        double deltaSoc = Double.isFinite(beginSoc) && Double.isFinite(soc) ? soc - beginSoc : 0;
        double deltaKwh = Double.isFinite(beginAvail) && Double.isFinite(avail) ? avail - beginAvail : Double.NaN;
        boolean real = deltaSoc >= 0.5 || (Double.isFinite(deltaKwh) && deltaKwh >= 0.2)
                || time - beginTime >= 60000;
        if (!real) return null;
        double intKwh = sampledCount > 0 ? beginInt : Double.NaN;
        double peak = sampledCount > 0 ? beginPeak : Double.NaN;
        Charge c = new Charge(beginTime, time, beginSoc, soc, beginAvail, avail, intKwh, peak,
                beginKm, km, Double.isFinite(peak) && peak > FAST_KW);
        add(c);
        return c;
    }

    /** 休眠期间完成的充电：凭前后读数重建，开始时间未知。 */
    Charge rebuild(long endTime, double socStart, double availStart, double kmStart,
                   double socEnd, double availEnd, double kmEnd) {
        if (!(Double.isFinite(socStart) && Double.isFinite(socEnd)) || socEnd - socStart < 2) return null;
        Charge c = new Charge(0, endTime, socStart, socEnd, availStart, availEnd,
                Double.NaN, Double.NaN, kmStart, kmEnd, false);
        add(c);
        return c;
    }

    private void add(Charge c) {
        list.add(c);
        while (list.size() > MAX) list.remove(0);
    }

    /** 最近一条完整记录的开始时间；没有完整记录返回 -1。 */
    long lastCompleteStart() {
        long latest = -1;
        for (Charge c : list) if (c.complete() && c.start > latest) latest = c.start;
        return latest;
    }

    boolean active() { return open; }

    /** 进行中的充电会话快照（用于界面显示「正在充电」）；没有进行中的会话返回 null。 */
    Charge live(long now, double socNow, double availNow, double kmNow) {
        if (!open) return null;
        double intKwh = sampledCount > 0 ? beginInt : Double.NaN;
        double peak = sampledCount > 0 ? beginPeak : Double.NaN;
        return new Charge(beginTime, now, beginSoc, socNow, beginAvail, availNow, intKwh, peak,
                beginKm, kmNow, Double.isFinite(peak) && peak > FAST_KW);
    }

    int size() { return list.size(); }
    Charge last() { return list.isEmpty() ? null : list.get(list.size() - 1); }

    /** 第 i 近的记录（0 = 最近）。 */
    Charge at(int index) { return index >= 0 && index < list.size() ? list.get(list.size() - 1 - index) : null; }

    double totalKwh() {
        double sum = 0;
        for (Charge c : list) if (Double.isFinite(c.bmsKwh())) sum += c.bmsKwh();
        return sum;
    }

    /**
     * 删除历史误判记录：休眠重建（无开始时间）且起点为脏 0（SOC 0 或可用电量 0）。
     * 2027-01-01/02 两条由关机全 0 帧触发的假记录即属此类，升级后清理一次。
     */
    int dropBogus() {
        int before = list.size();
        List<Charge> keep = new ArrayList<>();
        for (Charge c : list) {
            boolean bogus = !c.complete() && (!(c.socStart > 0.5) || !(c.availStart > 0.05));
            if (!bogus) keep.add(c);
        }
        if (keep.size() != before) {
            list.clear();
            list.addAll(keep);
        }
        return before - list.size();
    }

    void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(list.size());
        for (Charge c : list) {
            out.writeLong(c.start);
            out.writeLong(c.end);
            out.writeDouble(c.socStart);
            out.writeDouble(c.socEnd);
            out.writeDouble(c.availStart);
            out.writeDouble(c.availEnd);
            out.writeDouble(c.intKwh);
            out.writeDouble(c.peakKw);
            out.writeDouble(c.kmStart);
            out.writeDouble(c.kmEnd);
            out.writeBoolean(c.fast);
        }
    }

    static ChargeHistory read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad charge history");
        int version = in.readInt(), count = in.readInt();
        if (version != VERSION || count < 0 || count > MAX) throw new IOException("bad charge history version");
        ChargeHistory h = new ChargeHistory();
        for (int i = 0; i < count; i++) {
            long start = in.readLong(), end = in.readLong();
            double socStart = in.readDouble(), socEnd = in.readDouble();
            double availStart = in.readDouble(), availEnd = in.readDouble();
            double intKwh = in.readDouble(), peak = in.readDouble();
            double kmStart = in.readDouble(), kmEnd = in.readDouble();
            boolean fast = in.readBoolean();
            if (end < 0 || socEnd < 0 || socEnd > 100 || !(socStart >= 0 && socStart <= 100))
                throw new IOException("bad charge record");
            h.list.add(new Charge(start, end, socStart, socEnd, availStart, availEnd,
                    intKwh, peak, kmStart, kmEnd, fast));
        }
        return h;
    }
}
