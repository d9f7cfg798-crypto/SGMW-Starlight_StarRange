package com.sgmwstarlight.starrange;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Only aggregate statistics, in the application's private data directory. The
 * current trip and its curve live in a second file, so an older version can still
 * read trips.bin.
 */
final class TripStore {
    private interface Body { void write(DataOutputStream out) throws IOException; }
    private final AtomicFile file, journeys, tripLog, chargeLog, healthLog, fuelLog, curveLog;
    TripStore(Context c) {
        file = new AtomicFile(new File(c.getFilesDir(), "trips.bin"));
        journeys = new AtomicFile(new File(c.getFilesDir(), "journey.bin"));
        tripLog = new AtomicFile(new File(c.getFilesDir(), "trip_history.bin"));
        chargeLog = new AtomicFile(new File(c.getFilesDir(), "charge_history.bin"));
        healthLog = new AtomicFile(new File(c.getFilesDir(), "health_history.bin"));
        fuelLog = new AtomicFile(new File(c.getFilesDir(), "fuel_history.bin"));
        curveLog = new AtomicFile(new File(c.getFilesDir(), "charge_curve.bin"));
    }

    /** 充电记录：文件缺失或损坏时从空表开始，不影响其它统计。 */
    ChargeHistory loadCharges() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(chargeLog.openRead()))) {
            return ChargeHistory.read(input);
        } catch (FileNotFoundException first) {
            return new ChargeHistory();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore charge history", e);
            return new ChargeHistory();
        }
    }

    /** 电池健康度标定样本；缺失时待标定。 */
    HealthEstimator loadHealth() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(healthLog.openRead()))) {
            return HealthEstimator.read(input);
        } catch (FileNotFoundException first) {
            return new HealthEstimator();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore health history", e);
            return new HealthEstimator();
        }
    }

    /** 燃油续航估算状态；缺失时从先验 4.8 L/100km 重新学习。 */
    FuelModel loadFuel() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(fuelLog.openRead()))) {
            return FuelModel.read(input);
        } catch (FileNotFoundException first) {
            return new FuelModel();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore fuel history", e);
            return new FuelModel();
        }
    }

    ChargeCurve loadCurve() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(curveLog.openRead()))) {
            return ChargeCurve.read(input);
        } catch (FileNotFoundException first) {
            return new ChargeCurve();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore charge curve", e);
            return new ChargeCurve();
        }
    }

    void saveExtras(ChargeHistory charges, HealthEstimator health, FuelModel fuel, ChargeCurve curve) {
        if (charges != null) write(chargeLog, charges::write);
        if (health != null) write(healthLog, health::write);
        if (fuel != null) write(fuelLog, fuel::write);
        if (curve != null) write(curveLog, curve::write);
    }

    /** 最近 30 条已完成行程的汇总；文件缺失或损坏时从空表开始，不影响其它统计。 */
    TripHistory loadTripHistory() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(tripLog.openRead()))) {
            return TripHistory.read(input);
        } catch (FileNotFoundException first) {
            return new TripHistory();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore trip history", e);
            return new TripHistory();
        }
    }

    RangeModel load() {
        try (DataInputStream input = new DataInputStream(file.openRead())) {
            return RangeModel.read(input);
        } catch (FileNotFoundException first) {
            return new RangeModel();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore local statistics", e);
            return new RangeModel();
        }
    }

    Journey loadJourney() {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(journeys.openRead()))) {
            return Journey.read(input);
        } catch (FileNotFoundException first) {
            return new Journey();
        } catch (IOException e) {
            Log.w("StarRange", "Cannot restore the current trip", e);
            return new Journey();
        }
    }

    void save(RangeModel m, Journey j) {
        save(m, j, null);
    }

    void save(RangeModel m, Journey j, TripHistory history) {
        if (m == null || m.lastTime == 0) return;
        write(file, m::write);
        write(journeys, j::write);
        if (history != null) write(tripLog, history::write);
    }

    private static void write(AtomicFile target, Body body) {
        FileOutputStream stream = null;
        try {
            stream = target.startWrite();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            body.write(out);
            out.flush();
            target.finishWrite(stream);
        } catch (IOException e) {
            if (stream != null) target.failWrite(stream);
            Log.w("StarRange", "Cannot save local statistics", e);
        }
    }
}
