package com.sgmwstarlight.starrange;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * 车型识别与按车型调整的续航参数。
 *
 * <p>默认值保持五菱星光（F511C，纯电）的标定。宝骏享境（Q20000 / F710C，PHEV）电池 20.5 kWh、
 * CLTC 纯电续航 140 km、综合续航 1100 km，如果沿用星光“满电 380 km”的初值、以及 700 km 的
 * 续航上限，会出现两个问题：
 * <ul>
 *   <li>仪表续航信号缺失时，初值按 380 km 算，预估直接偏大两倍多；</li>
 *   <li>如果享境把“综合续航 1100 km”填进同一个信号，原本 0~700 的校验会把它当成纯电续航
 *       参与锚定，把估算整体放大。</li>
 * </ul>
 * 识别方式与 StarDash 在享境实车验证过的 CarCheck 相同：读系统属性
 * persist.vendor.sgmw.vehicle.model，并用 /system 下的 F710C 应用目录兜底。
 * 读不到车型（例如在电脑上跑单元测试）时一律按星光默认值，行为与原来一致。
 */
final class CarModel {
    private static final String PROP = "persist.vendor.sgmw.vehicle.model";
    private static final String MODEL = getprop(PROP);

    /** 宝骏享境 PHEV（Q20000 / F710C）。 */
    static final boolean XIANGJING = detectXiangjing();

    /** 首次锚定前的满电续航初值（km）。星光 380（CLTC 510 的 75%）；享境 105（CLTC 纯电 140 的 75%）。 */
    static final double INITIAL_FULL_KM = XIANGJING ? 105 : 380;

    /**
     * 纯电续航读数 / 满电续航估计的可信上限（km）。
     * 享境纯电续航只有 140 km，留到 250 km 足够容错；超过的值按无效丢弃，
     * 避免把综合续航（1100 km）误当纯电续航。
     */
    static final double MAX_RANGE_KM = XIANGJING ? 250 : 700;

    /** 诊断/日志用的车型名称。 */
    static final String NAME = XIANGJING ? "Xiangjing-F710C" : (MODEL.isEmpty() ? "unknown" : MODEL);

    private CarModel() {}

    private static boolean detectXiangjing() {
        if (MODEL.startsWith("Q20000")) return true;
        return new File("/system/priv-app/SGMWSystemUI_F710C").exists()
                || new File("/system/app/Hvac_F710C").exists();
    }

    private static String getprop(String key) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", key});
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = r.readLine();
                return line == null ? "" : line.trim();
            }
        } catch (Exception e) {
            return "";
        }
    }
}
