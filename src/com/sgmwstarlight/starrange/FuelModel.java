package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * 享境 PHEV 燃油续航估算。车机只能读到：油量百分比 559941251（约 2.3% 一档的量化、会抖动）、
 * 仪表燃油续航 559939760（= 剩余油量 ÷ 固定 4.8 L/100km 的理论值）与仪表累计油耗 559939761
 * （小计里程的累计平均，含纯电里程，不能直接用来算烧油续航）。
 * 因此：剩余油量 = 油量% × 油箱 53 L；App 只在发动机工作段累计 HEV 里程，
 * 油量比锚点累计下降 ≥2 个百分点且 HEV 里程 ≥15 km 时得到一条实测 L/100km 样本，
 * 先验为 WLTC 亏电油耗 4.8，样本累积后替换，并按连续行驶段的平均车速分场景修正。
 * 星光纯电没有油量信号，pct 保持 NaN，所有读数返回 NaN（界面不显示）。
 * 无 Android 依赖；状态只在采样线程访问。
 */
final class FuelModel {
    private static final int MAGIC = 0x53464D01, VERSION = 1;
    static final double TANK_L = 53, PRIOR = 4.8;
    // 油量读数的一档约 2.3 个百分点：2.5 会永远等不到触发，用 2.0 并靠 1.5 死区滤抖动。
    static final double LEARN_DROP = 2.0, LEARN_KM = 15, DEADBAND = 1.5, REFUEL_JUMP = 5.0;
    static final double PRIOR_KM = 50, WINDOW_KM = 1000, SCENE_MIN_KM = 15;
    private static final int SCENES = 3;

    // 1000 趟行程池（RangeService 注入）：每趟自带的耗油 L + HEV 里程按场景×季节学习。
    // 为 null 时（单测/未启用）只用实时学习与先验，结果与旧版一致。
    TripHistory trips;
    private double pct = Double.NaN;
    private double anchorPct = Double.NaN;
    private double hevKm, totalHevKm;
    private double longKm, longL;
    private int samples;
    private final double[] sceneKm = new double[SCENES], sceneL = new double[SCENES];
    // 当前连续行驶段（停车 >3 分钟重新累计），用于判断当前场景
    private double curKm, curMs;
    private long lastTime;

    void observe(double rawPct, double distance, long elapsed, boolean engine, boolean charging, boolean first, long time) {
        if (first || charging || elapsed > 180000 || elapsed < 0) { curKm = 0; curMs = 0; }
        if (distance > 0 && elapsed > 0 && elapsed <= 120000) { curKm += distance; curMs += elapsed; }
        lastTime = time;

        if (Double.isFinite(rawPct)) acceptPct(rawPct);
        if (!(distance > 0) || elapsed <= 0 || elapsed > 120000) return;
        if (engine) {
            hevKm += distance;
            totalHevKm += distance;
        }
        if (!Double.isFinite(pct) || !Double.isFinite(anchorPct) || hevKm < LEARN_KM) return;
        double drop = anchorPct - pct;
        if (drop < LEARN_DROP) return;
        double litres = drop / 100.0 * TANK_L;
        double rate = 100.0 * litres / hevKm;
        if (rate >= 1 && rate <= 30) learn(rate, hevKm, litres);
        // 无论样本是否有效都推进锚点，避免同一段降幅被重复学习
        anchorPct = pct;
        hevKm = 0;
    }

    private void acceptPct(double raw) {
        if (!Double.isFinite(pct)) {
            pct = raw;
            anchorPct = pct;
            hevKm = 0;
            return;
        }
        double delta = raw - pct;
        if (Math.abs(delta) < DEADBAND) return; // 量化抖动死区
        if (delta >= REFUEL_JUMP) { // 加油：只重置锚点，不记样本
            pct = raw;
            anchorPct = pct;
            hevKm = 0;
            return;
        }
        pct = raw; // 真实变化（下降或一档上升）直接跟随
    }

    private void learn(double rate, double km, double litres) {
        samples++;
        longKm += km;
        longL += litres;
        if (longKm > WINDOW_KM) {
            double keep = WINDOW_KM / longKm;
            longL *= keep;
            longKm = WINDOW_KM;
        }
        int scene = currentScene();
        if (scene >= 0 && scene < SCENES) {
            sceneKm[scene] += km;
            sceneL[scene] += litres;
        }
    }

    /** 当前连续行驶段的场景；没有足够连续行驶证据时为 -1。 */
    int currentScene() {
        if (curMs < 60000 || curKm < 2) return -1;
        return TripHistory.scene(curKm / (curMs / 3600000.0));
    }

    double pct() { return pct; }

    /** 剩余油量 L，无油量信号时为 NaN。 */
    double litres() { return Double.isFinite(pct) && pct >= 0 ? pct / 100.0 * TANK_L : Double.NaN; }

    /** 长期实测油耗 L/100km，样本不足时为 NaN。 */
    double learnedRate() { return longKm > 0 ? 100.0 * longL / longKm : Double.NaN; }

    double sceneRate(int scene) {
        if (scene < 0 || scene >= SCENES || sceneKm[scene] < SCENE_MIN_KM) return Double.NaN;
        return 100.0 * sceneL[scene] / sceneKm[scene];
    }

    /**
     * 用于预估燃油续航的油耗：先验 4.8 随实测里程衰减；行程池（1000 趟）里的累计耗油
     * 相当于「两次加油之间」的长段锚点，按 HEV 里程再拉一档；最后按当前场景×季节最多拉 35%。
     */
    double rate() {
        double base = PRIOR, longRate = learnedRate();
        if (Double.isFinite(longRate)) base = (PRIOR_KM * PRIOR + longKm * longRate) / (PRIOR_KM + longKm);
        if (trips != null) {
            double poolRate = trips.fuelRateAll(lastTime), poolKm = trips.hevKmAll(lastTime);
            if (Double.isFinite(poolRate) && poolKm > 0) {
                double w = Math.min(poolKm, 400);
                base = (base * PRIOR_KM + poolRate * w) / (PRIOR_KM + w);
            }
        }
        int scene = currentScene();
        if (scene >= 0) {
            double sr = Double.NaN, km = 0;
            if (trips != null) {
                int season = TripHistory.seasonOf(lastTime);
                if (season >= 0) {
                    sr = trips.fuelRateSeason(scene, season, lastTime);
                    if (Double.isFinite(sr)) km = trips.fuelKmSeason(scene, season, lastTime);
                }
                if (!Double.isFinite(sr)) {
                    sr = trips.fuelRateScene(scene, lastTime);
                    km = trips.fuelKmScene(scene, lastTime);
                }
            }
            if (!Double.isFinite(sr)) { sr = sceneRate(scene); km = sceneKm[scene]; }
            if (Double.isFinite(sr)) {
                double share = Math.min(0.35, km / 100.0);
                double clipped = Math.max(0.7 * base, Math.min(1.4 * base, sr));
                base += share * (clipped - base);
            }
        }
        return base;
    }

    /** 预估燃油续航 km；无油量信号时为 NaN。 */
    double rangeKm() {
        double v = litres(), rate = rate();
        if (!Double.isFinite(v) || v <= 0 || !(rate > 0)) return Double.NaN;
        return 100.0 * v / rate;
    }

    /** 满油按当前油耗能跑的 km（53 L 全满）；胶囊里「燃油百分比」的分母。 */
    double fullKm() {
        double r = rate();
        return Double.isFinite(r) && r > 0 ? 100.0 * TANK_L / r : Double.NaN;
    }

    int samples() { return samples; }
    double totalHevKm() { return totalHevKm; }
    double hevKmSinceAnchor() { return hevKm; }
    double pctSinceAnchor() { return Double.isFinite(anchorPct) && Double.isFinite(pct) ? anchorPct - pct : Double.NaN; }

    void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeDouble(pct);
        out.writeDouble(anchorPct);
        out.writeDouble(hevKm);
        out.writeDouble(totalHevKm);
        out.writeDouble(longKm);
        out.writeDouble(longL);
        out.writeInt(samples);
        for (int i = 0; i < SCENES; i++) { out.writeDouble(sceneKm[i]); out.writeDouble(sceneL[i]); }
        out.writeDouble(curKm);
        out.writeDouble(curMs);
        out.writeLong(lastTime);
    }

    static FuelModel read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad fuel history");
        int version = in.readInt();
        if (version != VERSION) throw new IOException("bad fuel history version");
        FuelModel f = new FuelModel();
        f.pct = in.readDouble();
        f.anchorPct = in.readDouble();
        f.hevKm = in.readDouble();
        f.totalHevKm = in.readDouble();
        f.longKm = in.readDouble();
        f.longL = in.readDouble();
        f.samples = in.readInt();
        for (int i = 0; i < SCENES; i++) { f.sceneKm[i] = in.readDouble(); f.sceneL[i] = in.readDouble(); }
        f.curKm = in.readDouble();
        f.curMs = in.readDouble();
        f.lastTime = in.readLong();
        if (!(Double.isNaN(f.pct) || (f.pct >= 0 && f.pct <= 100)) || f.longKm < 0 || f.longL < 0
                || f.hevKm < 0 || f.totalHevKm < 0 || f.samples < 0) throw new IOException("bad fuel record");
        return f;
    }
}
