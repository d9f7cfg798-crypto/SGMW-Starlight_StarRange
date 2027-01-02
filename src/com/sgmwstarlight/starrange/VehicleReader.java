package com.sgmwstarlight.starrange;

import android.car.Car;
import android.car.hardware.CarPropertyValue;
import android.car.hardware.property.CarPropertyManager;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

/** Read-only F511C/Xiangjing vehicle properties. Every read is range-checked; missing signals stay NaN. */
final class VehicleReader {
    private Car car;
    private volatile CarPropertyManager properties;
    private boolean warned;
    private volatile boolean closed;
    private double lastFactory = Double.NaN;
    private double lastFuelAvg = Double.NaN, lastFuelKm = Double.NaN, lastFuelPct = Double.NaN;
    private double ratedKwh = Double.NaN;
    private long lastCheck;

    void connect(Context context, Handler handler) {
        if (closed || car != null) return;
        try {
            car = Car.createCar(context, handler, 0, (c, ready) -> {
                if (closed) return;
                properties = ready ? (CarPropertyManager)c.getCarManager(Car.PROPERTY_SERVICE) : null;
                Log.i("StarRange", "Vehicle data service ready=" + ready);
            });
        } catch (RuntimeException | LinkageError e) {
            warn(e);
        }
    }

    void close() {
        closed = true;
        if (car != null) car.disconnect();
        properties = null;
    }

    private void warn(Throwable e) {
        if (!warned) Log.w("StarRange", "Vehicle read unavailable", e);
        warned = true;
    }

    private double read(int id, double lo, double hi) {
        CarPropertyManager p = properties;
        if (p == null) return Double.NaN;
        try {
            CarPropertyValue<?> v = p.getProperty(id, 0);
            if (v != null && v.getStatus() == CarPropertyValue.STATUS_AVAILABLE
                    && v.getValue() instanceof Number) {
                double n = ((Number)v.getValue()).doubleValue();
                if (n >= lo && n <= hi) return n;
            }
        } catch (RuntimeException e) {
            warn(e);
        }
        return Double.NaN;
    }

    private int state(int id, int max) {
        double value = read(id, 0, max);
        return Double.isNaN(value) ? -1 : (int)value;
    }

    Sample sample() {
        Sample s = new Sample();
        s.time = System.currentTimeMillis();
        s.gear = state(557842502, 14);
        // 享境 PHEV 发动机状态：557842458 ENGINE_RUN_ACTIVE（0/1）、559939613 ENGINE_SPEED（rpm）。
        // 星光纯电没有发动机，读到 NaN/-1 时 Sample.engineOn() 为 false。
        s.engineRun = state(557842458, 3);
        s.engineRpm = read(559939613, 0, 12000);
        // Same indicator conditions used by the OEM status bar in its 440..622 slot.
        s.assistantIcon = state(557843376, 7) == 1 || state(557843377, 7) == 2
                || state(557843381, 7) == 2 || state(557843380, 7) == 2;
        // EV_REMAINING_ODOMETER. Xiangjing is capped at 250 km through CarModel so a
        // combined-range value (1100 km) is rejected instead of being read as EV range.
        s.instrumentKm = read(559939673, 0, CarModel.MAX_RANGE_KM);
        // 星光用 557842587=0 作为读取门槛。享境上若没有这个属性（读到 -1）就放行，
        // 只有明确读到 1 才按“数据无效”退回；否则缺这一个信号会让 SOC/里程全读不到。
        if (properties == null || state(557842587, 1) == 1) return s;
        s.odo = read(559939738, 0, 2000000);
        s.soc = read(559939647, 0, 100);   // POWER_BATTERY_SOC, same value as vehicle settings
        s.rawSoc = read(559939602, 0, 100);
        if (!Double.isFinite(s.soc)) s.soc = s.rawSoc;
        if (s.soc == 0 && s.rawSoc > 8) s.soc = Double.NaN; // bus initialization
        s.chargeState = state(557842451, 3);
        s.chargeLamp = state(557842501, 2);
        s.cc = state(557842559, 3);
        // 星光要求这两个有效位都为 0 才采信电流/电压；享境若没有这两个属性（-1），
        // 也允许读功率，只要明确读到 1（无效）才不读。
        if (state(557842445, 1) != 1 && state(557842447, 1) != 1) {
            double current = read(559939598, -900, 900), voltage = read(559939600, 100, 600);
            s.currentA = current;
            s.voltageV = voltage;
            s.kw = current * voltage / 1000;
        }
        // VEHICLE_SPEED_AVERAGE_DRIVEN_ABS, the only live speed on this car.
        if (s.gear > 0 && s.gear != 10) s.speed = read(559940320, 0, 400);
        s.discharge = read(559939606, 0, 10000);
        s.recovery = read(559939607, 0, 10000);
        if (s.time - lastCheck > 15000 || s.time < lastCheck) {
            // 559939700 在 VHAL 的 VehicleProperty 枚举里叫 AVERAGE_POWER_CONSUMPTION_50KM，
            // 是仪表近 50 km 平均电耗（kWh/100km），不是油耗：享境 HEV 行驶实测 4.9~5.8，
            // 正好等于 App 自己按电池功率算出的近 50 km 窗口电量 2.6 kWh，两者对得上。
            // 它在星光上也是同一个含义，所以恢复为电耗的仪表参考值（仅在没有自测数据时兜底）。
            lastFactory = read(559939700, 0.1, 99.9);
            ratedKwh = read(559939605, 10, 120);
            // 享境 PHEV 的燃油信号（VHAL VehicleProperty 枚举名）：
            //   559939761 AVERAGE_FUEL_CONSUMPTION_IC  仪表平均油耗 L/100km（实车 3.3~3.5，随行驶变化）
            //   559939760 DISTANCE_TO_EMPTY_IC         仪表燃油续航 km（实车 265）
            //   559941251 FUEL_LEVEL_PERCENT           油量 %（实车 22.7~25.1；557844098=1 表示无效）
            // 同段 0x2160 的 AVERAGE_FUEL_CONSUMPTION_50KM(559939689)、CUMULATIVE_AVERAGE_FUEL_CONSUMPTION
            // (559939691)、FUEL_VEHICLE_REMAINING_ODOMETER(559939694) 以及标准的 FUEL_LEVEL(291504903=15000)、
            // RANGE_REMAINING(291504904=50000) 在实车上都是常数 0/占位值，不采用。
            // 星光纯电没有这些信号，读到 NaN，界面不显示油耗。
            lastFuelAvg = read(559939761, 0, 50);
            lastFuelKm = read(559939760, 0, 2000);
            lastFuelPct = state(557844098, 1) == 1 ? Double.NaN : read(559941251, 0, 100);
            lastCheck = s.time;
        }
        s.ratedKwh = ratedKwh;
        s.availableKwh = read(559939601, 0, 120);
        s.factoryAvg = lastFactory;
        s.fuelAvg = lastFuelAvg;
        s.fuelKm = lastFuelKm;
        s.fuelPct = lastFuelPct;
        return s;
    }
}
