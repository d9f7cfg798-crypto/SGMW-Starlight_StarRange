package com.sgmwstarlight.starrange;

final class Sample {
    // All distances in km, power in kW (+ discharge), counters in kWh, SOC in percent.
    long time;
    double odo, soc, rawSoc = Double.NaN, kw = Double.NaN;
    // 充电实时页用的原始电池电流（A，负=充电）与电压（V）；kw = 电流×电压÷1000。缺失为 NaN。
    double currentA = Double.NaN, voltageV = Double.NaN;
    double discharge = Double.NaN, recovery = Double.NaN, factoryAvg = Double.NaN;
    double speed = Double.NaN; // km/h, only read outside P
    double instrumentKm = Double.NaN, availableKwh = Double.NaN, ratedKwh = Double.NaN;
    // 享境 PHEV 仪表燃油信号（星光纯电没有，保持 NaN）：平均油耗 L/100km、燃油续航 km、油量 %。
    double fuelAvg = Double.NaN, fuelKm = Double.NaN, fuelPct = Double.NaN;
    boolean assistantIcon;
    int gear, chargeState = -1, chargeLamp = -1, cc = -1;
    // 发动机状态（享境 PHEV）：557842458 ENGINE_RUN_ACTIVE（1=运行）、559939613 ENGINE_SPEED（rpm）。
    // 信号缺失时为 -1 / NaN，按纯电处理，保持星光与缺信号时的原行为。
    int engineRun = -1;
    double engineRpm = Double.NaN;
    boolean charging() { return chargeState == 1 || chargeState == 3 || chargeLamp == 1 || cc == 2; }
    boolean finished() { return chargeState == 2 && !charging(); }
    boolean chargeKnown() { return chargeState >= 0 || chargeLamp >= 0 || cc >= 0; }

    /** 发动机在工作（HEV 模式）。任一信号可知即判定，避免单个信号缺失时误当纯电。 */
    boolean engineOn() {
        return engineRun == 1 || (Double.isFinite(engineRpm) && engineRpm >= 500);
    }

    boolean valid() {
        return soc >= 0 && soc <= 100 && odo > 0 && odo < 2000000 && time > 0;
    }
}
