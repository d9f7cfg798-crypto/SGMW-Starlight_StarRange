package com.sgmwstarlight.starrange;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * 开机自启 + 守护。
 * 开机/升级后由系统广播拉起服务；另外每 10 分钟一个轻量闹钟做守活：
 * 服务活着时这次广播只是空跑一次 onStartCommand，被系统清掉就自动再拉起来。
 */
public final class Boot extends BroadcastReceiver {
    private static final String TAG = "StarRange";
    private static final String KEEPALIVE = "com.sgmwstarlight.starrange.KEEPALIVE";
    private static final long EVERY = 10 * 60 * 1000L;

    private static boolean enabled(Context c) {
        return c.getSharedPreferences("settings", 0).getBoolean("enabled", true);
    }

    static void startIfEnabled(Context c) {
        if (!enabled(c)) return;
        schedule(c);
        Intent i = new Intent(c, RangeService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (RuntimeException e) {
            // 个别系统版本会拒绝后台启动，留给下一次守活闹钟重试
            Log.w(TAG, "Startup request refused, retry on next keepalive", e);
        }
    }

    /** 排一个 10 分钟周期的守活闹钟；同一个 PendingIntent 重复调用只会覆盖，不会重复排队。 */
    static void schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (am == null) return;
        Intent i = new Intent(c, Boot.class).setAction(KEEPALIVE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(c, 0, i, flags);
        try {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + EVERY, EVERY, pi);
        } catch (RuntimeException e) {
            Log.w(TAG, "Keepalive schedule failed", e);
        }
    }

    @Override public void onReceive(Context c, Intent i) {
        String action = i == null ? null : i.getAction();
        if (KEEPALIVE.equals(action)) {
            if (enabled(c)) startIfEnabled(c);
            return;
        }
        Log.i(TAG, "Startup broadcast " + action);
        startIfEnabled(c);
    }
}
