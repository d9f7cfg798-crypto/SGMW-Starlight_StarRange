package com.sgmwstarlight.starrange;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * 充电曲线：记录一次充电的 1 秒采样（SOC / 功率 / 电流 / 电压），只保留当前或最近一次会话。
 * 超过 MAX_POINTS 隔点稀释（时间戳保留，曲线形状不变），避免慢充几小时也无限增长。
 * 采样线程写，界面线程读快照；方法加锁，快照不可变。
 */
final class ChargeCurve {
    private static final int MAGIC = 0x53434301, VERSION = 1;
    static final int MAX_POINTS = 3600;

    static final class Snap {
        final long start, end;
        final boolean open;
        final int n;
        final float[] sec, soc, kw, amp, volt;

        Snap(long start, long end, boolean open, int n, float[] sec, float[] soc,
             float[] kw, float[] amp, float[] volt) {
            this.start = start; this.end = end; this.open = open; this.n = n;
            this.sec = sec; this.soc = soc; this.kw = kw; this.amp = amp; this.volt = volt;
        }
    }

    private long start, end;
    private boolean open;
    private int n;
    private float[] sec = new float[256], soc = new float[256], kw = new float[256],
            amp = new float[256], volt = new float[256];
    private Snap cache = new Snap(0, 0, false, 0, new float[0], new float[0], new float[0],
            new float[0], new float[0]);
    private boolean dirty;

    synchronized boolean isOpen() { return open; }

    /** 开始新一次充电曲线（旧曲线被替换）。 */
    synchronized void reset(long time) {
        start = time;
        end = 0;
        open = true;
        n = 0;
        dirty = true;
    }

    /** 追加一秒采样；时间戳相对开始时间（秒）。 */
    synchronized void append(long time, double socV, double kwV, double ampV, double voltV) {
        if (!open) return;
        if (n >= MAX_POINTS) decimate();
        if (n == sec.length) grow();
        sec[n] = (float) Math.max(0, (time - start) / 1000.0);
        soc[n] = (float) socV;
        kw[n] = (float) kwV;
        amp[n] = (float) ampV;
        volt[n] = (float) voltV;
        n++;
        dirty = true;
    }

    synchronized void finish(long time) {
        if (!open) return;
        end = time;
        open = false;
        dirty = true;
    }

    private void decimate() {
        int m = 0;
        for (int i = 0; i < n; i += 2) {
            sec[m] = sec[i];
            soc[m] = soc[i];
            kw[m] = kw[i];
            amp[m] = amp[i];
            volt[m] = volt[i];
            m++;
        }
        n = m;
    }

    private void grow() {
        int cap = Math.max(64, sec.length * 2);
        sec = copy(sec, cap);
        soc = copy(soc, cap);
        kw = copy(kw, cap);
        amp = copy(amp, cap);
        volt = copy(volt, cap);
    }

    private static float[] copy(float[] src, int cap) {
        float[] out = new float[cap];
        System.arraycopy(src, 0, out, 0, src.length);
        return out;
    }

    /** 界面线程用的不可变快照；没变化时复用同一个对象。 */
    synchronized Snap snap() {
        if (dirty) {
            float[] c = new float[n];
            System.arraycopy(sec, 0, c, 0, n);
            float[] s = new float[n];
            System.arraycopy(soc, 0, s, 0, n);
            float[] k = new float[n];
            System.arraycopy(kw, 0, k, 0, n);
            float[] a = new float[n];
            System.arraycopy(amp, 0, a, 0, n);
            float[] v = new float[n];
            System.arraycopy(volt, 0, v, 0, n);
            cache = new Snap(start, end, open, n, c, s, k, a, v);
            dirty = false;
        }
        return cache;
    }

    synchronized void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeLong(start);
        out.writeLong(end);
        out.writeBoolean(open);
        out.writeInt(n);
        for (int i = 0; i < n; i++) {
            out.writeFloat(sec[i]);
            out.writeFloat(soc[i]);
            out.writeFloat(kw[i]);
            out.writeFloat(amp[i]);
            out.writeFloat(volt[i]);
        }
    }

    static ChargeCurve read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("bad charge curve");
        if (in.readInt() != VERSION) throw new IOException("bad charge curve version");
        ChargeCurve c = new ChargeCurve();
        c.start = in.readLong();
        c.end = in.readLong();
        c.open = in.readBoolean();
        int count = in.readInt();
        if (count < 0 || count > MAX_POINTS) throw new IOException("bad charge curve count");
        if (count > c.sec.length) {
            c.sec = new float[count]; c.soc = new float[count]; c.kw = new float[count];
            c.amp = new float[count]; c.volt = new float[count];
        }
        for (int i = 0; i < count; i++) {
            c.sec[i] = in.readFloat();
            c.soc[i] = in.readFloat();
            c.kw[i] = in.readFloat();
            c.amp[i] = in.readFloat();
            c.volt[i] = in.readFloat();
            if (!(c.sec[i] >= 0)) throw new IOException("bad charge curve point");
        }
        c.n = count;
        c.dirty = true;
        return c;
    }
}
