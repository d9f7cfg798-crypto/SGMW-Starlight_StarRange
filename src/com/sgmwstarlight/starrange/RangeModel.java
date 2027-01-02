package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.EOFException;
import java.io.IOException;
import java.util.Calendar;

/** State is confined to the sampling thread. No Android dependency. */
final class RangeModel {
    // Full range assumed until the cluster reports its CLTC range. The first valid
    // reading replaces it with CLTC_SHARE of that, so other packs start right too.
    // The default depends on the car model (Starlight 380 km, Xiangjing PHEV 105 km).
    static final double INITIAL_KM = CarModel.INITIAL_FULL_KM, CLTC_SHARE = 0.75;
    private static final double ANCHOR_SOC = 50;
    private static final int FIRST = 0x53520101, PREVIOUS = 0x53520102;
    private static final int ENERGY_VERSION = 0x53520103, HISTORY_VERSION = 0x53520104;
    // 1.8.0 keeps the 1.7.x layout, so a downgrade can still read its statistics.
    private static final int MONTH_VERSION = 0x53520105, MAGIC = 0x53520106;
    final RecentEnergy energy = new RecentEnergy();
    final EnergyHistory history = new EnergyHistory();
    final BatteryFlow flow = new BatteryFlow();
    // 已完成行程的汇总，由 RangeService 注入；为 null 时（单测、无此功能）不做分场景修正。
    TripHistory trips;
    // 充电记录、电池健康度估算、燃油续航估算。三者各自持久化在独立文件里，由 RangeService 经 TripStore 注入/保存。
    ChargeHistory charges = new ChargeHistory();
    HealthEstimator health = new HealthEstimator();
    FuelModel fuel = new FuelModel();
    ChargeCurve curve = new ChargeCurve();
    // 最近一次采样的功率/电流/电压（充电实时页用）；无信号为 NaN。
    double lastKw = Double.NaN, lastAmp = Double.NaN, lastVolt = Double.NaN;
    // 当前连续行驶段的里程与时长，只用来判定场景（市区 / 混合 / 高速）。
    private double sceneKm, sceneMs;
    long lastTime;
    double lastOdo, lastSoc, lastRaw, lastOut, lastIn;
    private double lastPower = Double.NaN; // never integrate across a process restart
    // Pending distance before the first verified counter step when the pack
    // power signal is missing. Never carry an unverified gap across restarts.
    private double pendingKm, pendingDebit;
    private long pendingMs;
    int day, cycles, month;
    double monthlyKm, monthlyKwh;
    boolean monthMeasured;
    double dailyKm, sinceKm, startSoc, learnedKm = INITIAL_KM;
    double initialKm = INITIAL_KM;
    private double initialSoc = Double.NaN; // SOC at which initialKm was taken
    boolean hasCharge, charging, finished, important;
    int installDay;
    private double estimate, odoAtStep;
    private double parkedSoc = Double.NaN, parkedRaw = Double.NaN;
    private double parkedAvail = Double.NaN, parkedKm = Double.NaN;
    private long parkedAt;
    double factoryAvg = Double.NaN;
    // 最近一个样本发动机是否在工作（HEV）。用于 HEV 时不要把“电量读数长时间不变”当成 BMS 卡死。
    private boolean engine;
    // 仪表燃油读数（享境 PHEV）：平均油耗 L/100km、燃油续航 km、油量 %。星光纯电为 NaN。
    double fuelAvg = Double.NaN, fuelKm = Double.NaN, fuelPct = Double.NaN;
    double instrumentKm = Double.NaN, availableKwh = Double.NaN, ratedKwh = Double.NaN;
    double lastFullKwh = Double.NaN;
    private double energyOdo;
    // Set on restore, cleared by the first accepted sample. Not persisted.
    private boolean restored;
    // 已经喂给 SOH 行程扩样的最后一条行程结束时间（首次启动只把现有最新行程记为起点，不补喂旧数据）。
    private long lastSohTrip;

    private static int date(Calendar c) {
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
    }

    private static int month(Calendar c) {
        return c.get(Calendar.YEAR) * 100 + c.get(Calendar.MONTH) + 1;
    }

    // Split short samples at local midnight. Never assign an entire overnight gap
    // to a new day/month when its distribution is unknown.
    private double periods(Calendar now, double distance, long elapsed, boolean first) {
        int d = date(now), m = month(now);
        if (first) installDay = d;
        double fraction = 1;
        if (day != d || month != m) {
            important = true;
            long after = now.get(Calendar.HOUR_OF_DAY) * 3600000L + now.get(Calendar.MINUTE) * 60000L
                    + now.get(Calendar.SECOND) * 1000L + now.get(Calendar.MILLISECOND);
            double share = !first && elapsed > 0 && elapsed <= 120000
                    ? clip((double)after / elapsed, 0, 1) : 0;
            if (day != d) {
                day = d;
                dailyKm = share * distance;
            }
            if (month != m) {
                month = m;
                monthlyKm = monthlyKwh = 0;
                monthMeasured = false;
                fraction = share;
            }
        } else dailyKm += distance;
        monthlyKm += distance * fraction;
        return fraction;
    }

    private static double clip(double x, double low, double high) {
        return Math.max(low, Math.min(high, x));
    }

    /**
     * Starting full range from the cluster's CLTC range. A hybrid keeps a reserve and
     * shows few or no electric kilometres at a low SOC, so a value taken below 50% is
     * replaced by one from a higher SOC while the starting value still counts.
     * Returns true when the shown range must be set again.
     */
    private boolean anchor() {
        boolean first = Double.isNaN(initialSoc);
        if (!first && (priorKm() == 0 || initialSoc >= ANCHOR_SOC || lastSoc < initialSoc)) return false;
        if (lastSoc < 5 || !Double.isFinite(instrumentKm)) return false;
        if (instrumentKm == 0 && lastSoc >= 30) return false; // the bus is still starting
        double km = clip(CLTC_SHARE * 100 * instrumentKm / lastSoc, 20, CarModel.MAX_RANGE_KM);
        boolean corrected = !first && lastSoc == initialSoc;
        if (corrected && km <= initialKm) return false;
        initialKm = km;
        initialSoc = lastSoc;
        if (cycles == 0) learnedKm = km;
        important = true;
        return (first || corrected) && priorKm() > 0;
    }

    /** Lowest plausible full range: 100 km, less for a hybrid's small pack. */
    private double floorKm() { return Math.min(100, initialKm / 2); }

    // Partial trips inform the live SOC estimate. Only deep cycles update learnedKm.
    private double observed() {
        double drop = startSoc - lastSoc;
        if (drop < 8 || sinceKm < 12) return Double.NaN;
        double value = sinceKm * 100 / drop;
        return value >= floorKm() && value <= CarModel.MAX_RANGE_KM ? value : Double.NaN;
    }

    // The starting value (75% of CLTC) is a guess. It counts as this many kilometres
    // of evidence on a new install, one less for each kilometre learned, and
    // no longer counts at all once that many kilometres have been learned.
    static final double PRIOR_KM = 50;
    // Share of the last 50 km in the blended rate once the window is full.
    static final double RECENT_SHARE = 0.5;
    // 低估时每行驶多少公里向上收敛；超估方向小幅落差立即跟随，大落差仍按以下每公里幅度收敛。
    private static final double CATCHUP_KM = 10, DOWN_PER_KM = 1.5, DOWN_LOW = 2.5;

    /**
     * Usable energy of a full pack in kWh. The latest completed 100% charge wins:
     * the smoothed history value keeps an old outlier for many fills. Before the
     * first one, scale the current BMS energy by SOC so that the prior
     * means initialKm at 100% on this pack, not on the larger nameplate rating.
     */
    double capacityKwh() {
        if (lastFullKwh > 0) return lastFullKwh;
        if (Double.isFinite(availableKwh) && lastSoc >= 20) return 100 * availableKwh / lastSoc;
        return ratedKwh;
    }

    /** Weight of the starting value in kilometres: 50 on a new install, 0 from 50 km learned. */
    double priorKm() { return Math.max(0, PRIOR_KM - history.distance()); }

    /** Consumption assumed when nothing has been measured yet, from initialKm per full pack. */
    double priorRate() {
        double capacity = capacityKwh();
        return capacity > 0 ? 100 * capacity / initialKm : Double.NaN;
    }

    private int scene() {
        if (sceneKm < 2 || sceneMs < 60000) return -1;
        return TripHistory.scene(sceneKm / (sceneMs / 3600000.0));
    }

    /**
     * Blended kWh/100km used for range. The long-term average is weighed
     * against the fading prior by distance, then the recent window pulls it
     * towards current conditions (heating, speed, season) by up to RECENT_SHARE.
     */
    double rate() {
        double prior = priorRate(), longRate = history.average(), longKm = history.evidence();
        double priorKm = priorKm(), base;
        if (Double.isFinite(prior) && longKm > 0) base = (priorKm * prior + longKm * longRate) / (priorKm + longKm);
        else if (longKm > 0) base = longRate;
        else base = prior;
        // 分场景修正：优先用「本场景 × 当前季节」的行程池均值（最多 1000 趟、180 天半衰期），
        // 该季节样本不足时回退到全季节场景均值；按场景有效里程最多拉到 35% 权重。
        // 没有任何带月份的行程（老数据/测试）时与旧版完全一致。
        int scene = scene();
        if (trips != null && scene >= 0) {
            int season = TripHistory.seasonOf(lastTime);
            double scenario = season >= 0
                    ? trips.scenarioRateSeason(scene, season, lastTime) : Double.NaN;
            double km;
            if (Double.isFinite(scenario)) km = trips.scenarioKmSeason(scene, season, lastTime);
            else {
                scenario = trips.scenarioRate(scene);
                km = trips.scenarioKm(scene);
            }
            if (Double.isFinite(scenario)) {
                if (!Double.isFinite(base)) base = scenario;
                else {
                    double share = Math.min(0.35, km / 100.0);
                    base += share * (clip(scenario, 0.7 * base, 1.4 * base) - base);
                }
            }
        }
        // The factory average is only displayed. Some variants report it, and mixing it
        // in would move a new install away from 75% of CLTC before driving.
        double recent = energy.average();
        if (Double.isFinite(recent)) {
            double share = RECENT_SHARE * Math.min(1, energy.measuredDistance() / RecentEnergy.WINDOW);
            if (!Double.isFinite(base)) return recent >= 3 && recent <= 100 ? recent : Double.NaN;
            // A descent or a single motorway stretch must not swing the whole estimate.
            base += share * (clip(recent, 0.6 * base, 1.6 * base) - base);
        }
        return base >= 3 && base <= 100 ? base : Double.NaN;
    }

    double fullKm() {
        double capacity = capacityKwh(), rate = rate();
        if (capacity > 0 && Double.isFinite(rate)) return clip(100 * capacity / rate, floorKm(), CarModel.MAX_RANGE_KM);
        return distanceFullKm();
    }

    // Fallback without energy readings: the SOC drop over the distance since charging.
    private double distanceFullKm() {
        double candidate = observed();
        if (Double.isNaN(candidate) || charging) return learnedKm;
        double confidence = clip((startSoc - lastSoc - 8) / 72, 0, 1);
        return learnedKm + confidence * 0.65 * (candidate - learnedKm);
    }

    // The BMS "available energy" follows pack temperature: after a night at 0 C it
    // read 2.5 kWh less for 0.44 kWh used, and came back in a warm garage without
    // charging. The precise SOC matched measured use, so it sets the target. Near
    // empty the cold limit is real, so a lower BMS value counts fully from 15% down.
    static final double GUARD_FROM = 30, GUARD_FULL = 15;

    /** 0.1% BMS SOC, or the instrument's whole percent when it is missing or disagrees. */
    double preciseSoc() {
        return lastRaw >= 0 && lastRaw <= 100 && Math.abs(lastRaw - lastSoc) <= 3 ? lastRaw : lastSoc;
    }

    /** Energy left for the range target in kWh. NaN when unknown. */
    double remainingKwh() {
        // A frozen BMS energy field is not evidence of zero consumption. Under HEV the
        // pack is held near the same SOC by the engine, so an unchanged reading is normal.
        double bms = lastOdo - energyOdo > 15 && !engine ? Double.NaN : availableKwh;
        if (!(lastFullKwh > 0)) return bms;
        double left = lastFullKwh * preciseSoc() / 100;
        double guard = clip((GUARD_FROM - lastSoc) / (GUARD_FROM - GUARD_FULL), 0, 1);
        return bms < left ? left - guard * (left - bms) : left;
    }

    /** Remaining energy divided by the blended rate. NaN when either is unreliable. */
    double energyKm() { return 100 * remainingKwh() / rate(); }

    /** 1 when the target comes from remaining energy, 0 for the SOC fallback. */
    double energyWeight() { return Double.isFinite(energyKm()) ? 1 : 0; }

    double remainingKm() { return estimate; }

    private double targetKm(double bySoc) {
        double byEnergy = energyKm();
        return Double.isFinite(byEnergy) ? byEnergy : bySoc;
    }

    private void updateEnergy(Sample s, boolean rebase, boolean ended) {
        instrumentKm = s.instrumentKm >= 0 && s.instrumentKm <= CarModel.MAX_RANGE_KM ? s.instrumentKm : Double.NaN;
        ratedKwh = s.ratedKwh > 0 && s.ratedKwh <= 120 ? s.ratedKwh : Double.NaN;
        double kwh = s.availableKwh;
        if (!(kwh >= 0 && kwh <= 120) || (kwh == 0 && lastSoc > 0)
                || (Double.isFinite(ratedKwh) && (kwh > 1.05 * ratedKwh
                || Math.abs(100 * kwh / ratedKwh - lastSoc) > 25))) kwh = Double.NaN;
        if (kwh != availableKwh || rebase) energyOdo = lastOdo;
        availableKwh = kwh;
        // Store only a directly observed charge-end reading. A partial SOC does
        // not establish the usable full-pack capacity or battery health.
        boolean filled = ended && lastSoc >= 100 && Double.isFinite(kwh) && kwh > 0;
        if (filled) lastFullKwh = kwh;
        history.capacity(ratedKwh, filled ? kwh : Double.NaN);
    }

    private void updateEstimate(double distance, double previousSoc, boolean rebase, double net, boolean hev) {
        double full = fullKm(), bySoc = full * lastSoc / 100;
        double target = lastSoc <= 0 ? 0 : targetKm(bySoc);
        // After an upgrade or a restart, a parked car may take the new target at once.
        boolean realign = restored && distance == 0;
        restored = false;
        if (rebase || realign || lastSoc <= 0) {
            estimate = target;
            odoAtStep = lastOdo;
            return;
        }
        if (hev) {
            // 发动机工作（HEV）：纯电续航只跟随电池剩余电量（SOC / 可用电量）给出的目标，
            // 不按这段混动里程扣减，所以不会出现“HEV 跑高速纯电续航不降反升”的假象。
            double weight = lastSoc == previousSoc ? 0.01 : clip(0.38 + (15 - lastSoc) / 20, 0.38, 1);
            estimate = Math.max(0, estimate + weight * (target - estimate));
            capToInstrument();
            odoAtStep = lastOdo;
            return;
        }
        boolean measured = Double.isFinite(net);
        boolean changed = lastSoc != previousSoc;
        boolean stationary = lastOdo - odoAtStep < 0.10 && distance == 0;
        if (changed) odoAtStep = lastOdo;
        double rate = rate();
        double kmPerKwh = Double.isFinite(rate) ? 100 / rate : 100.0 / 15;
        // Only one debit per interval. Regeneration can add range before the
        // instrument SOC or the coarse available-energy reading changes.
        double next = estimate - (measured ? net * kmPerKwh : distance);
        if (changed && ((stationary && !measured) || Math.abs(lastSoc - previousSoc) >= 3)) {
            next = target;
        } else if (!measured && changed) {
            double weight = clip(0.38 + (15 - lastSoc) / 20, 0.38, 1);
            next += weight * (target - next);
            if (lastSoc > previousSoc) next = Math.max(estimate, next);
        } else if (distance > 0 && (!measured || net > 0) && (measured || energyWeight() > 0)) {
            // 超估（显示值高于模型目标）：小幅落差（正常滞后 ≤ max(6 km, 8%满电)）直接跟到目标，
            // 不再按公里慢慢追；落差很大（升级/数据切换后的历史偏差）仍按 1.5~2.5 km/km 收敛，
            // 避免行驶中突然跳一大截。低估方向限速向上，防止电耗噪声造成跳变。
            double up = Math.min(0.5 * distance, 0.5 * Math.max(0, estimate - next));
            if (target < next) {
                double gap = next - target;
                double snap = Math.max(6.0, 0.08 * full);
                if (gap <= snap) next = target;
                else next = Math.max(target, next - (lastSoc <= 20 ? DOWN_LOW : DOWN_PER_KM) * distance);
            } else {
                next += Math.min((target - next) * distance / CATCHUP_KM, up);
            }
        }
        // Do not extrapolate a descent into hundreds of kilometres of new range.
        // The limit only stops increases: a higher blended rate lowers the
        // target at once, and the shown value follows per kilometre, not in a jump.
        double upper = Math.min(full, target + Math.min(0.05 * full, 0.20 * target));
        if (next > upper) next = Math.max(upper, Math.min(next, estimate));
        estimate = Math.max(0, next);
        capToInstrument();
    }

    /** 纯电预估不超过仪表表显纯电续航（车厂口径）；表显缺失（星星/星光无此信号）时不限制。 */
    private void capToInstrument() {
        if (Double.isFinite(instrumentKm) && instrumentKm > 0 && estimate > instrumentKm) estimate = instrumentKm;
    }

    double average() {
        double measured = energy.average();
        return Double.isFinite(measured) ? measured : factoryAvg;
    }

    private void beginCharge() {
        double measured = observed();
        if (startSoc >= 90 && lastSoc <= 15 && startSoc - lastSoc >= 75 && Double.isFinite(measured)) {
            double weight = cycles == 0 ? 0.65 : 0.35;
            learnedKm += weight * (measured - learnedKm);
            cycles++;
        }
        important = true;
    }

    private void resetCharge(double soc) {
        startSoc = soc;
        sinceKm = 0;
        hasCharge = true;
        important = true;
    }

    private void parkedBaseline(Sample s) {
        // 关机/断电瞬间 VHAL 会发一帧全 0（SOC 0、可用电量 0、续航 0）：不吃它做停车基准，
        // 否则下次上电看到 SOC 从 0 涨上来，会误判成「休眠充电」并生成 0% 起步的假记录。
        if (s.soc <= 0.05) return;
        parkedAt = s.time;
        parkedSoc = s.soc;
        parkedRaw = s.rawSoc;
        // 车机断电瞬间原始 SOC 偶发为 0，存下来会让下一次休眠充电出现「0% → xx%」的假起点。
        if (Double.isFinite(parkedRaw) && parkedRaw <= 0 && parkedSoc > 1) parkedRaw = Double.NaN;
        parkedAvail = s.availableKwh;
        parkedKm = s.instrumentKm;
    }

    /** 0.1% 原始 SOC 优先，缺失时用整百分点 SOC。 */
    private static double socOf(Sample s) {
        return Double.isFinite(s.rawSoc) ? s.rawSoc : s.soc;
    }

    private double ratedFor(Sample s) {
        return Double.isFinite(ratedKwh) && ratedKwh > 0 ? ratedKwh
                : Double.isFinite(s.ratedKwh) && s.ratedKwh > 0 ? s.ratedKwh : 0;
    }

    /** 充电结束：写入记录，并按 SOC 跨度给健康度估算补一条充电段/满充锚点样本。 */
    private void endCharging(Sample s) {
        ChargeHistory.Charge c = charges.finish(s.time, socOf(s), s.availableKwh, s.instrumentKm);
        if (c == null) return;
        double rated = ratedFor(s);
        if (c.socEnd - c.socStart >= HealthEstimator.MIN_JUMP && Double.isFinite(c.availStart)
                && Double.isFinite(c.availEnd) && c.availEnd > c.availStart)
            health.chargeSegment(c.socStart, c.availStart, c.socEnd, c.availEnd, s.time, rated);
        if (c.socEnd >= 99) health.anchor(c.availEnd, c.socEnd, s.time, rated);
    }

    // 休眠期间完成的充电：必须同时满足"大幅上升 + 时长够长 + BMS 可用电量同步增加"，
    // 行驶中电量上升（HEV 发动机发电、下坡回收、BMS 校准）不再当充电；小波动也不再重建记录。
    static final double SLEEP_CHARGE_SOC = 10;

    private boolean missedCharge(Sample s, double distance, long elapsed) {
        if (s.charging() || charging) return false;
        if (distance > 0.08) return false;
        if (s.gear != 10 && elapsed < 60000) return false;
        if (!Double.isFinite(parkedSoc) || s.time <= parkedAt) return false;
        double rise = s.soc - parkedSoc;
        if (!(rise >= SLEEP_CHARGE_SOC)) return false;
        if (s.time - parkedAt < 300000) return false;
        double riseRaw = Double.isFinite(parkedRaw) && Double.isFinite(s.rawSoc) ? s.rawSoc - parkedRaw : rise;
        if (riseRaw < SLEEP_CHARGE_SOC - 2) return false;
        if (Double.isFinite(parkedAvail) && Double.isFinite(s.availableKwh)) {
            double rated = ratedFor(s);
            double expect = rise / 100.0 * (Double.isFinite(rated) && rated > 0 ? rated : 20.0);
            if (s.availableKwh - parkedAvail < 0.5 * expect) return false;
        }
        return true;
    }

    private void finishGap(boolean confirmed) {
        if (confirmed) estimate += pendingDebit;
        else if (pendingKm > 0) energy.add(pendingKm, Double.NaN);
        pendingKm = pendingDebit = 0;
        pendingMs = 0;
    }

    private double consume(Sample s, double distance, long elapsed, double monthShare) {
        double kwh = flow.measure(s, elapsed, lastPower, lastOut, lastIn);
        if (s.engineOn()) {
            // 发动机在工作（HEV）：电池净能量主要来自发动机的充放电，低电耗（甚至负值）
            // 不代表纯电行驶电耗。这段里程和电量不计入纯电电耗窗口 / 长期均值，否则
            // 纯电续航会被算得虚高。里程的续航扣减仍按电池电量在 updateEstimate 里做。
            pendingKm = pendingDebit = 0;
            pendingMs = 0;
            if (monthShare > 0 && Double.isFinite(kwh)) {
                monthlyKwh += kwh * monthShare;
                monthMeasured = true;
            }
            return kwh;
        }
        // Coarse meters may take tens of seconds to move. Only promote those
        // metres to measured distance once a real increment confirms the meter.
        if (pendingMs > 0 && (pendingMs + elapsed > 120000 || monthShare < 1))
            finishGap(false);
        if (flow.awaitingStep) {
            pendingKm += distance;
            pendingMs += elapsed;
            return Double.NaN;
        }
        if (pendingMs > 0) {
            if (flow.advanced) distance += pendingKm;
            finishGap(flow.advanced);
        }
        // Time spent in P (screen, heater while waiting) is not per-kilometre use.
        // It still lowers the SOC, so the range target already includes it.
        boolean park = s.gear == 10;
        if (distance > 0 || !park) energy.add(distance, kwh);
        history.add(distance, kwh, park);
        if (monthShare > 0 && Double.isFinite(kwh)) {
            monthlyKwh += kwh * monthShare;
            monthMeasured = true;
        }
        return kwh;
    }

    boolean accept(Sample s) {
        if (!s.valid()) return false;

        Calendar now = Calendar.getInstance();
        now.setTimeInMillis(s.time);
        boolean first = lastTime == 0;
        long elapsed = s.time - lastTime;
        double distance = first ? 0 : s.odo - lastOdo;
        // Ignore transient bus resets, counter reversals and impossible jumps.
        if (distance < -0.01 || distance > 0.25 + Math.max(0, elapsed) * 240.0 / 3600000) return false;
        if (!first && elapsed >= 0 && elapsed < 30000 && lastSoc - s.soc > 12) return false;
        distance = Math.max(0, distance);
        // 连续行驶段（用于分场景修正）：停车超过 3 分钟重新累计。
        if (first || elapsed > 180000) { sceneKm = 0; sceneMs = 0; }
        if (distance > 0 && elapsed > 0 && elapsed <= 120000) { sceneKm += distance; sceneMs += elapsed; }
        important = first;
        double monthShare = periods(now, distance, elapsed, first);
        if (first) {
            startSoc = s.soc;
            parkedBaseline(s);
        }

        // A driving vehicle cannot be plugged in. A lamp or a rising SOC
        // alone during braking must never start a new charging cycle.
        boolean driving = (distance > 0 && elapsed > 0 && elapsed <= 120000)
                || (s.gear > 0 && s.gear != 10 && s.chargeState == 0 && s.cc != 2);
        boolean active = !driving && (s.charging() || (charging && !s.chargeKnown() && distance == 0));
        boolean completed = !driving && s.finished() && !finished;
        boolean inferred = !first && !driving && missedCharge(s, distance, elapsed);
        boolean boundary = active || completed || charging || inferred;
        double net = Double.NaN;
        if (boundary) {
            sceneKm = 0;
            sceneMs = 0;
            finishGap(false);
            flow.reset();
            history.chargeBoundary();
            if (!charging && !first) beginCharge();
            // 充电记录：active 进入/持续时记录，离开时收尾；inferred 是休眠期间完成的充电，凭停放基准重建。
            if (active) {
                // 服务在充电中途重启时进行中的会话会丢：charging 已为 true 但 open 为 false，补一次 begin。
                if (!charging || !charges.active()) {
                    charges.begin(s.time, socOf(s), s.availableKwh, s.instrumentKm, s.kw);
                    if (!curve.isOpen()) curve.reset(s.time);
                }
                charges.extend(s.time, socOf(s), s.availableKwh, s.instrumentKm, s.kw);
                curve.append(s.time, socOf(s), s.kw, s.currentA, s.voltageV);
            } else if (charging) {
                endCharging(s);
                curve.finish(s.time);
            } else if (inferred) {
                // 停放基准可能抓到关机瞬间的 0 读数：起始 SOC 不合法就退回停放 SOC，避免出现「0% → 56%」。
                double startRaw = Double.isFinite(parkedRaw) && parkedRaw > 0 ? parkedRaw : parkedSoc;
                if (!(startRaw > 0) || !(startRaw < socOf(s)))
                    startRaw = Double.isFinite(parkedSoc) && parkedSoc > 0 ? parkedSoc : Double.NaN;
                ChargeHistory.Charge rebuilt = charges.rebuild(s.time, startRaw, parkedAvail, parkedKm,
                        socOf(s), s.availableKwh, s.instrumentKm);
                if (rebuilt != null) {
                    double rated = ratedFor(s);
                    if (rebuilt.socEnd - rebuilt.socStart >= HealthEstimator.MIN_JUMP
                            && Double.isFinite(rebuilt.availStart) && Double.isFinite(rebuilt.availEnd)
                            && rebuilt.availEnd > rebuilt.availStart)
                        health.chargeSegment(rebuilt.socStart, rebuilt.availStart, rebuilt.socEnd,
                                rebuilt.availEnd, s.time, rated);
                    if (rebuilt.socEnd >= 99) health.anchor(rebuilt.availEnd, rebuilt.socEnd, s.time, rated);
                }
            }
            if (!active) {
                resetCharge(s.soc);
                // If power came on while already moving, retain the known post-charge distance.
                if (charging || inferred) sinceKm = distance;
            }
            // Preserve the previous trip while plugged in. Only the end of a charge
            // establishes the next trip's zero point and its actual starting SOC.
            parkedBaseline(s);
        } else {
            sinceKm += distance;
            if (!first) net = consume(s, distance, elapsed, monthShare);
            if (distance > 0 || s.gear != 10 || s.soc < parkedSoc || s.time < parkedAt
                    || !Double.isFinite(parkedSoc)) parkedBaseline(s);
        }
        boolean ended = !active && (charging || completed || inferred);
        charging = active;
        if (s.chargeState >= 0) finished = s.finished();
        double previousSoc = lastSoc;
        lastTime = s.time;
        lastSoc = s.soc;
        lastRaw = s.rawSoc;
        lastOdo = first ? s.odo : Math.max(lastOdo, s.odo);
        updateEnergy(s, boundary || first, ended);
        double before = estimate;
        boolean seeded = anchor();
        engine = s.engineOn();
        updateEstimate(distance, previousSoc, first || boundary || seeded, net, engine);
        // A new install starts at exactly 75% of the CLTC range now on the cluster.
        if (seeded && history.distance() == 0) estimate = CLTC_SHARE * instrumentKm;
        if (flow.awaitingStep) {
            if (lastSoc == previousSoc) pendingDebit += Math.max(0, before-estimate);
            else pendingDebit = 0; // the SOC step is already a new reference
        }
        lastPower = active ? Double.NaN : s.kw;
        lastKw = s.kw;
        lastAmp = s.currentA;
        lastVolt = s.voltageV;
        lastOut = s.discharge;
        lastIn = s.recovery;
        factoryAvg = s.factoryAvg;
        fuelAvg = s.fuelAvg;
        fuelKm = s.fuelKm;
        fuelPct = s.fuelPct;
        // 健康度：非充电时用 SOC 高水位回落 ≥30 个百分点做放电段标定。
        health.accept(socOf(s), s.availableKwh, active, s.time, ratedFor(s));
        // 燃油续航：油量滤波、HEV 里程累计与实测油耗学习（星光纯电的 fuelPct 为 NaN，不会学习）。
        fuel.observe(s.fuelPct, distance, elapsed, engine, active, first, s.time);
        // 行程收尾后：纯电长行程（≥10 km、SOC 降 ≥25 点）给 SOH 再加一条容量样本（D 类）。
        // journey.record 在 accept 之后跑，所以新行程在下一个采样才看得到。
        if (trips != null) {
            TripHistory.Trip lt = trips.last();
            if (lt != null && lt.end > lastSohTrip) {
                boolean seedOnly = lastSohTrip == 0;
                lastSohTrip = lt.end;
                if (!seedOnly && lt.hevKm <= 0.5 && Double.isFinite(lt.availStart)
                        && Double.isFinite(lt.availEnd))
                    health.tripSegment(lt.socStart, lt.availStart, lt.socEnd, lt.availEnd,
                            lt.end, ratedFor(s), lt.km);
            }
        }
        return true;
    }

    /** 电池健康度估算百分比（≤100），没有标定样本时为 NaN。 */
    double soh() { return health.soh(ratedKwh); }

    /** 预估燃油续航 km；没有油量信号时为 NaN（纯电车型）。 */
    double fuelEstimateKm() { return fuel.rangeKm(); }

    void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeLong(lastTime);
        out.writeDouble(lastOdo); out.writeDouble(lastSoc); out.writeDouble(lastRaw);
        out.writeDouble(lastOut); out.writeDouble(lastIn);
        out.writeInt(day); out.writeInt(installDay); out.writeInt(cycles);
        out.writeDouble(dailyKm); out.writeDouble(sinceKm);
        out.writeDouble(startSoc); out.writeDouble(learnedKm);
        out.writeBoolean(hasCharge); out.writeBoolean(charging); out.writeBoolean(finished);
        out.writeLong(parkedAt); out.writeDouble(parkedSoc); out.writeDouble(parkedRaw);
        energy.write(out);
        out.writeDouble(estimate); out.writeDouble(odoAtStep);
        out.writeDouble(lastFullKwh);
        out.writeDouble(availableKwh); out.writeDouble(energyOdo);
        history.write(out);
        out.writeInt(month);
        out.writeDouble(monthlyKm); out.writeDouble(monthlyKwh);
        out.writeBoolean(monthMeasured);
        flow.write(out);
        // Appended without a new version: older releases ignore it and still read the rest.
        out.writeDouble(initialKm); out.writeDouble(initialSoc);
    }

    private void importMonth() {
        Calendar end = Calendar.getInstance();
        end.setTimeInMillis(lastTime);
        month = month(end);
        monthlyKm = dailyKm;
        // A legacy distance window has no individual dates. Only use it if the
        // entire install lies within this month. Overlapping counters are not additive.
        if (installDay < day - end.get(Calendar.DAY_OF_MONTH) + 1 || installDay > day) return;
        monthlyKm = Math.max(monthlyKm, Math.max(sinceKm, Math.max(history.distance(), energy.distance())));
        double covered = energy.measuredDistance();
        if (Double.isFinite(covered) && monthlyKm - covered < 0.01) {
            monthlyKwh = covered * energy.average() / 100;
            monthMeasured = true;
        }
    }

    static RangeModel read(DataInput in) throws IOException {
        int version = in.readInt();
        if (version < FIRST || version > MAGIC) throw new IOException("unknown version");
        RangeModel m = new RangeModel();
        m.lastTime = in.readLong();
        m.lastOdo = in.readDouble(); m.lastSoc = in.readDouble(); m.lastRaw = in.readDouble();
        m.lastOut = in.readDouble(); m.lastIn = in.readDouble();
        m.day = in.readInt(); m.installDay = in.readInt(); m.cycles = in.readInt();
        m.dailyKm = in.readDouble(); m.sinceKm = in.readDouble();
        m.startSoc = in.readDouble(); m.learnedKm = in.readDouble();
        m.hasCharge = in.readBoolean(); m.charging = in.readBoolean(); m.finished = in.readBoolean();
        m.parkedAt = in.readLong(); m.parkedSoc = in.readDouble(); m.parkedRaw = in.readDouble();
        m.energy.read(in);
        m.estimate = version >= PREVIOUS ? in.readDouble() : m.fullKm() * m.lastSoc / 100;
        m.odoAtStep = version >= PREVIOUS ? in.readDouble() : m.lastOdo;
        if (version >= ENERGY_VERSION) {
            m.lastFullKwh = in.readDouble();
            m.availableKwh = in.readDouble();
            m.energyOdo = in.readDouble();
        }
        if (version >= HISTORY_VERSION) {
            m.history.read(in);
        } else {
            // Import the one existing window only once. Earlier trips are unknown.
            double km = m.energy.measuredDistance();
            m.history.add(km, km * m.energy.average() / 100, false);
            m.history.capacity(Double.NaN, m.lastFullKwh);
        }
        if (version >= MONTH_VERSION) {
            m.month = in.readInt();
            m.monthlyKm = in.readDouble(); m.monthlyKwh = in.readDouble();
            m.monthMeasured = in.readBoolean();
        } else m.importMonth();
        if (version >= MAGIC) {
            m.flow.read(in);
            try {
                double km = in.readDouble(), soc = in.readDouble();
                if (km >= 20 && km <= CarModel.MAX_RANGE_KM && soc >= 0 && soc <= 100) {
                    m.initialKm = km;
                    m.initialSoc = soc;
                }
            } catch (EOFException older) {
                // Written by v0.1.0: taken from the next cluster reading.
            }
        }
        m.restored = true;
        if (!(m.lastOdo > 0 && m.lastSoc >= 0 && m.lastSoc <= 100 && m.sinceKm >= 0
                && m.month % 100 >= 1 && m.month % 100 <= 12 && m.monthlyKm >= 0
                && m.monthlyKm <= 2000000 && Double.isFinite(m.monthlyKwh)
                && m.dailyKm >= 0 && m.learnedKm >= 20 && m.learnedKm <= CarModel.MAX_RANGE_KM
                && m.estimate >= 0 && m.estimate <= CarModel.MAX_RANGE_KM && m.odoAtStep <= m.lastOdo)) {
            throw new IOException("bad stored values");
        }
        return m;
    }
}
