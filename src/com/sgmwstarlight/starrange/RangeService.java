package com.sgmwstarlight.starrange;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Locale;

public final class RangeService extends Service {
    private static final String TAG = "StarRange";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("RangeSampler");
    private final VehicleReader car = new VehicleReader();
    private Handler worker;
    private WallpaperTone wallpaper;
    private StatusContext status;
    private BluetoothCalls calls;
    private Overlay overlay;
    private TripStore store;
    private TripLog trips;
    private TripHistory tripHistory;
    private RangeModel model;
    private Journey journey;
    private PowerManager power;
    private PowerManager.WakeLock chargeLock;
    private boolean holdingCharge;
    private Reading published;
    private volatile boolean stopped;
    private boolean reversing, foreground, assistantIcon, driveSampling;
    private double sessionRecovered;
    private long saved, goodAt, nextSample;
    private volatile String diagnostics = "waiting for vehicle";
    static volatile Reading latest = Reading.MISSING;
    // Copied for the open app window only. The overlay does not need the curve.
    static volatile Journey.Snapshot journeys;
    static volatile boolean watched;
    private SharedPreferences prefs;
    private volatile boolean widgetEnabled;
    private static final String CHANNEL = "range";

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "里程记录", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, CHANNEL).setContentTitle("里程记录")
                .setContentText("正在本机统计电耗和里程").setSmallIcon(R.drawable.ic_range)
                .setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true).build();
        startForeground(27, n);
        power = getSystemService(PowerManager.class);
        // 充电中保持采样（1 秒一次），拔枪即释放；只限充电期间持有。
        chargeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StarRange:charge");
        chargeLock.setReferenceCounted(false);
        thread.start();
        worker = new Handler(thread.getLooper());
        status = new StatusContext(this);
        overlay = new Overlay(this, main, () -> startActivity(new Intent(this, MainActivity.class)
                .setAction(MainActivity.SHOW_MILEAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        calls = new BluetoothCalls(this, main, overlay::setCalling);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        widgetEnabled = prefs.getBoolean("widget", true);
        prefs.registerOnSharedPreferenceChangeListener(changes);
        store = new TripStore(this);
        trips = new TripLog(getFilesDir());
        wallpaper = new WallpaperTone(this, main, worker, overlay::setTone);
        wallpaper.bind();
        for (String key : StatusContext.KEYS)
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(key), false, observer);
        try {
            for (String key : StatusContext.VOICE_KEYS)
                getContentResolver().registerContentObserver(Settings.Global.getUriFor(key), false, voiceObserver);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Voice state notifications unavailable", unavailable);
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_DATE_CHANGED);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_SHUTDOWN);
        registerReceiver(screen, f);
        worker.post(() -> {
            model = store.load();
            model.charges = store.loadCharges();
            model.health = store.loadHealth();
            model.fuel = store.loadFuel();
            model.curve = store.loadCurve();
            // 一次性清理：1/1、1/2 两条由关机全 0 帧误判的「休眠充电」记录，以及被它们污染的 SOH 样本。
            if (!prefs.getBoolean("cleanZeroFrame20270102", false)) {
                int removed = model.charges.dropBogus();
                // 健康度样本：只保留最近一条真实完整充电开始之后的（本次 12:20 起的真实充电标定）；
                // 更早的都是关机 0 帧带出来的脏样本。没有真实记录就整体清空，等下次充电重新标定。
                long since = model.charges.lastCompleteStart();
                int dropped;
                if (since > 0) dropped = model.health.keepFrom(since);
                else { dropped = model.health.size(); model.health.reset(); }
                prefs.edit().putBoolean("cleanZeroFrame20270102", true).apply();
                Log.i(TAG, "Dropped bogus sleep-charge records: " + removed + ", dirty SOH samples: " + dropped);
                store.saveExtras(model.charges, model.health, model.fuel, model.curve);
            }
            tripHistory = store.loadTripHistory();
            model.trips = tripHistory;
            model.fuel.trips = tripHistory;
            journey = store.loadJourney();
            journey.trips = tripHistory;
            AutoGrant.cleanUp();
            car.connect(this, worker);
            tick.run();
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void sample() {
        car.connect(this, worker);
        Sample s = car.sample();
        driveSampling = s.gear > 0 && s.gear != 10;
        reversing = s.gear == 14;
        assistantIcon = s.assistantIcon;
        long uptime = SystemClock.elapsedRealtime();
        if (model.accept(s)) {
            goodAt = uptime;
            if (Double.isFinite(model.flow.recovered)) sessionRecovered += model.flow.recovered;
            try {
                trips.record(s, model);
            } catch (RuntimeException e) {
                Log.w(TAG, "Trip log row skipped", e);
            }
            try {
                journey.power(Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 1),
                        SystemClock.elapsedRealtime() - SystemClock.uptimeMillis());
                journey.record(s, model);
            } catch (RuntimeException e) {
                Log.w(TAG, "Trip statistics skipped", e);
            }
            if (watched || journeys == null) journeys = journey.snapshot(model);
            holdCharge(model.charging);
            boolean save = model.important || uptime - saved > 30000;
            if (save) {
                store.save(model, journey, tripHistory);
                store.saveExtras(model.charges, model.health, model.fuel, model.curve);
                saved = uptime;
            }
            Reading next = new Reading(model);
            latest = next;
            if (!next.matches(published)) {
                published = next;
                main.post(() -> { if (!stopped) overlay.setReading(next); });
            }
            double average = model.history.average();
            diagnostics = "model=" + CarModel.NAME + String.format(Locale.US,
                    " soc=%.1f rawSoc=%.1f odo=%.4f gear=%d charge=%d/%d/%d power=%.3fkW out=%.2f in=%.2f " +
                    "remaining=%.2f full=%.2f learned=%.2f cycles=%d dayKm=%.3f sinceKm=%.3f hasCharge=%b " +
                    "windowKm=%.3f avg=%.2f sampleTime=%d cltc=%.1f available=%.2f rated=%.2f " +
                    "lastFull=%.2f usable=%.2f energyKm=%.2f rate=%.2f factory=%.2f historyKm=%.3f historyAvg=%.2f " +
                    "month=%d monthKm=%.3f monthKWh=%.3f widget=%b " +
                    "netWh=%.3f recoveredWh=%.3f sessionRecoveredKWh=%.4f plugged=%b " +
                    "fuelAvg=%.2f fuelKm=%.0f fuelPct=%.2f engine=%d rpm=%.0f hev=%b " +
                    "soh=%.1f chargeN=%d chargeNow=%b fuelEst=%.0f fuelRate=%.2f fuelSamples=%d fuelHevKm=%.1f lock=%b/%b",
                    s.soc, s.rawSoc, s.odo, s.gear, s.chargeState, s.chargeLamp, s.cc, s.kw, s.discharge, s.recovery,
                    model.remainingKm(), model.fullKm(), model.learnedKm, model.cycles, model.dailyKm,
                    model.sinceKm, model.hasCharge, model.energy.distance(), model.average(), s.time,
                    model.instrumentKm, model.availableKwh, model.ratedKwh, model.lastFullKwh, model.remainingKwh(),
                    model.energyKm(), model.rate(), s.factoryAvg, model.history.distance(), average,
                    model.month, model.monthlyKm, model.monthMeasured ? model.monthlyKwh : Double.NaN, widgetEnabled,
                    model.flow.net*1000, model.flow.recovered*1000, sessionRecovered, model.charging,
                    s.fuelAvg, s.fuelKm, s.fuelPct, s.engineRun, s.engineRpm, s.engineOn(),
                    model.soh(), model.charges.size(), model.charges.active(), model.fuelEstimateKm(),
                    model.fuel.learnedRate(), model.fuel.samples(), model.fuel.totalHevKm(),
                    holdingCharge, chargeLock.isHeld())
                    + String.format(Locale.US, "\n    trip km=%.3f minutes=%.1f kWh=%.3f regen=%.3f aux=%.3f park=%.3f bins=%d"
                    + " | since km=%.3f measured=%.3f kWh=%.3f detailKm=%.3f bins=%d | auxKw=%.2f speed=%.1f",
                    journey.trip.km, (journey.trip.end - journey.trip.start) / 60000.0, journey.trip.kwh,
                    journey.trip.regen, journey.trip.aux, journey.trip.park, journey.trip.bins.size(),
                    journey.since.km, journey.since.measuredKm, journey.since.kwh, journey.since.detailKm,
                    journey.since.bins.size(), journey.auxKw, s.speed)
                    + String.format(Locale.US, " | initial=%.1f prior=%.1f", model.initialKm, model.priorKm())
                    + tripSummary() + chargeSummary();
        } else if (uptime - goodAt > 5000) {
            diagnostics = "no valid sample, gear=" + s.gear + " odo=" + s.odo + " soc=" + s.soc;
            publishMissing();
        }
    }

    /** 已完成行程汇总（分场景修正的依据）的紧凑诊断。 */
    private String tripSummary() {
        if (tripHistory == null) return "";
        TripHistory.Trip last = tripHistory.last();
        return String.format(Locale.US,
                "\n    tripHist n=%d lastKm=%.1f lastMin=%.0f lastSpeed=%.0f lastRate=%.2f lastHevKm=%.1f lastFuel=%.2f" +
                " sceneKm=%.1f/%.1f/%.1f sceneRate=%.2f/%.2f/%.2f predEv=%.2f predFuel=%.2f" +
                "\n    pool km=%.1f hevKm=%.1f fuelAll=%.2f fuelScene=%.2f evErr=%.1f(%d) fuelErr=%.1f(%d) sohN=%d sohTrip=%d",
                tripHistory.size(), last == null ? Double.NaN : last.km,
                last == null ? Double.NaN : (last.end - last.start) / 60000.0,
                last == null ? Double.NaN : last.speed(), last == null ? Double.NaN : last.rate(),
                last == null ? Double.NaN : last.hevKm, last == null ? Double.NaN : last.fuel,
                tripHistory.scenarioKm(TripHistory.CITY), tripHistory.scenarioKm(TripHistory.MIXED),
                tripHistory.scenarioKm(TripHistory.HIGHWAY),
                tripHistory.scenarioRate(TripHistory.CITY), tripHistory.scenarioRate(TripHistory.MIXED),
                tripHistory.scenarioRate(TripHistory.HIGHWAY),
                last == null ? Double.NaN : last.predEvRate, last == null ? Double.NaN : last.predFuelRate,
                tripHistory.totalKm(), tripHistory.hevKmAll(model.lastTime),
                tripHistory.fuelRateAll(model.lastTime), tripHistory.fuelRateScene(0, model.lastTime),
                model.trips == null ? Double.NaN : tripHistory.evError(model.lastTime),
                tripHistory.evErrorCount(),
                model.trips == null ? Double.NaN : tripHistory.fuelError(model.lastTime),
                tripHistory.fuelErrorCount(),
                model.health.size(), model.health.countOfKind(3));
    }

    /** 充电记录摘要。 */
    private String chargeSummary() {
        if (model == null) return "";
        ChargeHistory.Charge c = model.charges.last();
        if (c == null)
            return String.format(Locale.US, "\n    charge n=%d totalKwh=%.2f", model.charges.size(),
                    model.charges.totalKwh());
        return String.format(Locale.US,
                "\n    charge n=%d totalKwh=%.2f last=%.1f->%.1f%% bms=%.2fkWh int=%.2fkWh km=%.0f->%.0f fast=%b",
                model.charges.size(), model.charges.totalKwh(), c.socStart, c.socEnd, c.bmsKwh(), c.intKwh,
                c.kmStart, c.kmEnd, c.fast);
    }

    /** 充电时持有唤醒锁，其它时候释放。 */
    private void holdCharge(boolean charging) {
        if (charging == holdingCharge) return;
        holdingCharge = charging;
        try {
            if (charging) chargeLock.acquire();
            else if (chargeLock.isHeld()) chargeLock.release();
        } catch (RuntimeException e) {
            Log.w(TAG, "Charge wake lock failed", e);
        }
    }

    private void publishMissing() {
        latest = Reading.MISSING;
        if (published != Reading.MISSING) {
            published = Reading.MISSING;
            main.post(() -> { if (!stopped) overlay.setReading(Reading.MISSING); });
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (stopped) return;
            worker.removeCallbacks(this);
            boolean awake = power.isInteractive();
            boolean show = awake && widgetEnabled && Settings.canDrawOverlays(RangeService.this);
            boolean isHome = false, canExpand = false;
            try {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextSample) {
                    boolean chargingNow = model != null && model.charging;
                    // 充电时 1 秒一次以取得准确的充电曲线；行驶时短采样抓刹车回收；息屏 10 秒。
                    nextSample = now + (chargingNow ? 1000 : awake ? (driveSampling ? 450 : 950) : 10000);
                    sample();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Sample failed", e);
                publishMissing();
            }
            if (show) {
                try {
                    canExpand = status.canExpand(reversing);
                    isHome = status.onHomePage();
                } catch (RuntimeException e) {
                    // A missing OEM setting or inaccessible usage data cannot hide the gauge.
                    Log.w(TAG, "Status context unavailable", e);
                }
            }
            boolean useWallpaper = isHome, shift = assistantIcon, details = canExpand;
            main.post(() -> {
                if (stopped) return;
                if (!foreground && useWallpaper) wallpaper.refresh();
                foreground = useWallpaper;
                // Check again after screen-on or missed firmware notifications.
                // Read on the same looper as voiceObserver so an older queued
                // vehicle sample can never undo a newer wake event.
                if (show && widgetEnabled) refreshVoice(false);
                overlay.sync(show && widgetEnabled, useWallpaper, shift, details);
            });
            boolean chargingNow = model != null && model.charging;
            if (!stopped) worker.postDelayed(this, awake || chargingNow ? 495 : 10000);
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (p, key) -> {
        if (stopped) return;
        widgetEnabled = p.getBoolean("widget", true);
        if (!widgetEnabled) overlay.release();
        overlay.readSettings();
        if (!widgetEnabled || !overlay.wantsVoicePosition()) calls.stop();
        else refreshVoice(true);
        worker.post(tick);
    };

    private void refreshVoice(boolean urgent) {
        if (!overlay.wantsVoicePosition()) return;
        overlay.setVoice(status.voiceState());
        calls.refresh(urgent);
    }

    // Wake events must not wait behind the vehicle property sampler.
    private final ContentObserver voiceObserver = new ContentObserver(main) {
        @Override public void onChange(boolean self) {
            if (!stopped && widgetEnabled && power.isInteractive()) refreshVoice(true);
        }
    };

    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean self) {
            if (!stopped) worker.post(tick);
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (stopped) return;
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) || Intent.ACTION_SHUTDOWN.equals(intent.getAction())) {
                overlay.suppress();
                worker.post(() -> {
                    store.save(model, journey, tripHistory);
                    store.saveExtras(model.charges, model.health, model.fuel, model.curve);
                });
            } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) wallpaper.refresh();
            worker.post(() -> { nextSample = 0; tick.run(); });
        }
    };

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        overlay.repaint();
    }
    @Override protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        if (args != null && args.length > 0 && "log".equals(args[0])) {
            int rows = 300;
            try {
                if (args.length > 1) rows = Math.max(1, Math.min(20000, Integer.parseInt(args[1])));
            } catch (NumberFormatException ignored) {
            }
            trips.print(writer, rows);
            return;
        }
        writer.println(overlay.info() + " phoneService=" + calls.state());
        writer.println(diagnostics);
    }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onDestroy() {
        stopped = true;
        prefs.unregisterOnSharedPreferenceChangeListener(changes);
        latest = Reading.MISSING;
        unregisterReceiver(screen);
        getContentResolver().unregisterContentObserver(observer);
        getContentResolver().unregisterContentObserver(voiceObserver);
        main.removeCallbacksAndMessages(null);
        worker.removeCallbacks(tick);
        overlay.release();
        calls.close();
        wallpaper.close();
        worker.post(() -> {
            store.save(model, journey, tripHistory);
            store.saveExtras(model.charges, model.health, model.fuel, model.curve);
            if (chargeLock != null && chargeLock.isHeld()) chargeLock.release();
            holdingCharge = false;
            car.close();
            thread.quitSafely();
        });
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
