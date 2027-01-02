package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 电池健康度（SOH）估算。车机 VHAL 没有厂家 SOH、电芯电压、电池温度或循环次数，
 * 只能做容量标定：SOH = 满电可用容量 ÷ 额定容量 × 100%。
 * 四种样本：A 满充锚点、B 充电段（ΔSOC≥30%）、C 放电段（ΔSOC≥30%）、
 * D 行程放电段（单趟 ≥10 km 且 ΔSOC≥25%，来自 1000 趟行程池，权重 ×0.8 略降）。
 * 保留最近 12 条，按 ΔSOC 加权取中位数。误差约 ±2~3%，界面必须标“估算”。
 * 无 Android 依赖；状态只在采样线程访问。
 */
final class HealthEstimator {
    private static final int MAGIC = 0x53484501, VERSION = 1, MAX = 12;
    static final double MIN_JUMP = 30;        // 标定所需最小 SOC 跨度（百分点）
    static final double TRIP_MIN_JUMP = 25, TRIP_MIN_KM = 10, TRIP_WEIGHT = 0.8;
    static final double MIN_RATIO = 0.5, MAX_RATIO = 1.05;

    static final class Sample {
        final double capacity, weight, soc;
        final long time;
        final int kind; // 0 满充锚点 / 1 充电段 / 2 放电段

        Sample(double capacity, double weight, double soc, long time, int kind) {
            this.capacity = capacity; this.weight = weight; this.soc = soc; this.time = time; this.kind = kind;
        }
    }

    private final List<Sample> samples = new ArrayList<>();
    // 放电段高水位（不持久化；重启后重新起算）
    private double highSoc = Double.NaN, highAvail = Double.NaN;

    /** 删除早于 since 的样本（清理由关机 0 帧产生的脏标定，保留真实充电之后的标定）。 */
    int keepFrom(long since) {
        int before = samples.size();
        samples.removeIf(sample -> sample.time < since);
        return before - samples.size();
    }

    /** 一键作废全部样本（清理由关机 0 帧产生的脏标定后重新积累）。 */
    void reset() {
        samples.clear();
        highSoc = Double.NaN;
        highAvail = Double.NaN;
    }

    /** A：充到 99% 以上时，可用电量 ÷ SOC。 */
    void anchor(double availKwh, double soc, long time, double rated) {
        if (!(soc >= 99) || !Double.isFinite(availKwh) || availKwh <= 0) return;
        add(availKwh / (soc / 100), soc, time, 0, rated);
    }

    /** B：充电起止 SOC 差 ≥30。 */
    void chargeSegment(double startSoc, double startAvail, double endSoc, double endAvail, long time, double rated) {
        if (!Double.isFinite(startSoc) || !Double.isFinite(endSoc) || !Double.isFinite(startAvail)
                || !Double.isFinite(endAvail)) return;
        double drop = endSoc - startSoc;
        if (drop < MIN_JUMP || endAvail <= startAvail) return;
        add((endAvail - startAvail) / (drop / 100), drop, time, 1, rated);
    }

    /** C：非充电时跟踪 SOC 高水位，回落 ≥30 个百分点记一条（EV/HEV 均可，只看电量与 SOC 的对应）。 */
    void accept(double soc, double avail, boolean charging, long time, double rated) {
        if (charging || !Double.isFinite(soc) || !Double.isFinite(avail)) {
            if (charging) { highSoc = Double.NaN; highAvail = Double.NaN; }
            return;
        }
        if (!Double.isFinite(highSoc) || soc > highSoc) { highSoc = soc; highAvail = avail; return; }
        double drop = highSoc - soc;
        if (drop >= MIN_JUMP) {
            if (highAvail > avail) add((highAvail - avail) / (drop / 100), drop, time, 2, rated);
            highSoc = soc; highAvail = avail;
        }
    }

    /**
     * D：行程放电段（行程池里完成的一趟，纯电、≥10 km、SOC 降 ≥25 个百分点）。
     * 可用电量差 ÷ SOC 差得到容量；权重按 ΔSOC 再乘 0.8（短段量化误差比满充/充电段大）。
     */
    void tripSegment(double socStart, double availStart, double socEnd, double availEnd,
                     long time, double rated, double km) {
        if (!(km >= TRIP_MIN_KM)) return;
        if (!Double.isFinite(socStart) || !Double.isFinite(socEnd)
                || !Double.isFinite(availStart) || !Double.isFinite(availEnd)) return;
        double drop = socStart - socEnd;
        if (drop < TRIP_MIN_JUMP || availStart <= availEnd) return;
        add((availStart - availEnd) * 100 / drop, drop * TRIP_WEIGHT, time, 3, rated);
    }

    private void add(double capacity, double weight, long time, int kind, double rated) {
        if (!Double.isFinite(capacity) || capacity <= 0) return;
        if (rated > 0 && (capacity < MIN_RATIO * rated || capacity > MAX_RATIO * rated)) return;
        samples.add(new Sample(capacity, Math.max(1, weight), weight, time, kind));
        while (samples.size() > MAX) samples.remove(0);
    }

    int size() { return samples.size(); }

    int countOfKind(int kind) {
        int n = 0;
        for (Sample s : samples) if (s.kind == kind) n++;
        return n;
    }

    /** 样本覆盖的季节位图（bit0 春…bit3 冬），没有样本为 0；无车外温度信号，用月份推导。 */
    int seasonMask() {
        int mask = 0;
        for (Sample s : samples) {
            int season = TripHistory.seasonOf(s.time);
            if (season >= 0) mask |= 1 << season;
        }
        return mask;
    }

    boolean ready() { return !samples.isEmpty(); }

    long latest() {
        long t = 0;
        for (Sample s : samples) t = Math.max(t, s.time);
        return t;
    }

    /** 按 ΔSOC 加权的容量中位数，无样本时为 NaN。 */
    double capacity() {
        if (samples.isEmpty()) return Double.NaN;
        List<Sample> sorted = new ArrayList<>(samples);
        sorted.sort((a, b) -> Double.compare(a.capacity, b.capacity));
        double total = 0, half, acc = 0;
        for (Sample s : sorted) total += s.weight;
        half = total / 2;
        for (Sample s : sorted) {
            acc += s.weight;
            if (acc >= half) return s.capacity;
        }
        return sorted.get(sorted.size() - 1).capacity;
    }

    /** 四舍五入的 SOH 百分比（最高 100）；无样本或额定无效时为 NaN。 */
    double soh(double rated) {
        if (!(rated > 0)) return Double.NaN;
        double c = capacity();
        if (!Double.isFinite(c)) return Double.NaN;
        return Math.min(100, 100 * c / rated);
    }

    void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(samples.size());
        for (Sample s : samples) {
            out.writeDouble(s.capacity);
            out.writeDouble(s.weight);
            out.writeDouble(s.soc);
            out.writeLong(s.time);
            out.writeInt(s.kind);
        }
    }

    static HealthEstimator read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad health history");
        int version = in.readInt(), count = in.readInt();
        if (version != VERSION || count < 0 || count > MAX) throw new IOException("bad health history version");
        HealthEstimator h = new HealthEstimator();
        for (int i = 0; i < count; i++) {
            double cap = in.readDouble(), w = in.readDouble(), soc = in.readDouble();
            long time = in.readLong();
            int kind = in.readInt();
            if (!Double.isFinite(cap) || cap <= 0 || !(w > 0) || kind < 0 || kind > 3)
                throw new IOException("bad health record");
            h.samples.add(new Sample(cap, w, soc, time, kind));
        }
        return h;
    }
}
