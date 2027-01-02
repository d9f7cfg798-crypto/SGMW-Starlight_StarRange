package com.sgmwstarlight.starrange;

import java.io.*;
import java.time.*;
import java.util.TimeZone;

public class RangeTest {
    private static final long T = Instant.parse("2026-12-17T04:00:00Z").toEpochMilli();
    private static final double O = 10000.0625;
    private static int checks = 0;
    private static void ok(boolean b, String reason) {
        if (!b) throw new AssertionError(reason);
        checks++;
    }
    private static void same(double a, double b) {
        ok(Math.abs(a-b) <= 1e-5, a+" != "+b);
    }
    private static Sample row(double seconds, double km, double soc) {
        Sample s = new Sample();
        s.odo = O + km;
        s.soc = s.rawSoc = soc;
        s.time = T + Math.round(seconds*1000);
        s.gear = 10; s.chargeState = s.chargeLamp = s.cc = 0;
        return s;
    }
    private static void push(RangeModel m, Sample s) {
        if (!m.accept(s)) throw new AssertionError("Rejected " + s.time + " " + s.odo + " " + s.soc);
    }
    private static byte[] save(RangeModel m) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        m.write(new DataOutputStream(b));
        return b.toByteArray();
    }
    private static RangeModel restore(byte[] b) throws Exception {
        return RangeModel.read(new DataInputStream(new ByteArrayInputStream(b)));
    }
    private static void gauge() throws Exception {
        RangeModel m = new RangeModel();
        push(m, row(0,0,46));
        same(m.remainingKm(),174.8);
        ok(new Reading(m).remaining.equals("175"), "rounded partial first reading");
        ok(!m.hasCharge && Double.isNaN(m.average()), "don't invent history");
        push(m, row(60,0,45));
        same(m.remainingKm(),171);
        push(m, row(120,1,45));
        same(m.remainingKm(),170);
        push(m, row(240,3.8,44));
        same(m.remainingKm(),167.2); // no double counting
        same(m.dailyKm,3.8); same(m.sinceKm,3.8);
        RangeModel reboot = restore(save(m));
        same(reboot.remainingKm(),167.2);
        push(reboot, row(301,4.8,44));
        same(reboot.remainingKm(),166.2);
        same(reboot.sinceKm,4.8);
        ok(!m.accept(row(241,4,150)), "reject SOC sentinel");
        ok(!m.accept(row(241,4,0)), "reject sudden bus drop");
        ok(!m.accept(row(241,1,44)), "reject odometer reversal");
        ok(!m.accept(row(241,1000,44)), "reject odometer jump");
        ok(!m.accept(row(241,Double.NaN,44)), "reject NaN");
        same(m.sinceKm,3.8);
        push(m,row(14400,150,0)); same(m.remainingKm(),0);
        byte[] current = save(m);
        byte[] previous = java.util.Arrays.copyOf(current, current.length-77-16);
        previous[3] = 3;
        same(restore(previous).remainingKm(),0);
        previous[3] = 2;
        same(restore(java.util.Arrays.copyOf(previous,previous.length-24)).remainingKm(),0);
        previous[3] = 1;
        same(restore(java.util.Arrays.copyOf(previous,previous.length-40)).remainingKm(),0);
        try { restore(new byte[]{1,2,3}); throw new AssertionError("truncated"); }
        catch (IOException expected) { checks++; }
    }
    private static void day() {
        RangeModel m = new RangeModel();
        push(m,row(0,0,80));
        push(m,row(43199.5,160,40));
        same(m.dailyKm,160);
        push(m,row(43200.5,160.02,40));
        same(m.dailyKm,0.01); same(m.sinceKm,160.02);
        push(m,row(43260.5,161.02,40));
        same(m.dailyKm,1.01);
        push(m,row(150000,161.02,40));
        same(m.dailyKm,0); same(m.sinceKm,161.02);
    }
    private static void learning() throws Exception {
        RangeModel m = new RangeModel();
        push(m,row(0,0,100)); same(m.remainingKm(),380);
        push(m,row(7200,160,50));
        ok(m.fullKm()<380 && m.fullKm()>320, "provisional full range");
        same(m.learnedKm,380);
        push(m,row(14400,288,10));
        same(m.fullKm(),341);
        Sample s = row(14410,288,10); s.chargeState = 3; s.kw = -55;
        push(m,s);
        ok(m.charging && m.cycles==1, "fast charge");
        same(m.sinceKm,288);
        same(m.learnedKm,341); same(m.dailyKm,288);
        m = restore(save(m));
        s = row(15000,288,64); s.chargeState=3; push(m,s);
        same(m.remainingKm(),218.24); same(m.cycles,1);
        same(m.sinceKm,288);
        s = row(16200,288,100); s.chargeState=2; push(m,s);
        same(m.sinceKm,0); same(m.dailyKm,288); same(m.remainingKm(),341);
        ok(m.hasCharge && !m.charging, "completed");
        s = row(16201,288.01,100); s.chargeState=2; push(m,s);
        same(m.sinceKm,0.01);
        push(m,row(34200,648,10));
        s=row(34201,648,10); s.chargeState=1; push(m,s);
        same(m.cycles,2); same(m.learnedKm,341*0.65+400*0.35);
        s=row(34300,648,11); s.chargeLamp=1; push(m,s);
        ok(m.charging,"lamp means still charging");
        s=row(34400,648,12); s.cc=2; push(m,s);
        ok(m.charging,"connector confirmed charging");
        push(m,row(34401,648,12));
        same(m.sinceKm,0); same(m.dailyKm,648);
        push(m,row(34501,650,11));
        same(m.sinceKm,2);
        s=row(34502,650,11); s.chargeState=1; push(m,s);
        push(m,row(35501,650,21));
        same(m.sinceKm,0); same(m.cycles,2);
    }
    private static void parked() throws Exception {
        RangeModel m = new RangeModel();
        push(m,row(0,0,70));
        push(m,row(3600,50,55));
        Sample recovery = row(3660,51,57);
        recovery.gear=12; recovery.kw=-18; push(m,recovery);
        same(m.sinceKm,51);
        push(m,row(3690,51,57));
        push(m,row(4290,51,58)); same(m.sinceKm,51);
        m=restore(save(m));
        push(m,row(14290,51,90)); // charge during sleep
        same(m.sinceKm,0); same(m.dailyKm,51); same(m.cycles,0); same(m.remainingKm(),342);
        push(m,row(14400,52,90)); same(m.sinceKm,1);
        Sample cable=row(14470,52,90); cable.cc=1; push(m,cable); same(m.sinceKm,1);
    }
    private static void energy() throws Exception {
        RangeModel m = new RangeModel();
        for (int i=0; i<=3600; i++) {
            Sample s=row(i,i/60.0,100-i/240); s.kw = 9; s.gear=12;
            push(m,s);
            if (i==120) ok(Double.isNaN(m.average()),"no early samples");
            if (i==180) same(m.average(),15);
        }
        same(m.energy.distance(),50); same(m.average(),15);
        same(m.history.distance(),60); same(m.history.average(),15);
        same(restore(save(m)).average(),15);
        for (int i=3601; i<=3660; i++) {
            Sample s=row(i,i/60.0,85); s.kw=-9; s.gear=12; push(m,s);
        }
        same(m.average(),(49*0.15-59*9.0/3600)/50*100);
        same(m.history.average(),(60*0.15-59*9.0/3600)/61*100);
        double before=m.average();
        Sample plug=row(3661,61,85); plug.chargeState=1; plug.kw=-10; push(m,plug);
        push(m,row(7200,61,92)); same(m.average(),before);
        RecentEnergy window = new RecentEnergy();
        window.add(50,5); window.add(0.5,0.15);
        same(window.distance(),50); same(window.average(),10.2);
        window.add(50,10); same(window.average(),20);
        window.add(3,Double.NaN);
        ok(Double.isNaN(window.average()),"no misleading zeros on missing data");
        window.add(3,0.45);
        same(window.average(),15); same(window.measuredDistance(),3);
        RangeModel counters = new RangeModel();
        for (int i=0;i<=6;i++) {
            Sample s=row(30*i,0.5*i,80); s.discharge=0.1*i; s.recovery=0.02*i;
            push(counters,s);
        }
        same(counters.average(),16);
    }
    private static Sample measured(double seconds, double km, double soc, double kwh) {
        Sample s = row(seconds,km,soc);
        s.availableKwh=kwh;
        s.ratedKwh=54.6;
        s.instrumentKm=228/45.0*soc; // CLTC, 75% of it is 380 km per full pack
        return s;
    }
    private static void dynamic() throws Exception {
        RangeModel m=new RangeModel();
        Sample live = measured(0,0,45,22.4);
        push(m,live);
        same(m.remainingKm(),171);
        Reading first=new Reading(m);
        ok(first.distance(true).equals("228") && first.distance(false).equals("171"),"read the cluster signal");
        ok(Double.isNaN(m.lastFullKwh),"don't extrapolate full capacity from partial SOC");
        double prior=100*(22.4/0.45)/380;
        same(m.priorRate(),prior); same(m.rate(),prior);
        same(m.fullKm(),380); same(m.energyWeight(),1);
        m.energy.add(3,0.45);
        same(m.rate(),prior+0.03*(15-prior));
        same(m.energyKm(),100*22.4/m.rate());
        same(m.remainingKm(),171); // Updating a target alone cannot debit range.
        m.energy.add(27,4.05);
        same(m.rate(),prior+0.30*(15-prior));
        double baseline=171;
        same(m.remainingKm(),baseline);
        for(int i=1;i<60;i++)push(m,measured(i,0,45,22.4));
        same(m.remainingKm(),baseline);
        same(restore(save(m)).remainingKm(),baseline);
        m.energy.add(50,10);
        same(m.rate(),prior+0.5*(20-prior));
        same(m.energyKm(),100*22.4/m.rate());
        same(m.remainingKm(),baseline);
        push(m,measured(60,0.01,45,22.4));
        ok(m.remainingKm()<baseline-0.01 && baseline-m.remainingKm()<=0.02501,
                "higher recent consumption steers range by at most 2.5 km per km");
        push(m,measured(61,0.02,45,22.3));
        same(m.energyKm(),100*22.3/m.rate());
        push(m,measured(62,0.02,45,0)); same(m.energyWeight(),0);
        push(m,measured(63,0.02,45,100)); same(m.energyWeight(),0);
        push(m,measured(64,0.02,45,Double.NaN)); same(m.energyWeight(),0);
        push(m,row(65,0.02,45)); ok(new Reading(m).distance(true).equals("—"),"no fake CLTC");
        double beforeCoast=m.remainingKm();
        m.energy.add(50,-0.3); push(m,measured(66,0.02,45,22.4));
        same(m.rate(),0.8*m.priorRate()); // a net descent is bounded, never infinite range
        same(m.remainingKm(),beforeCoast);
        Sample charging=measured(67,0.02,45,22.4);charging.chargeState=1;push(m,charging);
        Sample full=measured(7500,0.02,100,52.1); full.chargeState=2; push(m,full);
        same(m.lastFullKwh,52.1);
        same(restore(save(m)).lastFullKwh,52.1);
        push(m,measured(17000,250,0,0));
        same(m.remainingKm(),0);
        ok(Reading.message(true,false).equals("将显示车辆仪表屏续航里程"),"CLTC feedback");
        ok(Reading.message(false,false).equals("将根据车辆实时状态显示预估续航里程"),"estimate feedback");
    }

    // Same odometer and SOC trajectory, different net battery use. No deep cycles.
    private static RangeModel trip(double rate, boolean full) {
        RangeModel m = new RangeModel();
        for (int i=0;i<=60;i++) {
            Sample s=measured(60*i,i,100-i/3.8,52-i*rate/100);
            if (i==0 && full) s.chargeState=2;
            s.gear=12; s.discharge=i*(rate+2)/100; s.recovery=i*0.02;
            push(m,s);
            if (i==9) {
                ok(Double.isNaN(m.history.average()),"no long-term rate from 9 km");
                ok(Math.abs(m.fullKm()-380)<0.03*380,"early trips move the 380 km prior only slightly");
            }
        }
        same(m.history.average(),rate);
        same(m.history.distance(),60);
        same(m.cycles,0);
        return m;
    }

    // Expected blended kWh/100km: the prior fades from 50 km to 0 as distance is learned.
    private static double blend(double prior, double longRate, double longKm, double recent, double share) {
        double priorKm=Math.max(0,50-longKm);
        double base=(priorKm*prior+longKm*longRate)/(priorKm+longKm);
        return base+share*(Math.max(0.6*base,Math.min(1.6*base,recent))-base);
    }

    private static void longTerm() throws Exception {
        RangeModel low=trip(12,true), high=trip(18,true), provisional=trip(12,false);
        same(low.fullKm(),5200/blend(5200/380.0,12,60,12,0.5));
        same(high.fullKm(),5200/blend(5200/380.0,18,60,18,0.5));
        ok(provisional.fullKm()>380 && Double.isNaN(provisional.lastFullKwh),"low use raises range before any full charge");
        ok(high.fullKm()<380 && low.fullKm()>380,"both sides of 380");
        ok(low.remainingKm()>high.remainingKm(),"remaining tracks consumption");
        double result=low.fullKm();
        low=restore(save(low));
        same(low.fullKm(),result); same(low.history.distance(),60);
        for (int i=1;i<=120;i++) {
            Sample idle=measured(3600+i,60,100-60/3.8,44.8); idle.kw=1; push(low,idle);
        }
        same(low.history.average(),12); same(low.fullKm(),result);
        Sample plug=measured(3721,60,85,44.8); plug.chargeState=1; plug.kw=-45;
        push(low,plug); ok(new Reading(low).charging,"pulse on charge");
        plug=measured(3722,60,85,44.8); plug.chargeState=1; plug.kw=-40; push(low,plug);
        Sample full=measured(5200,60,100,52); full.chargeState=2; push(low,full);
        ok(!new Reading(low).charging,"pulse stops on finish");
        same(low.history.distance(),60); same(low.history.average(),12);
        same(low.remainingKm(),result); same(low.remainingKm(),low.fullKm());
        same(low.energyKm(),low.fullKm()); same(low.cycles,0);
        push(low,measured(5260,61,100,52)); // missing power and counters
        // The target is unchanged here, so a tenth of the 1 km gap comes back.
        ok(low.remainingKm()<=result-0.9+1e-9 && low.remainingKm()>=result-2.5-1e-9,
                "an unmeasured km debits about its distance, correction at most 1.5 km");
        same(low.history.distance(),60);
        Sample baseline=measured(5270,61,99,51.9);
        baseline.discharge=baseline.recovery=0; push(low,baseline);
        for(int i=1;i<=30;i++) {
            Sample s=measured(5270+60*i,61+i,99-i/3.8,51.9-i*0.20);
            s.discharge=i*0.20; s.recovery=0; push(low,s);
        }
        same(low.history.distance(),90); same(low.history.average(),100*(7.2+6)/90);
        ok(low.fullKm()<result,"higher use on a later trip brings full range down");
        plug=measured(7100,91,91,46); plug.chargeState=3; push(low,plug);
        push(low,measured(8000,91,95,49));
        same(low.lastFullKwh,52); same(low.history.distance(),90);
        same(restore(save(low)).history.average(),low.history.average());

        // An older app stores only the recent window. Import once and preserve a full reading.
        byte[] newFile=save(high);
        byte[] old=java.util.Arrays.copyOf(newFile,newFile.length-77-16); old[3]=3;
        RangeModel migrated=restore(old);
        same(migrated.history.distance(),50); same(migrated.history.average(),18);
        same(migrated.lastFullKwh,52); same(migrated.sinceKm,60);
        same(restore(save(migrated)).history.distance(),50);
        try { restore(java.util.Arrays.copyOf(newFile,newFile.length-17)); throw new AssertionError("truncated history"); }
        catch (IOException expected) { checks++; }
        // Only the appended starting value is cut: the statistics must survive.
        same(restore(java.util.Arrays.copyOf(newFile,newFile.length-1)).history.distance(),60);

        EnergyHistory history=new EnergyHistory();
        history.add(1000,130,false); history.add(0,2,true);
        same(history.average(),13);
        history.add(0,0.02,false); history.add(1,0.11,false);
        same(history.average(),13);
        history.add(0,10,false); history.chargeBoundary(); history.add(1,0.13,false);
        same(history.average(),13);
        history.add(1,Double.NaN,false); same(history.distance(),1002);
        history.add(100,20,false);
        same(history.average(),100*150.0/1100);
        history.capacity(54.6,52); history.capacity(54.6,50);
        same(history.fullKwh(),51.5); same(history.evidence(),1000);
        history.add(100,-300,false);
        ok(Double.isNaN(history.average()) && history.evidence()==0,"implausible history is not evidence");
        System.out.printf("60 km, 52 kWh, 12 vs 18 kWh/100km: %.2f vs %.2f km (before 380)%n",result,high.fullKm());
    }

    private static void barVisibility() {
        long[] clock = {1000};
        BarVisibility v = new BarVisibility(() -> clock[0]);
        v.enabled=true;
        v.detailsAllowed=BarVisibility.canExpand(false,1,1,0);
        ok(!v.gauge() && !v.card(),"no flash before first insets");
        v.systemBar=true;
        ok(v.gauge() && v.card(),"normal launcher");
        v.detailsAllowed=BarVisibility.canExpand(false,0,1,0);
        ok(v.gauge() && !v.card(),"360 mini view leaves status icons visible");
        ok(v.passTouchesThrough(),"side mode keeps existing AVM touch behavior");
        v.systemBar=false;
        ok(!v.gauge() && !v.card(),"fullscreen 360 hides both");
        v.systemBar=true;
        ok(v.gauge() && !v.card(),"return to 360 mini view with AVM still on");
        v.detailsAllowed=BarVisibility.canExpand(true,1,1,0);
        ok(v.gauge() && !v.card(),"reverse with visible system bar");
        v.detailsAllowed=BarVisibility.canExpand(false,1,0,0);
        ok(v.gauge() && !v.card(),"gear transition cannot hide gauge");
        v.detailsAllowed=BarVisibility.canExpand(false,1,1,1);
        ok(v.gauge() && !v.card(),"parking assist only suppresses details");
        v.detailsAllowed=BarVisibility.canExpand(false,1,1,0);
        ok(v.gauge() && v.card(),"camera closed");
        v.systemBar=false;
        ok(!v.gauge() && !v.card(),"fullscreen media");
        v.enabled=false;
        v.systemBar=true;
        ok(!v.gauge() && !v.card(),"display off or no overlay permission");
        v.enabled=true;
        ok(v.gauge() && v.card(),"display on");
        ok(v.left(false)==444 && v.left(true)==642,"beside voice respects driving indicator");
        v.cover=true;
        v.voice=BarVisibility.voice(-1,1,0);
        ok(!v.overVoice() && v.gauge() && v.left(false)==444,"no wake data, keep voice reachable");
        v.voice=BarVisibility.voice(0,1,0);
        ok(v.overVoice() && v.gauge() && v.card(),"idle voice visible");
        ok(v.left(true)==124 && v.left(false)==124,"position fixed over the 300 px voice pill");
        v.voice=BarVisibility.voice(1,1,0);
        ok(!v.gauge() && !v.card(),"wake even when normal pill is still visible");
        v.systemBar=false;
        v.voice=BarVisibility.voice(0,1,0);
        ok(!v.gauge() && !v.card(),"do not return in full screen");
        v.systemBar=true;
        v.yielding=true;
        ok(!v.gauge() && !v.card(),"voice window return animation");
        v.yielding=false;
        ok(v.gauge() && v.card(),"restore after voice");
        v.voice=BarVisibility.voice(0,1,1);
        ok(!v.gauge() && !v.card(),"yield to system card");
        v.voice=BarVisibility.voice(0,0,0);
        ok(!v.gauge(),"do not appear while original window is absent");
        v.voice=BarVisibility.voice(1,0,1);
        ok(v.voice==BarVisibility.Voice.AWAKE && !v.gauge(),"wake takes precedence over card handoff");
        v.cover=false;
        ok(v.gauge() && v.card() && v.left(false)==444,"original mode remains independent");
        v.cover=true;
        v.voice=BarVisibility.voice(0,1,0);
        v.detailsAllowed=false;
        ok(v.gauge() && !v.card(),"small AVM still leaves only the pill");
        ok(!v.passTouchesThrough(),"AVM must not dim a cover or activate the hidden voice control");
        v.voice=BarVisibility.Voice.UNKNOWN;
        ok(v.passTouchesThrough() && v.left(false)==444,"missing voice state falls back to side position");
        v.voice=BarVisibility.Voice.IDLE;
        ok(!v.passTouchesThrough() && v.left(false)==124,"restored cover stays opaque during AVM");
        v.enabled=false;
        ok(!v.gauge() && !v.card(),"never re-enable widget after wake");

        v.enabled=v.detailsAllowed=true;
        ok(v.setCalling(true) && !v.gauge() && !v.card(),"call hides both immediately");
        ok(v.callWait()==10000,"ten second call preview");
        clock[0]+=5000;
        v.voice=BarVisibility.voice(0,0,1);
        ok(!v.setCalling(true) && v.callWait()==5000,"repeated call sample keeps deadline");
        v.cover=false;
        ok(v.gauge() && v.card() && v.left(false)==444,"side placement not affected");
        v.cover=true;
        clock[0]+=4999;
        ok(!v.gauge() && v.callWait()==1,"still hidden before ten seconds");
        clock[0]++;
        ok(v.gauge() && v.card() && v.left(true)==124,"return over ongoing phone card at ten seconds");
        clock[0]+=60000;
        ok(!v.setCalling(true) && v.gauge() && v.callWait()==0,"long call never repeats");
        v.voice=BarVisibility.Voice.AWAKE;
        ok(!v.gauge() && !v.card(),"voice beats long call");
        v.voice=BarVisibility.Voice.OCCUPIED;
        v.systemBar=false;
        ok(!v.gauge(),"fullscreen beats long call");
        v.systemBar=true;
        ok(v.setCalling(false) && !v.gauge(),"ordinary system card remains protected");
        v.voice=BarVisibility.Voice.IDLE;
        ok(v.gauge() && v.setCalling(true) && !v.gauge(),"next call gets a new preview");
        clock[0]+=500;
        ok(v.setCalling(false) && v.gauge() && v.callWait()==0,"short call releases early");
        ok(v.setCalling(true) && v.callWait()==10000,"new call replaces cancelled deadline");
        v.voice=BarVisibility.Voice.AWAKE;
        clock[0]+=10000;
        ok(!v.gauge() && v.callWait()==0,"wake stays on screen at timeout");
        v.voice=BarVisibility.Voice.IDLE;
        ok(v.gauge() && v.setCalling(false) && v.gauge(),"end of wake and call");
        v.sidebar=true;
        v.voice=BarVisibility.Voice.AWAKE;
        v.detailsAllowed=true;
        ok(!v.gauge() && !v.card(),"wait for navigation bar");
        v.leftInset=88;
        ok(v.gauge() && v.card() && !v.overVoice(),"sidebar is independent of voice");
        v.detailsAllowed=BarVisibility.canExpand(false,0,1,0);
        ok(v.gauge() && !v.card(),"mini AVM retains sidebar without card");
        v.systemBar=false;
        ok(v.gauge() && !v.card(),"status bar alone cannot hide rail during mini AVM");
        v.detailsAllowed=true;
        ok(v.gauge() && v.card(),"sidebar independent of status bar");
        v.leftInset=0;
        ok(!v.gauge() && !v.card(),"fullscreen hides both bars");
        v.systemBar=true;
        ok(!v.gauge() && !v.card(),"status bar cannot bring back the hidden sidebar");
        v.leftInset=88;
        ok(v.gauge() && v.card(),"restore with the left bar");
        v.enabled=false;
        ok(!v.gauge(),"widget disabled hides sidebar");
    }

    private static Sample monthRow(long time, double km, double kw) {
        Sample s=row(0,km,60);
        s.time=time; s.kw=kw; s.gear=12;
        return s;
    }

    private static void monthly() throws Exception {
        long midnight=Instant.parse("2026-12-31T16:00:00Z").toEpochMilli();
        RangeModel m=new RangeModel();
        push(m,monthRow(midnight-3000,0,36));
        ok(m.month==202612 && !m.monthMeasured,"no phantom first reading");
        push(m,monthRow(midnight-1000,0.06,36));
        same(m.monthlyKm,0.06); same(m.monthlyKwh,0.02);
        push(m,monthRow(midnight+1000,0.12,36));
        ok(m.month==202701 && m.monthMeasured,"year and month roll together");
        same(m.dailyKm,0.03);same(m.monthlyKm,0.03);same(m.monthlyKwh,0.01);
        same(m.sinceKm,0.12);
        push(m,monthRow(midnight+2000,0.15,-36));
        push(m,monthRow(midnight+3000,0.18,-18));
        same(m.monthlyKm,0.09);same(m.monthlyKwh,0.0025);
        Sample plug=monthRow(midnight+4000,0.18,-50);plug.chargeState=3;
        push(m,plug);plug.time+=4000;push(m,plug);
        same(m.monthlyKwh,0.0025);
        Sample end=monthRow(midnight+9000,0.18,18);end.chargeState=2;push(m,end);
        same(m.monthlyKwh,0.0025);same(m.monthlyKm,0.09);same(m.sinceKm,0);
        push(m,monthRow(midnight+11000,0.18,18));
        same(m.monthlyKwh,0.0125);
        m=restore(save(m));same(m.monthlyKwh,0.0125);same(m.monthlyKm,0.09);
        push(m,monthRow(midnight+86400000+2000,25.18,16));
        same(m.dailyKm,0);same(m.monthlyKm,25.09);same(m.monthlyKwh,0.0125);
        push(m,monthRow(Instant.parse("2027-02-01T00:00:00Z").toEpochMilli(),45.18,10));
        same(m.monthlyKm,0);same(m.monthlyKwh,0);
        ok(!m.monthMeasured && m.month==202702,"unknown energy during overnight gap");
        Sample june=monthRow(Instant.parse("2027-06-27T10:00:00Z").toEpochMilli(),50,10);
        june.discharge=8;june.recovery=2;push(m,june);
        Sample counters=monthRow(june.time+30000,50.5,10);
        counters.discharge=8.12;counters.recovery=2.02;push(m,counters);
        same(m.monthlyKm,0.5);same(m.monthlyKwh,0.10);
        Reading r=new Reading(m);
        ok(r.used.equals("0.1")&&r.monthly.equals("0.5"),"month display");
        ok(r.odometer.equals("10,050.6"),"vehicle odometer");
        byte[] current=save(m);
        byte[] v4=java.util.Arrays.copyOf(current,current.length-37-16); v4[3]=4;
        RangeModel partial=restore(v4);
        same(partial.monthlyKm,m.dailyKm);
        ok(!partial.monthMeasured,"old energy spanning months is not inherited");
        RangeModel old=trip(12,true);
        current=save(old);
        v4=java.util.Arrays.copyOf(current,current.length-37-16); v4[3]=4;
        RangeModel sameMonth=restore(v4);
        same(sameMonth.monthlyKm,60);same(sameMonth.history.distance(),60);
        ok(!sameMonth.monthMeasured,"do not extrapolate truncated energy window");
        RangeModel shortTrip=new RangeModel();
        for(int i=0;i<=360;i++)push(shortTrip,monthRow(T+i*1000,i/60.0,9));
        current=save(shortTrip);
        v4=java.util.Arrays.copyOf(current,current.length-37-16);v4[3]=4;
        RangeModel migrated=restore(v4);
        same(migrated.monthlyKm,6);same(migrated.monthlyKwh,0.90);
        same(restore(save(migrated)).monthlyKwh,0.90);
        long feb=Instant.parse("2028-02-29T16:00:00Z").toEpochMilli();
        RangeModel leap=new RangeModel();
        push(leap,monthRow(feb-1500,0,18)); push(leap,monthRow(feb+500,0.04,18));
        same(leap.monthlyKm,0.01);same(leap.monthlyKwh,0.0025);
    }

    private static void regeneration() throws Exception {
        RangeModel m=new RangeModel();
        // 4 km of ordinary driving, then a descent with steady displayed SOC
        // and no change to the coarse BMS kWh field. No counters on this run.
        for(int i=0;i<=240;i++) {
            Sample s=measured(i,i/60.0,60,30); s.gear=12; s.kw=9; push(m,s);
        }
        same(m.average(),15); same(m.monthlyKwh,0.60);
        double start=m.remainingKm(), previous=start, previousAvg=m.average(), startRate=m.rate();
        for(int i=241;i<=601;i++) {
            Sample s=measured(i,i/60.0,60,30);
            s.gear=12; s.kw=-9; s.chargeLamp=1;
            push(m,s);
            if(m.charging || m.remainingKm()+1e-8<previous || m.average()>=previousAvg)
                throw new AssertionError("regeneration lost at "+i+" s");
            previous=m.remainingKm(); previousAvg=m.average();
        }
        double gain=m.remainingKm()-start;
        ok(gain>=0.9*100/startRate-1e-6 && gain<=0.9*100/m.rate()+1e-6 && m.rate()<startRate,
                "0.9 kWh recovered credits range at the blended rate");
        same(m.monthlyKwh,-0.30);
        same(m.sinceKm,601/60.0); same(m.history.distance(),m.sinceKm);
        same(m.average(),-30/(601/60.0));
        ok(!m.hasCharge && m.cycles==0,"downhill is not a plug-in");
        // Net regen counts as 60% of the base rate, weighted by the 10 km window.
        same(m.rate(),m.priorRate()*(1-0.4*0.5*m.energy.measuredDistance()/50));
        ok(new Reading(m).avg.equals("-3.0"),"net-negative recent consumption stays visible");
        double peak=m.remainingKm(), rate=m.average();
        Sample plug=measured(602,m.sinceKm,60,30); plug.gear=10;plug.cc=2;plug.kw=-40;
        push(m,plug); plug.time+=30000;push(m,plug);
        same(m.average(),rate); same(m.monthlyKwh,-0.30);
        ok(m.charging && Double.isNaN(m.flow.recovered),"no external energy credited");
        Sample end=measured(640,601/60.0,62,31);end.chargeState=2;push(m,end);
        same(m.sinceKm,0); same(m.average(),rate);
        System.out.printf("6 km net descent: %.2f -> %.2f km, recent 15.00 -> %.2f kWh/100km%n",start,peak,rate);

        // Recaptured energy reported on two different clocks. A 0.1 kWh
        // counter pulse can precede or follow the signed sample by seconds.
        for(int variant=0;variant<5;variant++) {
            RangeModel r=new RangeModel();
            for(int i=0;i<=480;i++) {
                Sample s=measured(0,i/120.0,60,30);s.time+=500L*i; s.gear=12;
                s.kw=variant==1 ? 0 : variant==2 ? Double.NaN : -9;
                if(variant!=0) {
                    s.discharge=0;
                    s.recovery=variant==4 ? Math.ceil(i/80.0)*0.1 : (i/80)*0.1;
                }
                push(r,s);
            }
            same(r.monthlyKwh,-0.6);
            ok(r.remainingKm()>228,"meter and/or signed current recover range");
            same(r.average(),-15);
            double regen=r.remainingKm()-228, prior=r.priorRate();
            ok(regen>=0.6*100/prior-1e-6 && regen<=0.6*100/(0.8*prior)+1e-6,"recovered kWh at blended rate");
            same(restore(save(r)).monthlyKwh,r.monthlyKwh);
        }
        RangeModel lag=new RangeModel();
        for(int i=0;i<=40;i++) {
            Sample s=measured(i,i/60.0,65,32);s.gear=12;s.kw=-9;
            s.discharge=4;s.recovery=1.1;push(lag,s);
        }
        same(lag.monthlyKwh,-0.10);
        lag=restore(save(lag));
        Sample tick=measured(41,41/60.0,65,32);tick.gear=12;tick.kw=0;
        tick.discharge=4;tick.recovery=1.2;push(lag,tick);
        same(lag.monthlyKwh,-0.10);
        tick.time+=1000;tick.discharge=tick.recovery=0;push(lag,tick);
        same(lag.monthlyKwh,-0.10);
        tick.time+=1000;tick.recovery=100;push(lag,tick);
        same(lag.monthlyKwh,-0.10);
        tick.time+=1000;tick.soc=tick.rawSoc=66; tick.odo+=0.02;tick.kw=-10;push(lag,tick);
        ok(!lag.hasCharge && lag.sinceKm>0.69,"SOC rise in motion preserves charge trip");
    }

    private static void highSoc(RangeModel m) {
        long start=m.lastTime+1000;
        double km=m.lastOdo;
        double initial=0, maxStep=0;
        for(int i=0;i<=1800;i++) {
            Sample s=measured(0,0,100-i/180,49.7-0.1*(i/36));
            s.time=start+1000L*i; s.odo=km+i/60.0; s.rawSoc=100-i/180.0;
            s.gear=12; s.kw=10;
            double prev=m.remainingKm();
            push(m,s);
            if(i==0) initial=m.remainingKm();
            else maxStep=Math.max(maxStep, Math.abs(prev-m.remainingKm()));
            if(i==180) {
                double drop=initial-m.remainingKm();
                ok(drop>1 && drop<5,"no 100% to 99% range cliff");
                System.out.printf("First 3 km: %.2f -> %.2f km, worst 1s step %.3f km%n",
                        initial,m.remainingKm(),maxStep);
            }
        }
        ok(maxStep<0.15,"bounded corrections over the first ten SOC steps");
        // 5 kWh over 30 km, at lower use than the stored 20-26 kWh/100km: the
        // target rises, so the shown value falls by less than the distance.
        ok(initial-m.remainingKm()>15 && initial-m.remainingKm()<55,"30 km trip response");
        ok(m.remainingKm()<=m.energyKm(),"a falling rate never overshoots the energy target");
    }

    private static void upgrade() throws Exception {
        RangeModel old=new RangeModel();
        old.energy.add(38.516,9.889);
        old.history.add(38.516,7.97,false);
        Sample s=measured(0,0,100,49.7); s.chargeState=1;push(old,s);
        byte[] v6=save(old);
        byte[] v5=java.util.Arrays.copyOf(v6,v6.length-16-16);v5[3]=5;
        RangeModel state=restore(v5);
        same(state.average(),old.average()); same(state.fullKm(),old.fullKm());
        same(state.monthlyKm,old.monthlyKm);same(state.remainingKm(),old.remainingKm());
        highSoc(state);
    }

    // A hybrid like the one in the report: CLTC 81 km at 59%, about 137 km full.
    private static Sample hybrid(double seconds,double km,double soc,double cltc,double kwh,double rated) {
        Sample s=row(seconds,km,soc);
        s.instrumentKm=cltc; s.availableKwh=kwh; s.ratedKwh=rated; s.factoryAvg=11.3;
        return s;
    }

    private static void firstLaunch() throws Exception {
        double[][] packs={{12.1,20.5},{24.4,41.3},{Double.NaN,41.3},{12.1,Double.NaN},{Double.NaN,Double.NaN}};
        for(double[] pack:packs) {
            RangeModel m=new RangeModel();
            push(m,hybrid(0,0,59,81,pack[0],pack[1]));
            same(m.remainingKm(),0.75*81); same(m.fullKm(),0.75*8100/59);
            ok(new Reading(m).remaining.equals("61"),"hybrid starts at 75% of CLTC");
            same(m.average(),11.3); // still displayed, never mixed into the range
            for(int i=1;i<=30;i++)push(m,hybrid(i,0,59,81,pack[0],pack[1]));
            same(m.remainingKm(),0.75*81);
            m=restore(save(m)); push(m,hybrid(40,0,59,81,pack[0],pack[1]));
            same(m.initialKm,0.75*8100/59); same(m.remainingKm(),0.75*81);
            // Later cluster readings do not move the starting value taken at 59%.
            push(m,hybrid(60,1,58,60,pack[0]-0.2,pack[1])); same(m.initialKm,0.75*8100/59);
            ok(m.remainingKm()<0.75*81 && m.remainingKm()>57,"range falls normally from there");
        }
        // A 70 km pack stays below the old 100 km minimum, also after a restart.
        RangeModel small=new RangeModel();
        push(small,hybrid(0,0,100,70,9,9.5)); same(small.remainingKm(),52.5); same(small.fullKm(),52.5);
        small=restore(save(small)); same(small.remainingKm(),52.5); same(small.learnedKm,52.5);

        // This car: 219 km at 43% is about the 380 km used so far.
        RangeModel ev=new RangeModel();
        push(ev,hybrid(0,0,43,219,21.8,54.6)); same(ev.remainingKm(),164.25);
        ok(Math.abs(ev.initialKm-380)<3,"the EV keeps nearly the same starting value");

        // CLTC missing or still 0 while the bus starts, then valid.
        RangeModel late=new RangeModel();
        push(late,hybrid(0,0,59,Double.NaN,12.1,20.5)); same(late.remainingKm(),224.2);
        push(late,hybrid(1,0,59,0,12.1,20.5)); same(late.remainingKm(),224.2);
        push(late,hybrid(2,0.01,59,81,12.1,20.5)); same(late.remainingKm(),0.75*81);

        // First launch near the hybrid's reserve, then a charge gives a better value.
        RangeModel reserve=new RangeModel();
        push(reserve,hybrid(0,0,18,4,3.7,20.5)); same(reserve.remainingKm(),3);
        Sample plug=hybrid(60,0,40,45,8.2,20.5); plug.chargeState=1; push(reserve,plug);
        same(reserve.initialKm,0.75*4500/40);
        plug=hybrid(120,0,80,110,16.4,20.5); plug.chargeState=1; push(reserve,plug);
        same(reserve.initialKm,0.75*11000/80); same(reserve.remainingKm(),82.5);
        plug=hybrid(180,0,100,200,20.5,20.5); plug.chargeState=2; push(reserve,plug);
        same(reserve.initialKm,0.75*11000/80); // settled above 50%
        RangeModel empty=new RangeModel();
        push(empty,hybrid(0,0,15,0,3,20.5)); same(empty.remainingKm(),0);
        same(restore(save(empty)).initialKm,20);

        // Learning is unchanged: the starting value fades over 50 km.
        RangeModel learn=new RangeModel();
        push(learn,hybrid(0,0,59,81,12.1,20.5));
        double prior=learn.priorRate();
        learn.history.add(20,20*0.16,false); same(learn.rate(),(30*prior+20*16)/50);
        learn.history.add(30,30*0.16,false); same(learn.rate(),16);

        // Upgrade from the public v0.1.0, whose file ends before the new fields.
        RangeModel old=new RangeModel();
        push(old,hybrid(0,0,59,Double.NaN,12.1,20.5));
        byte[] full=save(old), v010=java.util.Arrays.copyOf(full,full.length-16);
        RangeModel upgraded=restore(v010); same(upgraded.remainingKm(),224.2);
        push(upgraded,hybrid(60,0,59,81,12.1,20.5)); same(upgraded.remainingKm(),0.75*81);

        // The owner's car has learned more than 50 km: nothing may change.
        RangeModel car=carState(); full=save(car);
        RangeModel after=restore(java.util.Arrays.copyOf(full,full.length-16));
        for(int i=1;i<=600;i++) {
            // A very different CLTC reading must not matter to the upgraded one.
            Sample x=measured(60+i,i/60.0,87-i/300,44.3-0.2*i/60.0), y=measured(60+i,i/60.0,87-i/300,44.3-0.2*i/60.0);
            x.gear=y.gear=12; x.kw=y.kw=12; y.instrumentKm=120;
            push(car,x); push(after,y);
            if(i==1||i==600) {
                same(after.rate(),car.rate()); same(after.fullKm(),car.fullKm());
                // 表显异常偏低时只压显示上限，不改变电耗/满电模型
                ok(after.remainingKm()<=120.0001 && after.remainingKm()<=car.remainingKm()+1e-6,"cluster range caps display only");
            }
        }
        same(after.initialKm,0.75*12000/87);
        // 纯电预估不超过仪表表显（表显更低时以表显为上限）
        RangeModel capped=new RangeModel();
        push(capped,hybrid(0,0,59,81,12.1,20.5));
        setEstimate(capped,90);
        push(capped,hybrid(60,0,59,81,12.1,20.5));
        ok(capped.remainingKm()<=81.0001 && capped.remainingKm()>=80.99,"estimate capped by cluster range");
        System.out.printf("Hybrid 81 km CLTC at 59%%: v0.1.0 showed 224 km, now %.1f km%n",0.75*81);
    }

    private static void setEstimate(RangeModel m, double km) throws Exception {
        java.lang.reflect.Field f=RangeModel.class.getDeclaredField("estimate");
        f.setAccessible(true); f.setDouble(m,km);
    }

    // A car in winter: 87%, 44.3 kWh left, last full 50.8 kWh, 115.6 km
    // learned at 19.7 and the last 50 km at 20.16 kWh/100km. 1.7.1 showed 302 km.
    private static RangeModel carState() throws Exception {
        RangeModel m=new RangeModel();
        Sample full=measured(0,0,100,50.8); full.chargeState=2; push(m,full);
        m.history.add(115.6,115.6*0.197,false);
        m.energy.add(50,50*0.2016);
        push(m,measured(60,0,87,44.3));
        return m;
    }

    private static void energyDomain() throws Exception {
        RangeModel car=carState();
        double prior=100*50.8/380;
        same(car.priorKm(),0); // 115.6 km learned, the 380 km guess no longer counts
        double expected=19.7+0.5*(20.16-19.7);
        same(car.rate(),expected);
        same(car.energyKm(),87*50.8/expected); // precise SOC, not the BMS 44.3 kWh
        same(car.fullKm(),100*50.8/expected);
        ok(car.energyKm()>215 && car.energyKm()<230,"about 44.3 kWh at ~20 kWh/100km");

        // The guess fades linearly: 50 km of weight new, 30 km after 20 km learned.
        RangeModel young=new RangeModel();
        Sample fill=measured(0,0,100,50.8); fill.chargeState=2; push(young,fill);
        same(young.priorKm(),50); same(young.rate(),100*50.8/380);
        young.history.add(20,20*0.20,false);
        same(young.priorKm(),30);
        same(young.rate(),(30*100*50.8/380+20*20)/50);
        young.history.add(30,30*0.20,false);
        same(young.priorKm(),0); same(young.rate(),20);

        // An installed 1.7.1 stores the old 302 km estimate in the same layout.
        setEstimate(car,302.5);
        byte[] v6=save(car); ok(v6[3]==6,"1.8.0 writes the 1.7.x format");
        RangeModel parked=restore(v6);
        same(parked.remainingKm(),302.5);
        push(parked,measured(120,0,87,44.3));
        same(parked.remainingKm(),car.energyKm()); // realigned once, while parked
        RangeModel moving=restore(v6);
        Sample go=measured(121,0.01,87,44.3); go.gear=12; go.kw=10; push(moving,go);
        ok(moving.remainingKm()<302.5 && moving.remainingKm()>302.5-0.03,"no jump while driving after upgrade");
        double before=moving.remainingKm();
        for(int i=1;i<=600;i++) {
            // 10 km at 20 kWh/100km, 1 s steps at 60 km/h
            Sample s=measured(121+i,0.01+i/60.0,87-i/100,44.3-0.2*i/60.0);
            s.gear=12; s.kw=12; push(moving,s);
        }
        double fell=before-moving.remainingKm();
        double debit=2.0*100/moving.rate(); // 2 kWh over 10 km
        ok(fell>debit+10 && fell<=debit+15+0.1,"an overestimate closes by up to 1.5 km per km on top of the debit");

        // P with the heater on: real energy, but not per-kilometre consumption.
        RangeModel wait=carState();
        double recent=wait.average(), longRate=wait.history.average(), month=wait.monthlyKwh;
        for(int i=1;i<=1800;i++) {
            Sample s=measured(60+i,0,87,44.3-1.5*i/1800.0); s.kw=3;
            s.rawSoc=87-1.5/0.508*i/1800; s.soc=Math.ceil(s.rawSoc); push(wait,s);
        }
        same(wait.average(),recent); same(wait.history.average(),longRate);
        same(wait.monthlyKwh-month,3*1799/3600.0); // month total still includes parked use
        ok(Math.abs(wait.remainingKm()-wait.energyKm())<0.1
                && Math.abs(wait.remainingKwh()-(0.87*50.8-1.5))<1e-6,"parked use lowers range through remaining energy");

        // Near empty, an overestimate closes at up to 1 km per km on top of the debit.
        RangeModel low=carState();
        push(low,measured(120,0,12,6.1));
        setEstimate(low,45);
        double target=low.energyKm();
        for(int i=1;i<=300;i++) {
            Sample s=measured(120+i,i/60.0,12,6.1-0.2*i/60.0); s.gear=12; s.kw=12; push(low,s);
        }
        // 13 km too high closes by a tenth per km driven, here not limited by the cap.
        double gap=low.remainingKm()-low.energyKm();
        ok(Math.abs(gap)<0.6 && low.remainingKm()<target,"low SOC overestimate closes onto the target");
        System.out.printf("Winter car: the old model showed 302.5 km, now %.1f km (full %.1f km, %.2f kWh/100km)%n",
                car.energyKm(),car.fullKm(),car.rate());
    }

    // Road test: evening drive, night outdoors at about 0 C, morning drive.
    // seconds, km, gear, SOC, precise SOC, BMS available kWh, net kWh since the previous row
    private static final double[][] ROAD = {
            {0,0.000,10,86.0,86.0,43.80,0.0000},
            {371,0.000,12,86.0,86.0,43.80,0.0350},
            {592,1.000,12,86.0,85.5,43.30,0.2236},
            {758,2.000,12,86.0,85.2,43.30,0.1560},
            {820,3.000,12,85.0,84.8,43.20,0.2160},
            {997,4.000,12,85.0,84.6,43.20,0.0862},
            {1056,4.250,10,85.0,84.5,43.20,0.0247},
            {48242,4.250,13,84.0,83.7,40.70,0.4421},
            {48330,4.781,10,84.0,83.4,40.30,0.1423},
            {48448,4.781,12,84.0,83.2,40.30,0.0704},
            {48555,5.781,12,83.0,82.5,39.80,0.3386},
            {48629,6.781,12,83.0,82.2,39.80,0.1324},
            {48815,7.781,12,82.0,81.8,39.80,0.1973},
            {48948,8.281,10,82.0,81.7,39.80,0.0603}};

    private static RangeModel roadState() throws Exception {
        RangeModel m=new RangeModel();
        Sample full=measured(-7200,0,100,53.4); full.chargeState=2; push(m,full);
        Sample plug=measured(-7000,0,99,52); plug.chargeState=1; push(m,plug);
        full=measured(-6000,0,100,50.8); full.chargeState=2; push(m,full);
        m.history.add(115.609,115.609*0.1970,false);
        m.energy.add(50,50*0.2034);
        return m;
    }

    private static void coldNight() throws Exception {
        RangeModel m=roadState();
        same(m.lastFullKwh,50.8); same(m.capacityKwh(),50.8); // not the smoothed 52.75
        double[] prev=ROAD[0];
        Sample s=measured(prev[0],prev[1],prev[3],prev[5]); s.rawSoc=prev[4]; push(m,s);
        setEstimate(m,m.energyKm());
        double start=m.remainingKm(), used=0, worst=0, oldWorst=0, last=start, step=0, evening=0;
        for(int k=1;k<ROAD.length;k++) {
            double[] row=ROAD[k];
            // Parked rows may span a night: put their energy in the last ten minutes.
            double from=Math.max(prev[0],row[0]-600), span=row[0]-from;
            if(from>prev[0]) { s=measured(from,prev[1],prev[3],prev[5]); s.rawSoc=prev[4]; push(m,s); }
            boolean moving=row[1]>prev[1];
            int n=(int)span;
            for(int i=1;i<=n;i++) {
                double f=(double)i/n, raw=prev[4]+f*(row[4]-prev[4]);
                s=measured(from+i,prev[1]+f*(row[1]-prev[1]),Math.ceil(raw-0.05),row[5]);
                s.rawSoc=raw; s.gear=moving?12:10; s.kw=row[6]*3600/span;
                push(m,s);
                step=Math.max(step,Math.abs(m.remainingKm()-last)); last=m.remainingKm();
            }
            used+=row[6];
            worst=Math.max(worst,Math.abs(m.remainingKm()-m.energyKm()));
            oldWorst=Math.max(oldWorst,Math.abs(m.remainingKm()-100*row[5]/m.rate()));
            if(k==5) evening=m.energyKm();
            if(k==6) ok(evening-m.energyKm()<5,"0.44 kWh overnight, not 13 km: "+(evening-m.energyKm()));
            prev=row;
        }
        same(m.remainingKwh(),50.8*81.7/100);
        ok(Math.abs(used-50.8*(86-81.7)/100)<0.08,"precise SOC matches measured use");
        ok(worst<2.5,"shown value stays with its target: "+worst);
        ok(step<0.2,"no jump: "+step);
        double morning=m.energyKm(), shown=m.remainingKm();
        // Warm garage: the BMS value recovers by 2.2 kWh, range must not move.
        s=measured(prev[0]+41000,prev[1],82,42.0); s.rawSoc=81.7; push(m,s);
        same(m.energyKm(),morning); ok(Math.abs(m.remainingKm()-shown)<0.01,"warm-up adds no range");
        System.out.printf("Road test: %.1f -> %.1f km, target %.1f (BMS energy gave %.1f), worst gap %.2f vs %.2f km%n",
                start,shown,morning,100*39.8/m.rate(),worst,oldWorst);

        // Near empty in the cold a lower BMS value counts: not at 30%, half at 22.5%, fully from 15%.
        RangeModel cold=roadState();
        double[][] guard={{40,17,40*0.508},{30,13,30*0.508},{22,9,22*0.508-8/15.0*(22*0.508-9)},{15,5.5,5.5},{8,2,2}};
        int t=0;
        for(double[] g:guard) {
            push(cold,measured(++t*1000,0,g[0],g[1])); same(cold.remainingKwh(),g[2]);
        }
        // A higher BMS value never adds range, a missing one falls back to SOC.
        push(cold,measured(++t*1000,0,8,6)); same(cold.remainingKwh(),8*0.508);
        push(cold,measured(++t*1000,0,8,Double.NaN)); same(cold.remainingKwh(),8*0.508);
        // A missing or contradicting precise SOC falls back to the instrument.
        s=measured(++t*1000,0,60,30); s.rawSoc=Double.NaN; push(cold,s); same(cold.remainingKwh(),60*0.508);
        s=measured(++t*1000,0,60,30); s.rawSoc=20; push(cold,s); same(cold.remainingKwh(),60*0.508);
    }

    // Feed the model and the journey together, as the service does.
    private static final class Car {
        RangeModel m=new RangeModel(); Journey j=new Journey();
        double t, km, kwh=50.8; int gear=10, boot=7, engine=0; long asleep=1000000; Sample last;
        void push(double seconds, double speed, double kw) {
            t+=seconds; km+=speed*seconds/3600; kwh-=kw*seconds/3600;
            Sample s=measured(t,km,Math.min(100,Math.ceil(100*kwh/50.8-1e-9)),kwh);
            s.rawSoc=Math.min(100,100*kwh/50.8); s.gear=gear; s.kw=kw; s.speed=speed; s.instrumentKm=5.1*s.soc;
            s.engineRun=engine;
            RangeTest.push(m,s); j.power(boot,asleep); j.record(s,m); last=s;
        }
        void off(double hours) { t+=hours*3600; asleep+=(long)(hours*3600000)-2000; } // car off, head unit suspended
        void run(int seconds, double speed, double kw) { for(int i=0;i<seconds;i++) push(1,speed,kw); }
        void reload() throws Exception {
            m=restore(save(m));
            ByteArrayOutputStream b=new ByteArrayOutputStream(); j.write(new DataOutputStream(b));
            j=Journey.read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));
        }
        void charge(double toKwh) {
            for(int i=0;i<3;i++) {
                t+=600; kwh+=(toKwh-kwh)/(3-i);
                Sample s=measured(t,km,Math.min(100,Math.round(100*kwh/50.8)),kwh);
                s.rawSoc=Math.min(100,100*kwh/50.8); s.chargeState=1; s.kw=-30; s.instrumentKm=5.1*s.soc;
                RangeTest.push(m,s); j.power(boot,asleep); j.record(s,m);
            }
        }
    }
    private static void near(double a, double b, double by, String what) {
        ok(Math.abs(a-b)<=by,what+": "+a+" vs "+b);
    }

    private static void journeys() throws Exception {
        Car c=new Car();
        c.run(60,0,0.5);
        ok(!c.j.snapshot(c.m).trip.present,"no trip before D or R");
        near(c.j.auxKw,0.5,0.01,"aux power learned in P");
        c.gear=14; c.run(10,3,2);                  // reversing out starts the trip
        long start=c.j.trip.start;
        ok(start==c.last.time-9000,"trip starts at R");
        c.gear=12; c.run(60,0,2);                  // red light, 2 kW heater
        c.run(600,60,12);                          // 10 km
        c.run(60,60,-20);                          // regeneration, 1 km
        Journey.Part p=c.j.snapshot(c.m).trip;
        double km=(10*3+660*60)/3600.0, net=(10*2+60*2+600*12-60*20)/3600.0;
        near(p.km,km,0.02,"trip distance"); near(p.duration/1000.0,729,1.01,"trip duration");
        near(p.rate,100*net/km,0.2,"trip consumption, regeneration deducted");
        near(p.regen,60*20/3600.0,0.01,"regeneration"); near(p.aux,2*730/3600.0,0.04,"aux estimate");
        near(p.drive+p.aux-p.regen,net,0.01,"breakdown adds up to the net use");
        near(c.j.since.km,c.m.sinceKm,1e-6,"since-charge distance matches the model");
        near(p.cltcKm,(0.5*60/3600+net)/50.8*510-0.5*60/3600/50.8*510,0.7,"CLTC range used");

        // Creeping and launching below 1 km/h read as speed 0 while the motor draws power.
        Car creep=new Car(); creep.run(60,0,0.35); creep.gear=12;
        for(int i=0;i<40;i++) { creep.run(2,0,6); creep.run(3,2,3); }
        for(int i=0;i<20;i++) { creep.run(20,0,0.35); creep.run(1,0,9); creep.run(20,40,8); }
        near(creep.j.auxKw,0.35,0.01,"motor power at speed 0 is not taken for devices");

        // Gear changes, stops in P and an app restart on the way all stay in one trip.
        double km1=c.j.trip.km;
        for(int i=0;i<5;i++) { c.gear=14; c.run(5,3,2); c.gear=10; c.run(4,0,0.5); c.gear=13; c.run(2,0,0.5); c.gear=12; c.run(5,5,3); }
        ok(c.j.trip.start==start && c.j.trip.km>km1,"repeated shifting continues the trip");
        double rate=c.j.trip.rate(), parkedBefore=c.j.trip.park; c.gear=10; c.run(1,0,1.2); rate=c.j.trip.rate(); km1=c.j.trip.km;
        c.run(3600,0,1.2); c.reload(); c.run(5,0,1.2);
        near(c.j.trip.park-parkedBefore,1.2,0.01,"an hour in P counts as parked use of the trip");
        same(c.j.trip.rate(),rate); same(c.j.trip.km,km1);
        near((c.j.trip.end-c.j.trip.start)/1000.0,(c.last.time-start)/1000.0,0.1,"total time includes stops");
        c.gear=12; c.run(60,60,9);
        ok(c.j.trip.start==start,"D after a long stop with the car on is still this trip");
        // Charging with the car on is no trip end either, and its energy is not range used.
        double used=c.j.snapshot(c.m).trip.cltcKm;
        c.gear=10; c.run(2,0,0.4); c.charge(50.8); c.run(2,0,0.4);
        ok(c.j.trip.start==start,"charging keeps the trip"); near(c.j.snapshot(c.m).trip.cltcKm,used,0.6,"charged energy is not used range");
        // Switching off clears the trip as soon as the car is on again. Then D starts the next.
        c.gear=12; c.run(30,60,9); c.gear=10; c.run(5,0,0.4);
        c.off(0.1); c.run(5,0,0.4);
        ok(!c.j.snapshot(c.m).trip.present && c.j.since.km>0.4,"power off clears the trip only");
        c.gear=13; c.run(2,0,0.4); ok(c.j.trip.start==0,"N alone does not start a trip");
        c.gear=14; c.run(1,3,2); ok(c.j.trip.start==c.last.time,"R starts the next trip");
        c.gear=12; c.run(60,60,9); long second=c.j.trip.start;
        c.reload(); c.boot++; c.asleep=0; c.gear=10; c.run(1,0,0.4);
        ok(c.j.trip.start==0,"a cold start clears it as well");
        c.gear=12; c.run(60,60,9); ok(c.j.trip.start>second && c.j.trip.km<1.02,"new trip after a cold start");

        // Bins stay bounded and keep every kilometre and kWh.
        c.run(3*3600,100,14);
        Journey.Span trip=c.j.trip;
        ok(trip.bins.size()<=Journey.Span.MAX && trip.width>1,"bounded curve");
        double sum=0, spent=0; for(Journey.Bin b:trip.bins) { sum+=b.km; spent+=b.kwh; }
        near(sum,trip.km,1e-6,"curve distance"); near(spent,trip.kwh,1e-6,"curve energy");
        ByteArrayOutputStream b=new ByteArrayOutputStream(); c.j.write(new DataOutputStream(b));
        ok(b.size()<9000,"small file: "+b.size());
        byte[] file=b.toByteArray();
        c.reload(); same(c.j.trip.km,trip.km); ok(c.j.trip.bins.size()==trip.bins.size(),"curve restored");
        for(byte[] bad:new byte[][]{java.util.Arrays.copyOf(file,file.length-3),new byte[8]}) {
            try { Journey.read(new DataInputStream(new ByteArrayInputStream(bad))); throw new AssertionError("bad file"); }
            catch (IOException expected) { checks++; }
        }

        // Charging: old values stay while plugged in, then a new span and a new trip.
        c.gear=10; c.run(5,0,0.4); double before=c.j.since.km;
        c.charge(50.8); same(c.j.since.km,before);
        c.run(5,0,0.4); same(c.j.since.km,0); ok(c.j.since.kwh==0,"span reset by the charge");
        c.gear=12; c.run(360,50,9);
        near(c.j.since.km,5,0.02,"distance since charge");

        // First start of this version: the last 50 km supply consumption, not the breakdown.
        c.run(3600,60,12);
        Journey seeded=new Journey(); c.push(1,60,12); seeded.record(c.last,c.m);
        near(seeded.since.km,c.m.sinceKm,1e-6,"upgrade keeps the distance");
        near(seeded.since.measuredKm,50,1.01,"known part after upgrade"); near(seeded.since.rate(),20,0.3,"consumption after upgrade");
        ok(seeded.since.detailKm==0,"no invented breakdown");
        Car empty=new Car(); empty.push(1,0,0.4);
        ok(new Reading(empty.m)!=null && Double.isNaN(empty.j.snapshot(empty.m).since.rate),"no data yet");
        System.out.printf("Trip %.2f km, %.1f kWh/100km, drive %.2f aux %.2f regen %.2f kWh%n",p.km,p.rate,p.drive,p.aux,p.regen);
    }

    private static void tripLog() throws Exception {
        File dir=java.nio.file.Files.createTempDirectory("triplog").toFile();
        TripLog log=new TripLog(dir);
        RangeModel m=new RangeModel();
        java.util.List<String> rows=new java.util.ArrayList<>();
        java.util.function.Consumer<Sample> feed=s->{
            if(!m.accept(s)) throw new AssertionError("rejected");
            String row=log.record(s,m); if(row!=null) rows.add(row);
        };
        feed.accept(measured(0,0,80,40));
        for(int i=1;i<=210;i++) { // 3.5 km at 60 km/h and 9 kW: 15 kWh/100km
            Sample s=measured(i,i/60.0,80,40-0.0025*i); s.gear=12; s.kw=9; feed.accept(s);
        }
        Sample p=measured(211,3.5,80,39.47); p.kw=1; feed.accept(p);
        for(int i=0;i<=40;i++) { Sample c=measured(300+60*i,3.5,80+i/2,39.5+0.2*i); c.chargeState=1; feed.accept(c); }
        feed.accept(measured(3000,3.5,100,50.8));
        String events="";
        for(String r:rows) events+=r.split(",")[1]+" ";
        ok(events.trim().equals("start drive km km km park plug charge charge charge charge unplug"),"trip events: "+events);
        String[] km=rows.get(2).split(",");
        ok(Math.abs(Double.parseDouble(km[14])-1)<0.02,"one kilometre per row");
        ok(Math.abs(Double.parseDouble(km[15])-150)<3,"15 kWh/100km is about 150 Wh per km: "+km[15]);
        ok(km.length==TripLog.HEADER.split(",").length,"row matches header");
        java.io.StringWriter text=new java.io.StringWriter();
        log.print(new PrintWriter(text),3);
        String[] printed=text.toString().trim().split("\n");
        ok(printed[0].equals(TripLog.HEADER) && printed.length==5 && printed[2].contains(",charge,")
                && printed[3].contains(",unplug,") && printed[4].startsWith("# rows=3"),"tail of the log");
        // Rotation keeps exactly one older file.
        File current=new File(dir,"trip.csv"), older=new File(dir,"trip.1.csv");
        try(FileOutputStream f=new FileOutputStream(current,true)) { f.write(new byte[(int)TripLog.MAX_BYTES+1]); }
        Sample next=measured(3001,3.51,100,50.8); next.gear=12; next.kw=9; feed.accept(next); // "drive" row
        ok(older.exists() && current.length()<1000,"rotated at 1 MiB");
        ok(new String(java.nio.file.Files.readAllBytes(current.toPath()),"UTF-8").startsWith(TripLog.HEADER),"new file has header");
        for(File f:dir.listFiles()) f.delete(); dir.delete();
    }

    // What a head unit's adbd answers, in the byte order of the wire protocol.
    private static byte[] adbd(int[] commands,String... data) throws Exception {
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        for(int i=0;i<commands.length;i++)AdbShell.send(b,commands[i],7,1,data[i].getBytes("UTF-8"));
        return b.toByteArray();
    }

    private static void adbFails(byte[] answer,String reason) {
        try { AdbShell.run(new ByteArrayInputStream(answer),new ByteArrayOutputStream(),"id"); throw new AssertionError(reason); }
        catch (IOException expected) { checks++; }
    }

    private static void adbShell() throws Exception {
        int[] good={AdbShell.CNXN,AdbShell.OKAY,AdbShell.WRTE,AdbShell.WRTE,AdbShell.CLSE};
        byte[] answer=adbd(good,"device::","","part 一,"," part 二\n","");
        ByteArrayOutputStream sent=new ByteArrayOutputStream();
        ok(AdbShell.run(new ByteArrayInputStream(answer),sent,"appops set x").equals("part 一, part 二"),"output joined");
        DataInputStream out=new DataInputStream(new ByteArrayInputStream(sent.toByteArray()));
        AdbShell.Packet p=AdbShell.read(out); ok(p.command==AdbShell.CNXN,"handshake first");
        p=AdbShell.read(out); ok(p.command==AdbShell.OPEN && new String(p.data,"UTF-8").equals("shell:appops set x\0"),"one shell command");
        for(int i=0;i<2;i++) { p=AdbShell.read(out); ok(p.command==AdbShell.OKAY && p.arg1==7,"acknowledged"); }
        ok(out.read()==-1,"nothing else is sent");
        adbFails(adbd(new int[]{AdbShell.AUTH},"token"),"a unit that wants a key");
        adbFails(adbd(new int[]{AdbShell.CNXN,AdbShell.CLSE},"device::",""),"shell refused");
        adbFails(java.util.Arrays.copyOf(answer,answer.length-10),"connection lost");
        adbFails("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes("UTF-8"),"another service on the port");
        adbFails(new byte[0],"closed at once");
        ok(AdbShell.localNames("").isEmpty(),"no listen setting");
        ok(AdbShell.localNames("tcp:5557,localabstract:").isEmpty(),"no local socket");
        ok(AdbShell.localNames("localabstract:musicdock-adb").toString().equals("[musicdock-adb]"),"another app's socket");
        ok(AdbShell.localNames("tcp:5557, localabstract:a,localabstract:b").toString().equals("[a, b]"),"several sockets");
    }

    private static void fuel() throws Exception {
        // 星光纯电：没有燃油信号，Reading 不应显示油耗
        RangeModel ev = new RangeModel();
        push(ev, row(0, 0, 60));
        Reading noFuel = new Reading(ev);
        ok(!noFuel.hybrid && noFuel.fuel.equals("—") && noFuel.fuelKm.equals("—")
                && noFuel.fuelPct.equals("—"), "pure EV hides fuel");
        // 享境 PHEV：仪表平均油耗 / 燃油续航 / 油量照搬到 Reading，油量取整
        RangeModel m = new RangeModel();
        Sample s = row(0, 0, 60);
        s.fuelAvg = 3.4; s.fuelKm = 265; s.fuelPct = 25.1;
        push(m, s);
        Reading r = new Reading(m);
        ok(r.hybrid, "hybrid flags fuel readings");
        ok(r.fuel.equals("3.4") && r.fuelKm.equals("265") && r.fuelPct.equals("25"), "fuel values");
        // 只回来一部分时仍按混动显示，缺的项是 —
        Sample only = row(60, 0, 60);
        only.fuelKm = 264.6;
        push(m, only);
        Reading partial = new Reading(m);
        ok(partial.hybrid && partial.fuel.equals("—") && partial.fuelKm.equals("265")
                && partial.fuelPct.equals("—"), "partial fuel");
        ok(!r.matches(partial), "fuel change repaints overlay");
        // 燃油读数不持久化：重启后未采到新样之前不显示旧值
        ok(!new Reading(restore(save(m))).hybrid, "fuel readings refresh after restart");
        // 综合续航 = 纯电预估 + 燃油续航（独立 E10 测试在 hev 中覆盖）
    }

    private static void hev() throws Exception {
        // 星光不认发动机：engineRun=-1 / rpm=NaN 时 engineOn 为假
        Sample ev = row(0, 0, 60);
        ok(!ev.engineOn(), "missing engine signals keep pure EV behaviour");
        // 发动机运行（或转速 >= 500）判定为 HEV
        Sample running = row(0, 0, 60); running.engineRun = 1;
        ok(running.engineOn(), "engine run flag");
        Sample idling = row(0, 0, 60); idling.engineRpm = 850;
        ok(idling.engineOn(), "engine rpm");
        // 综合续航：混动 Reading 显示纯电+燃油；纯电保持剩余电量
        RangeModel h = new RangeModel();
        Sample s = row(0, 0, 60); s.fuelAvg = 3.4; s.fuelKm = 265; s.fuelPct = 25;
        s.engineRun = 1;
        push(h, s);
        Reading r = new Reading(h);
        long evLeft = Math.round(h.remainingKm());
        long estOil = Math.round(h.fuelEstimateKm());
        ok(estOil > 0 && r.combined.equals(Long.toString(evLeft + estOil)), "combined range adds fuel estimate");
        ok(r.distance(false).equals(r.combined), "estimate mode shows combined range");
        ok(r.distance(true).equals(r.instrument), "instrument mode stays electric");
        ok(Reading.title(false, true).equals("综合续航") && Reading.title(true, true).equals("表显续航"),
                "hybrid mode titles");
        ok(Reading.title(false, false).equals("预估续航") && Reading.title(true, false).equals("表显续航"),
                "pure EV titles");
        ok(Reading.message(false, true).length() > 0 && Reading.message(true, true).length() > 0,
                "hybrid mode message");

        // HEV 段不计入纯电电耗窗口与长期均值：先纯电跑 10 km 建立电耗，再 HEV 跑 20 km（电池几乎不耗电）
        RangeModel m = new RangeModel();
        Sample a = measured(0, 0, 80, 30); a.engineRun = 0; a.gear = 12; a.discharge = 0; a.recovery = 0;
        push(m, a);
        double lastSoc = 80, used = 0;
        for (int i = 1; i <= 20; i++) { // 纯电 10 km，0.5 km 一步，约 15 kWh/100km
            Sample x = measured(i * 60, i * 0.5, lastSoc, 30 - used);
            x.engineRun = 0; x.gear = 12;
            used += 0.075; lastSoc = 80 - i * 0.5 * 0.35; // 0.35%/km → 约 175 Wh/km? 保持首样有效
            x.soc = x.rawSoc = lastSoc; x.availableKwh = 30 - used;
            x.discharge = i * 0.075; x.recovery = 0;
            push(m, x);
        }
        double evWindowKm = m.energy.distance(), evRate = m.rate(), evHistKm = m.history.distance();
        ok(evWindowKm > 9 && evWindowKm < 11, "pure EV km enters window");
        ok(evHistKm > 9 && evHistKm < 11, "pure EV km enters history");
        double off = m.remainingKm();
        int sec = 20 * 60;
        for (int i = 1; i <= 40; i++) { // HEV 20 km，SOC 基本不变，电池净耗电接近 0
            Sample x = measured(sec + i * 60, 10 + i * 0.5, lastSoc, 30 - used);
            x.engineRun = 1; x.engineRpm = 1800; x.gear = 12;
            x.availableKwh = 30 - used; x.discharge = 0.02; // 计量表不再前进
            push(m, x);
        }
        same(m.energy.distance(), evWindowKm);
        same(m.history.distance(), evHistKm);
        same(m.rate(), evRate);
        // HEV 里程不按里程扣减，只缓慢向电池剩余电量给出的目标靠拢
        double hevTarget = m.energyKm();
        ok(Double.isFinite(hevTarget), "HEV target from battery energy");
        ok(m.remainingKm() >= hevTarget - 0.5 && m.remainingKm() <= off + 1e-6,
                "HEV relaxes toward battery target and never debits by distance");

        // 行程级汇总：完成行程后按场景（市区/高速）给电耗修正
        TripHistory th = new TripHistory();
        long t0 = 1767225600000L; // 2026-01-01 00:00 UTC+8
        th.add(t0, t0 + 20 * 60000, 10, 10, 1.8, 0, 3.4);       // 高速 30 km/h? 10km/20min=30 → 市区
        ok(th.last().scene() == TripHistory.CITY, "30 km/h is city");
        th.add(t0, t0 + 10 * 60000, 12, 12, 2.16, 0, Double.NaN); // 72 km/h → 高速
        ok(th.last().scene() == TripHistory.HIGHWAY, "72 km/h is highway");
        ok(Double.isFinite(th.scenarioRate(TripHistory.CITY)), "city scenario rate");
        same(th.scenarioRate(TripHistory.CITY), 18);
        ok(Double.isFinite(th.scenarioRate(TripHistory.HIGHWAY)), "highway scenario rate");
        same(th.scenarioRate(TripHistory.HIGHWAY), 18);
        ok(Double.isNaN(th.scenarioRate(TripHistory.MIXED)), "no data for another scene");
        ok(th.scenarioKm(TripHistory.CITY) == 10, "city evidence km");
        // 序列化往返
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        th.write(new DataOutputStream(bout));
        TripHistory back = TripHistory.read(new DataInputStream(new ByteArrayInputStream(bout.toByteArray())));
        ok(back.size() == 2 && back.last().scene() == TripHistory.HIGHWAY, "trip history round trip");
        same(back.scenarioRate(TripHistory.CITY), 18);
        try {
            TripHistory.read(new DataInputStream(new ByteArrayInputStream(new byte[]{1, 2, 3})));
            throw new AssertionError("truncated trip history");
        } catch (IOException expected) { checks++; }

        // RangeModel 分场景修正：当前跑高速，高速公路行程的均值会小权重拉向它；市区行程不影响
        RangeModel plain = new RangeModel();
        for (int i = 0; i <= 80; i++) {
            Sample x = measured(i * 60, i * 1.5, 100 - i * 0.5, 52 - i * 0.24);
            x.gear = 12; x.speed = 90; x.discharge = i * 0.24; x.recovery = 0;
            push(plain, x);
        }
        same(plain.rate(), 16);
        RangeModel withHistory = new RangeModel();
        TripHistory hw = new TripHistory();
        for (int k = 0; k < 3; k++) hw.add(t0, t0 + 10 * 60000, 15, 15, 3.0, 0, Double.NaN); // 15 km 10 分钟 = 90 km/h，20 kWh/100km
        withHistory.trips = hw;
        for (int i = 0; i <= 80; i++) {
            Sample x = measured(i * 60, i * 1.5, 100 - i * 0.5, 52 - i * 0.24);
            x.gear = 12; x.speed = 90; x.discharge = i * 0.24; x.recovery = 0;
            push(withHistory, x);
        }
        // 先验 base=16，场景加权 0.35 拉到 20 → 17.4；再与最近 50 km(16) 折半 → 16.7
        same(withHistory.rate(), 16.7);
        RangeModel cityOnly = new RangeModel();
        TripHistory ct = new TripHistory();
        for (int k = 0; k < 3; k++) ct.add(t0, t0 + 30 * 60000, 10, 10, 1.2, 0, Double.NaN); // 20 km/h 市区 12 kWh/100km
        cityOnly.trips = ct;
        for (int i = 0; i <= 80; i++) {
            Sample x = measured(i * 60, i * 1.5, 100 - i * 0.5, 52 - i * 0.24);
            x.gear = 12; x.speed = 90; x.discharge = i * 0.24; x.recovery = 0;
            push(cityOnly, x);
        }
        same(cityOnly.rate(), 16);

        // 行程收尾联动：纯电 10 km + HEV 15 km，熄火后并入 TripHistory，且电耗只按纯电段算
        Car tc = new Car();
        TripHistory live = new TripHistory();
        tc.j.trips = live;
        tc.gear = 12;
        tc.run(600, 60, 12);            // 纯电 10 km，12 kW
        tc.engine = 1;
        tc.run(600, 90, 0.5);           // HEV 15 km，电池几乎不耗电
        ok(live.size() == 0, "trip not recorded while driving");
        tc.off(0.5);
        tc.run(5, 0, 0.4);              // 熄火后重新唤醒，行程结束
        ok(live.size() == 1, "finished trip recorded");
        near(live.last().km, 25, 0.05, "trip total km");
        near(live.last().evKm, 10, 0.05, "pure electric km only");
        near(live.last().hevKm, 15, 0.05, "hybrid km");
        near(live.last().rate(), 20, 0.1, "trip electric rate excludes HEV segment");
        ok(live.last().scene() == TripHistory.HIGHWAY, "25 km in 20 min is highway");
        same(live.last().month, 12); // 2026-12-17 本地时间 12 月，落入冬季分层
    }

    private static void battery() throws Exception {
        // ---- 充电记录：起止、BMS 电量 / App 积分 / SOC 推算、健康度充电段标定 ----
        RangeModel m = new RangeModel();
        Sample a = measured(0, 0, 40, 8.2);
        a.ratedKwh = 20.5; a.instrumentKm = 56;
        push(m, a);
        Sample b = measured(60, 0, 40, 8.2);
        b.ratedKwh = 20.5; b.instrumentKm = 56; b.chargeState = 1; b.kw = -12.4;
        push(m, b);
        ok(m.charges.active(), "charge session open");
        for (int i = 1; i <= 10; i++) { // 30 分钟，每 3 分钟一步；SOC 40→70，可用 8.2→14.2
            Sample c = measured(60 + i * 180, 0, 40 + i * 3, 8.2 + i * 0.6);
            c.ratedKwh = 20.5; c.instrumentKm = 56 + i * 4.2; c.chargeState = 1; c.kw = -12.4; c.rawSoc = 40 + i * 3;
            push(m, c);
        }
        Sample e = measured(60 + 10 * 180 + 60, 0, 70, 14.2);
        e.ratedKwh = 20.5; e.instrumentKm = 98; e.chargeState = 2; e.rawSoc = 70;
        push(m, e);
        ok(!m.charges.active() && m.charges.size() == 1, "charge recorded once");
        ChargeHistory.Charge c = m.charges.last();
        same(c.socStart, 40); same(c.socEnd, 70);
        same(c.bmsKwh(), 6.0); same(c.socKwh(20.5), 6.15);
        ok(c.intKwh > 6.1 && c.intKwh < 6.3, "integrated power 12.4 kW x 0.5 h");
        ok(c.kmAdded() == 42 && c.kmPerKwh() > 6.9 && c.kmPerKwh() < 7.1, "km added per kWh");
        ok(!c.fast && c.avgKw() > 11 && c.avgKw() < 13 && c.wallKwh() > 6.7 && c.wallKwh() < 6.9, "slow charge fields");
        // 充电段标定：ΔSOC=30，C = 6.0/0.30 = 20.0 kWh → SOH = 20.0/20.5 = 97.6%
        ok(m.health.size() == 1, "charge segment sample");
        near(m.health.capacity(), 20.0, 1e-6, "capacity from charge segment");
        near(m.soh(), 100 * 20.0 / 20.5, 1e-6, "SOH from charge segment");
        // 再来一次充到 99.5%：满充锚点 + 充电段（ΔSOC 29.5 不足 30，不记段）
        Sample f0 = measured(2500, 0, 70, 14.2);
        f0.ratedKwh = 20.5; f0.instrumentKm = 98; f0.chargeState = 1; f0.kw = -12; f0.rawSoc = 70;
        push(m, f0);
        for (int i = 1; i <= 5; i++) {
            double soc = 70 + i * 5.9; // 到 99.5
            Sample x = measured(2500 + i * 180, 0, soc, 14.2 + i * 1.16);
            x.ratedKwh = 20.5; x.instrumentKm = 98 + i * 8; x.chargeState = 1; x.kw = -12; x.rawSoc = soc;
            push(m, x);
        }
        Sample f1 = measured(2500 + 6 * 180 + 30, 0, 100, 20.0);
        f1.ratedKwh = 20.5; f1.instrumentKm = 140; f1.chargeState = 2; f1.rawSoc = 99.5;
        push(m, f1);
        ok(m.charges.size() == 2, "second charge recorded");
        ok(m.health.size() == 2, "full anchor added, short segment skipped");
        // 加权中位数：充电段 20.0（权重 30）、满充锚点 20.0/0.995=20.10（权重 99.5）→ 中位落在 20.10
        near(m.health.capacity(), 20.0 / 0.995, 1e-6, "weighted median picks heavier anchor");
        ok(m.soh() > 97.5 && m.soh() < 98.5, "SOH around 98%");
        // 序列化往返
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        m.charges.write(new DataOutputStream(bo));
        ChargeHistory backCharges = ChargeHistory.read(new DataInputStream(new ByteArrayInputStream(bo.toByteArray())));
        ok(backCharges.size() == 2 && backCharges.last().socEnd == 99.5, "charge history round trip");
        bo = new ByteArrayOutputStream();
        m.health.write(new DataOutputStream(bo));
        HealthEstimator backHealth = HealthEstimator.read(new DataInputStream(new ByteArrayInputStream(bo.toByteArray())));
        ok(backHealth.size() == 2 && Math.abs(backHealth.capacity() - m.health.capacity()) < 1e-9, "health round trip");
        // 异常值过滤：容量 8 kWh 的样本被丢弃
        HealthEstimator filter = new HealthEstimator();
        filter.anchor(8.0, 99, 1000L, 20.5);
        filter.chargeSegment(30, 10, 65, 16.8, 2000L, 20.5); // 6.8/0.35 = 19.43 kWh
        ok(filter.size() == 1 && filter.capacity() > 19 && filter.capacity() < 20, "outlier filtered");
        // 休眠期间完成的充电：无开始时间，重建一条记录（不完整）
        RangeModel h = new RangeModel();
        Sample p = measured(0, 0, 50, 10.25); p.ratedKwh = 20.5; p.instrumentKm = 70;
        push(h, p);
        Sample q = measured(600, 0, 80, 16.4); q.ratedKwh = 20.5; q.instrumentKm = 112;
        push(h, q);
        ok(h.charges.size() == 1 && !h.charges.last().complete(), "missed charge rebuilt without start time");
        same(h.charges.last().bmsKwh(), 6.15);
        ok(h.health.size() == 1, "rebuilt charge also calibrates capacity");

        // 小幅上升（如 50→56%）不再重建充电记录；关机 0 帧也不会污染停车基准
        RangeModel z = new RangeModel();
        Sample p0 = measured(0, 0, 50, 10.25); p0.ratedKwh = 20.5; p0.instrumentKm = 70; p0.rawSoc = 0;
        push(z, p0);
        Sample p1 = measured(600, 0, 56, 11.5); p1.ratedKwh = 20.5; p1.instrumentKm = 79; p1.rawSoc = 56.2;
        push(z, p1);
        ok(z.charges.size() == 0, "small rise while parked is not recorded as a charge");
        RangeModel zf = new RangeModel();
        Sample g0 = measured(0, 0, 57.8, 11.6); g0.ratedKwh = 20.5; g0.instrumentKm = 81; push(zf, g0);
        Sample g1 = measured(60, 0, 0, 0); g1.ratedKwh = 20.5; g1.instrumentKm = 0; g1.rawSoc = 0; push(zf, g1);
        Sample g2 = measured(120, 0, 58, 11.7); g2.ratedKwh = 20.5; g2.instrumentKm = 82; g2.rawSoc = 58.1; push(zf, g2);
        ok(zf.charges.size() == 0, "shutdown zero frame does not fake a sleep charge");
        // 行驶中电量上升（HEV 发电/回收/校准）不再当休眠充电
        RangeModel drv = new RangeModel();
        Sample d0 = measured(0, 0, 30, 6.0); d0.ratedKwh = 20.5; d0.instrumentKm = 42; push(drv, d0);
        Sample d1 = measured(600, 20, 40, 8.2); d1.ratedKwh = 20.5; d1.instrumentKm = 56; d1.gear = 12;
        d1.engineRun = 1; d1.engineRpm = 1500; push(drv, d1);
        ok(drv.charges.size() == 0 && drv.sinceKm > 19.9, "SOC rise while driving is not a charge");

        // 充电中途服务重启（进行中的会话不持久化）：恢复后应立即补开新会话，而不是一直空着
        RangeModel mid = new RangeModel();
        Sample m0 = measured(0, 0, 40, 8.2); m0.ratedKwh = 20.5; m0.instrumentKm = 56;
        push(mid, m0);
        Sample m1 = measured(60, 0, 41, 8.4); m1.ratedKwh = 20.5; m1.instrumentKm = 57;
        m1.chargeState = 1; m1.kw = -12; m1.rawSoc = 41;
        push(mid, m1);
        ok(mid.charges.active(), "mid-charge session open");
        RangeModel restarted = restore(save(mid));
        ok(restarted.charging, "charging state persisted");
        Sample m2 = measured(120, 0, 42, 8.6); m2.ratedKwh = 20.5; m2.instrumentKm = 58;
        m2.chargeState = 1; m2.kw = -12; m2.rawSoc = 42;
        push(restarted, m2);
        ok(restarted.charges.active(), "session reopened after restart mid-charge");
        ChargeHistory.Charge live = restarted.charges.live(m2.time + 60000, 45, 9.2, 61);
        ok(live != null && Math.abs(live.socStart - 42) < 1e-6, "live snapshot starts at restart SOC");
        ok(live.avgKw() > 0, "live snapshot has average power");
        // 充电曲线：重启后重新开曲线并记下采样；序列化往返
        ChargeCurve.Snap cs = restarted.curve.snap();
        ok(cs.n == 1 && Math.abs(cs.soc[0] - 42) < 0.2 && cs.open, "curve restarted with first point");
        ByteArrayOutputStream cb = new ByteArrayOutputStream();
        restarted.curve.write(new DataOutputStream(cb));
        ChargeCurve backCurve = ChargeCurve.read(new DataInputStream(new ByteArrayInputStream(cb.toByteArray())));
        ok(backCurve.snap().n == 1 && Math.abs(backCurve.snap().kw[0] + 12) < 0.01, "curve round trip");

        // ---- 燃油估算：先验 4.8 → HEV 实测学习 → 场景修正 ----
        RangeModel f = new RangeModel();
        Sample s0 = measured(0, 0, 60, 12.2);
        s0.ratedKwh = 20.5; s0.instrumentKm = 75; s0.fuelPct = 25.0; s0.fuelKm = 265; s0.fuelAvg = 3.4;
        s0.engineRun = 0; s0.gear = 12;
        push(f, s0);
        ok(Double.isFinite(f.fuelEstimateKm()), "fuel estimate from prior");
        near(f.fuelEstimateKm(), 25.0 / 100 * 53 / 4.8 * 100, 0.01, "prior 4.8 gives theoretical range");
        for (int i = 1; i <= 20; i++) { // HEV 20 km，60 km/h；油量 25.0 → 22.75（一档 2.25）
            Sample x = measured(i * 60, i, 60, 12.2);
            x.ratedKwh = 20.5; x.instrumentKm = 75; x.gear = 12; x.engineRun = 1; x.fuelKm = 265;
            x.fuelPct = i >= 10 ? 22.75 : 25.0;
            push(f, x);
        }
        ok(f.fuel.samples() == 1, "one HEV fuel sample after >=2% drop and >=15 km");
        near(f.fuel.learnedRate(), (25.0 - 22.75) / 100 * 53 / 15 * 100, 0.01, "learned L/100km");
        ok(f.fuelEstimateKm() > 195 && f.fuelEstimateKm() < 215, "estimate below theoretical after high use");
        ok(new Reading(f).fuelEst.equals(Long.toString(Math.round(f.fuelEstimateKm()))), "Reading fuelEst");
        // 只降 1.5%（死区内）不触发新样本
        int before = f.fuel.samples();
        for (int i = 21; i <= 45; i++) {
            Sample x = measured(i * 60, i, 60, 12.2);
            x.ratedKwh = 20.5; x.instrumentKm = 75; x.gear = 12; x.engineRun = 1; x.fuelPct = 21.25; x.fuelKm = 265;
            push(f, x);
        }
        ok(f.fuel.samples() == before, "small drop below learn threshold keeps sample count");
        // 加油上跳 ≥5 个百分点：重置锚点，不产生样本
        Sample refuel = measured(46 * 60, 45, 60, 12.2);
        refuel.ratedKwh = 20.5; refuel.instrumentKm = 75; refuel.gear = 10; refuel.fuelPct = 80.0; refuel.fuelKm = 840;
        push(f, refuel);
        near(f.fuel.pct(), 80.0, 1e-6, "refuel follows raw level");
        ok(f.fuel.samples() == before, "refuel does not create a fuel sample");
        ok(f.fuel.rangeKm() > 700 && f.fuel.rangeKm() < 900, "full tank estimate");
        // 序列化往返
        ByteArrayOutputStream fb = new ByteArrayOutputStream();
        f.fuel.write(new DataOutputStream(fb));
        FuelModel backFuel = FuelModel.read(new DataInputStream(new ByteArrayInputStream(fb.toByteArray())));
        ok(backFuel.samples() == f.fuel.samples() && Math.abs(backFuel.pct() - 80.0) < 1e-9, "fuel round trip");
        // 星光纯电：没有油量信号，不学习、无预估
        RangeModel ev = new RangeModel();
        Sample v = measured(0, 0, 60, 12.2); v.ratedKwh = 20.5; v.instrumentKm = 228;
        push(ev, v);
        ok(Double.isNaN(ev.fuelEstimateKm()) && Double.isNaN(ev.fuel.learnedRate()), "pure EV has no fuel estimate");
        ok(new Reading(ev).fuelEst.equals("—"), "pure EV hides fuel estimate");
    }

    private static int pctOf(double value, double full) {
        return (int)Math.max(0, Math.min(100, Math.round(value / full * 100)));
    }

    private static void capsule() throws Exception {
        // 顶部三里程胶囊：纯电 / 燃油 / 综合三个百分比，分母按当前电耗、油耗动态算（不是官方 CLTC）
        RangeModel m = new RangeModel();
        Sample s = row(0, 0, 60);
        s.fuelAvg = 3.4; s.fuelKm = 265; s.fuelPct = 25; s.engineRun = 1;
        push(m, s);
        Reading r = new Reading(m);
        ok(r.hybrid && Double.isFinite(m.fullKm()) && Double.isFinite(m.fuel.fullKm()), "dynamic full ranges");
        near(m.fuel.fullKm(), 100.0 * 53 / 4.8, 0.01, "满油里程 = 53 L ÷ 当前油耗 4.8");
        ok(m.fullKm() + m.fuel.fullKm() > 1200, "满油满电按当前能耗算，不是官方 CLTC 1100");
        ok(r.evPercent == pctOf(m.remainingKm(), m.fullKm()), "纯电百分比 = 纯电预估 ÷ 满电续航");
        ok(r.fuelPercent == pctOf(m.fuelEstimateKm(), m.fuel.fullKm()) && r.fuelPercent == 25,
                "燃油百分比 = 燃油预估 ÷ 满油续航（油量 25% → 25%）");
        ok(r.combPercent == pctOf(m.remainingKm() + m.fuelEstimateKm(), m.fullKm() + m.fuel.fullKm()),
                "综合百分比 = 当前综合 ÷ 满油满电（动态分母）");
        ok(r.combPercent > 0 && r.combPercent < 50, "当前综合不到满油满电一半");
        // 满电满油时综合为 100%
        RangeModel full = new RangeModel();
        Sample f = row(0, 0, 100);
        f.fuelAvg = 3.4; f.fuelKm = 1100; f.fuelPct = 100; f.engineRun = 1;
        push(full, f);
        Reading fr = new Reading(full);
        ok(fr.combPercent == 100 && fr.fuelPercent == 100, "满油满电 → 综合 100%");
        // 纯电车型没有燃油 / 综合百分比
        RangeModel ev = new RangeModel();
        Sample e = measured(0, 0, 60, 12.2); e.ratedKwh = 20.5; e.instrumentKm = 228;
        push(ev, e);
        Reading er = new Reading(ev);
        ok(er.fuelPercent == -1 && er.combPercent == -1 && er.evPercent >= 0, "纯电只有纯电百分比");
    }

    private static void pool() throws Exception {
        TripHistory h = new TripHistory();
        long now = 1798880000000L; // 2027-01-02 附近
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.clear(); c.set(2026, java.util.Calendar.JANUARY, 15, 8, 0); long jan = c.getTimeInMillis();
        c.clear(); c.set(2026, java.util.Calendar.APRIL, 15, 8, 0); long apr = c.getTimeInMillis();
        c.clear(); c.set(2026, java.util.Calendar.JULY, 15, 8, 0); long jul = c.getTimeInMillis();
        c.clear(); c.set(2026, java.util.Calendar.OCTOBER, 15, 8, 0); long oct = c.getTimeInMillis();
        // 同场景：10 km / 20 min = 30 km/h 市区；各季电耗 18 / 16 / 20 / 15
        h.add(jan, jan + 20 * 60000, 10, 10, 1.8, 0, Double.NaN, 1, 50, 48, 10.25, 9.8, 0.2, Double.NaN);
        h.add(apr, apr + 20 * 60000, 10, 10, 1.6, 0, Double.NaN, 4, 60, 58, 12.3, 11.9, 0.1, 0.0);
        h.add(jul, jul + 20 * 60000, 10, 10, 2.0, 0, Double.NaN, 7, 70, 68, 14.3, 13.8, 0.9, 0.0);
        h.add(oct, oct + 20 * 60000, 10, 10, 1.5, 0, Double.NaN, 10, 80, 78, 16.4, 15.9, 0.1, 0.0);
        same(h.scenarioRateSeason(TripHistory.CITY, TripHistory.WINTER, now), 18);
        same(h.scenarioRateSeason(TripHistory.CITY, TripHistory.SPRING, now), 16);
        same(h.scenarioRateSeason(TripHistory.CITY, TripHistory.SUMMER, now), 20);
        same(h.scenarioRateSeason(TripHistory.CITY, TripHistory.AUTUMN, now), 15);
        ok(Double.isNaN(h.scenarioRateSeason(TripHistory.HIGHWAY, TripHistory.WINTER, now)), "no highway seasonal data");
        // 同一季节多条：新样本权重大（180 天半衰期）
        c.clear(); c.set(2026, java.util.Calendar.DECEMBER, 20, 8, 0); long dec = c.getTimeInMillis();
        h.add(dec, dec + 20 * 60000, 10, 10, 2.0, 0, Double.NaN, 12, 40, 38, 8.2, 7.8, 0.2, Double.NaN);
        double wJan = TripHistory.decay(jan + 20 * 60000, now), wDec = TripHistory.decay(dec + 20 * 60000, now);
        double expect = (18 * wJan + 20 * wDec) / (wJan + wDec);
        ok(wDec > wJan, "newer trip weighs more");
        ok(Math.abs(h.scenarioRateSeason(TripHistory.CITY, TripHistory.WINTER, now) - expect) < 1e-6,
                "decay weighted winter rate");
        ok(Math.abs(h.scenarioKmSeason(TripHistory.CITY, TripHistory.WINTER, now) - (10 * wJan + 10 * wDec)) < 1e-6,
                "seasonal evidence km");
        // 季节样本不足（<8 km 纯电）→ NaN，调用方回退全季节
        TripHistory small = new TripHistory();
        small.add(jan, jan + 20 * 60000, 5, 5, 0.9, 0, Double.NaN, 1, 50, 48, 10, 9.8, 0.1, Double.NaN);
        ok(Double.isNaN(small.scenarioRateSeason(TripHistory.CITY, TripHistory.WINTER, now)), "season needs 8 km evidence");
        ok(Double.isFinite(small.scenarioRate(TripHistory.CITY)), "fallback all-season works");
        // v2 附加字段序列化往返
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        h.write(new DataOutputStream(bo));
        TripHistory back = TripHistory.read(new DataInputStream(new ByteArrayInputStream(bo.toByteArray())));
        ok(back.size() == 5 && back.last().month == 12 && Double.isNaN(back.last().fuelL)
                && Math.abs(back.last().socStart - 40) < 1e-9 && Math.abs(back.last().availEnd - 7.8) < 1e-9,
                "pool v2 round trip keeps extras");
        // v1 旧文件仍可读（月份缺省 0，不参与季节分层）
        ByteArrayOutputStream v1 = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(v1);
        o.writeInt(0x53544801); o.writeInt(1); o.writeInt(1);
        o.writeLong(jan); o.writeLong(jan + 20 * 60000);
        o.writeDouble(10); o.writeDouble(10); o.writeDouble(1.8); o.writeDouble(0); o.writeDouble(3.4);
        o.flush();
        TripHistory old = TripHistory.read(new DataInputStream(new ByteArrayInputStream(v1.toByteArray())));
        ok(old.size() == 1 && old.last().month == 0 && Math.abs(old.scenarioRate(TripHistory.CITY) - 18) < 1e-6,
                "reads v1 trip history file");
        // 1000 条滚动：只留最新 1000 趟
        TripHistory ring = new TripHistory();
        for (int i = 0; i < 1005; i++)
            ring.add(jan + i * 1000L, jan + i * 1000L + 20 * 60000, 10, 10, 1.8, 0, Double.NaN);
        ok(ring.size() == 1000 && Math.abs(ring.totalKm() - 10000) < 1e-6, "ring keeps latest 1000 trips");
    }

    private static void poolLearning() throws Exception {
        long now = 1798880000000L; // 2027-01-02 附近
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.clear(); c.set(2026, java.util.Calendar.JANUARY, 15, 8, 0); long jan = c.getTimeInMillis();
        c.clear(); c.set(2026, java.util.Calendar.APRIL, 15, 8, 0); long apr = c.getTimeInMillis();
        c.clear(); c.set(2026, java.util.Calendar.DECEMBER, 20, 8, 0); long dec = c.getTimeInMillis();
        long janEnd = jan + 40 * 60000, aprEnd = apr + 30 * 60000, decEnd = dec + 40 * 60000;

        // ---- P3 燃油池化：每趟 fuelL + HEV 里程，按场景×季节 × 时间衰减加权 ----
        TripHistory h = new TripHistory();
        // 冬季市区 HEV：两趟各 20 km、耗油 1.0 / 1.2 L（5.0 / 6.0 L/100km）
        h.add(jan, janEnd, 20, 0, Double.NaN, 20, 3.4, 1, 50, 50, 10, 10, 0.1, 1.0, 15.0, 4.8);
        h.add(dec, decEnd, 20, 0, Double.NaN, 20, 3.4, 12, 45, 45, 9, 9, 0.1, 1.2, 15.0, 4.8);
        double wJan = TripHistory.decay(janEnd, now), wDec = TripHistory.decay(decEnd, now);
        ok(wDec > wJan, "newer fuel trip weighs more");
        double expectFuel = 100 * (1.0 * wJan + 1.2 * wDec) / (20 * (wJan + wDec));
        ok(Math.abs(h.fuelRateSeason(TripHistory.CITY, TripHistory.WINTER, now) - expectFuel) < 1e-6,
                "fuel rate season weighted by hev km and decay");
        same(h.fuelRateSeason(TripHistory.CITY, TripHistory.WINTER, now),
                h.fuelRateScene(TripHistory.CITY, now)); // only winter data equals all-season scene
        ok(Math.abs(h.fuelKmSeason(TripHistory.CITY, TripHistory.WINTER, now) - 20 * (wJan + wDec)) < 1e-6,
                "fuel seasonal evidence km");
        ok(Double.isNaN(h.fuelRateSeason(TripHistory.HIGHWAY, TripHistory.WINTER, now)), "no highway fuel data");
        // 样本不足（单趟 HEV 5 km < 8）不算；整格累计 < 12 km 不出值
        TripHistory tiny = new TripHistory();
        tiny.add(jan, janEnd, 5, 0, Double.NaN, 5, 3.4, 1, 50, 50, 10, 10, 0.1, 0.4, Double.NaN, Double.NaN);
        ok(Double.isNaN(tiny.last().fuelRate()), "trip under 8 HEV km is not a fuel sample");
        ok(Double.isNaN(tiny.fuelRateAll(now)), "pool needs 12 HEV km evidence");
        // 短途快充场景 HEv 0 -> rate NaN，不影响纯电池
        ok(Double.isNaN(h.last().fuelRate()) == false && h.last().fuelRate() == 6.0, "trip fuel rate 6.0");

        // FuelModel 接入行程池：先验与池均值按 HEV 里程加权（上限 400 km）
        FuelModel fm = new FuelModel();
        fm.trips = h;
        double poolRate = h.fuelRateAll(0); // now=0 → 不衰减，按 HEV 里程加权 = (1.0+1.2)/40*100 = 5.5
        near(poolRate, 5.5, 1e-6, "pool all-season rate");
        double expectBase = (4.8 * 50 + poolRate * 40) / (50 + 40);
        near(fm.rate(), expectBase, 1e-6, "pool blends with prior by HEV km");

        // ---- P4 SOH 行程放电段 ----
        HealthEstimator he = new HealthEstimator();
        he.tripSegment(80, 16.4, 55, 11.35, now, 20.5, 12); // ΔSOC 25，ΔkWh 5.05 → 20.2 kWh
        ok(he.size() == 1 && he.countOfKind(3) == 1, "trip discharge segment sample");
        near(he.capacity(), 20.2, 1e-6, "capacity from trip segment");
        near(he.soh(20.5), 100 * 20.2 / 20.5, 1e-6, "SOH from trip segment");
        he.tripSegment(80, 16.4, 55, 11.35, now, 20.5, 8); // 里程 8 < 10 不收
        he.tripSegment(80, 16.4, 60, 12.3, now, 20.5, 20); // ΔSOC 20 < 25 不收
        ok(he.size() == 1, "trip segment filters short km and small drop");
        // 权重 ×0.8：满充锚点权重大，加权中位数取锚点
        HealthEstimator mix = new HealthEstimator();
        mix.anchor(20.3, 99.5, now, 20.5);              // 20.402，权重 99.5
        mix.tripSegment(80, 16.4, 55, 11.35, now + 1, 20.5, 20); // 20.2，权重 25×0.8=20
        near(mix.capacity(), 20.402, 1e-3, "full anchor outweighs trip segment");
        // 季节覆盖（月份推导）
        ok(mix.seasonMask() == (1 << TripHistory.WINTER), "season mask from sample time");
        // 含 kind=3 的序列化往返
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        mix.write(new DataOutputStream(hb));
        HealthEstimator mixBack = HealthEstimator.read(new DataInputStream(new ByteArrayInputStream(hb.toByteArray())));
        ok(mixBack.size() == 2 && mixBack.countOfKind(3) == 1, "health round trip keeps trip kind");

        // ---- P5 误差回执：出发预测 vs 实际 ----
        double expFuelErr = 100 * (20 * wJan * Math.abs(5.0 - 4.8) / 4.8 + 20 * wDec * Math.abs(6.0 - 4.8) / 4.8)
                / (20 * wJan + 20 * wDec);
        ok(Math.abs(h.fuelError(now) - expFuelErr) < 1e-6, "fuel error receipt weighted by hev km");
        ok(h.fuelErrorCount() == 2, "fuel error count");
        // 纯电行程（含预测 16.0、实际 14.0 → 12.5%）
        h.add(apr, aprEnd, 30, 30, 4.2, 0, Double.NaN, 4, 70, 62, 14.3, 10.2, 0.2, Double.NaN, 16.0, Double.NaN);
        ok(h.last().predEvRate == 16.0 && Double.isNaN(h.last().predFuelRate), "v3 stores predictions");
        near(h.evError(now), 12.5, 1e-6, "EV error receipt");
        ok(h.evErrorCount() == 1, "EV error count only trips with prediction");
        // 没带预测的旧行不参与误差
        h.add(apr + 1000, aprEnd + 1000, 30, 30, 4.5, 0, Double.NaN, 4, 70, 62, 14.3, 10.2, 0.2, Double.NaN);
        near(h.evError(now), 12.5, 1e-4, "trips without prediction are ignored in receipt");

        // v3 序列化往返保留预测字段
        ByteArrayOutputStream b3 = new ByteArrayOutputStream();
        h.write(new DataOutputStream(b3));
        TripHistory back = TripHistory.read(new DataInputStream(new ByteArrayInputStream(b3.toByteArray())));
        ok(back.size() == 4 && Double.isNaN(back.last().predEvRate)
                && Math.abs(back.fuelError(now) - h.fuelError(now)) < 1e-9
                && Math.abs(back.evError(now) - 12.5) < 1e-4,
                "v3 round trip keeps predictions");
        // v2 旧文件仍可读（预测缺省 NaN，不参与误差）
        ByteArrayOutputStream b2 = new ByteArrayOutputStream();
        DataOutputStream o2 = new DataOutputStream(b2);
        o2.writeInt(0x53544801); o2.writeInt(2); o2.writeInt(1);
        o2.writeLong(jan); o2.writeLong(janEnd);
        o2.writeDouble(20); o2.writeDouble(0); o2.writeDouble(Double.NaN); o2.writeDouble(20); o2.writeDouble(3.4);
        o2.writeInt(1); o2.writeDouble(50); o2.writeDouble(50); o2.writeDouble(10); o2.writeDouble(10);
        o2.writeDouble(0.1); o2.writeDouble(1.0);
        o2.flush();
        TripHistory old = TripHistory.read(new DataInputStream(new ByteArrayInputStream(b2.toByteArray())));
        ok(old.size() == 1 && Double.isNaN(old.last().predEvRate) && old.last().fuelRate() == 5.0
                && Double.isNaN(old.evError(now)) && Double.isNaN(old.fuelError(now)),
                "reads v2 trip history without predictions");

        // ---- 行程池 SOH 扩样自动接入：新完成一趟纯电长行程后自动喂 capacity 样本 ----
        RangeModel m = new RangeModel();
        TripHistory th = new TripHistory();
        th.add(100, 1000, 20, 0, Double.NaN, 0, Double.NaN, 0, 70, 70, 14, 14, Double.NaN, Double.NaN);
        m.trips = th;
        Sample x0 = measured(0, 0, 80, 16.4); x0.ratedKwh = 20.5; x0.instrumentKm = 110;
        push(m, x0); // 首次只把现有最新行程记为起点，不补喂
        ok(m.health.countOfKind(3) == 0, "existing trips are not replayed into SOH");
        th.add(2000, 2000 + 60000, 12, 12, 2.0, 0, Double.NaN, 1, 80, 55, 16.4, 11.35, 0.5, Double.NaN); // start>0
        Sample x1 = measured(2000, 0, 80, 16.4); x1.ratedKwh = 20.5; x1.instrumentKm = 110;
        push(m, x1);
        ok(m.health.countOfKind(3) == 1, "completed EV trip feeds SOH capacity sample");
        near(m.health.capacity(), 20.2, 1e-6, "trip fed capacity");
    }

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        gauge(); day(); learning(); parked(); energy(); dynamic(); longTerm(); barVisibility(); monthly();
        regeneration(); upgrade(); energyDomain(); firstLaunch(); coldNight(); journeys(); tripLog(); adbShell();
        fuel(); hev(); battery(); capsule(); pool(); poolLearning();
        if(args.length>0) {
            RangeModel m=restore(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])));
            RangeModel reloaded=restore(save(m));
            same(m.monthlyKm,reloaded.monthlyKm);same(m.monthlyKwh,reloaded.monthlyKwh);
            same(m.history.distance(),reloaded.history.distance());
            if(m.charging && m.lastSoc==100) highSoc(reloaded);
            System.out.printf("Restored month=%d km=%.3f kWh=%.3f measured=%b history=%.3f today=%.3f since=%.3f%n",
                    m.month,m.monthlyKm,m.monthlyKwh,m.monthMeasured,m.history.distance(),m.dailyKm,m.sinceKm);
        }
        System.out.println("OK  "+checks+" assertions and driving replays");
    }
}
