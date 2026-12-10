// 机型检测：按 manufacturer + brand 自动识别手机品牌，选择对应的车联 App。
// 逻辑移植自 carone (taksssss/carone) 的 VendorDetect.kt，保持档位值一致以便对照。
// 本项目为 Android 工程（有 androidx），故用 Java 实现，供 Kotlin 与 Java 双方调用。
package com.cfmoto.carwithin.vendor;

import java.util.Locale;

/**
 * 车联档位与机型自动检测（纯逻辑，不依赖 Android 类，便于单测）。
 *
 * <p>各品牌车联（Car+ / CarWith / Jovi InCar / 荣耀车联）均走百度 CarLife+ 通道，
 * 七端口链路一致；差异只在「拉起哪个 App 的哪个入口」。本类只负责“选哪家”，
 * 真正的拉起交给 {@link CarPlusLauncher}。
 *
 * <p>档位值是偏好落盘契约，固定不变；检测仅在用户从未手动选过时用于给出默认值。
 */
public final class VendorDetector {
    private VendorDetector() {}

    /** OPPO / 一加 / 真我：拉 Car+ 车联（com.oplus.ocar）。 */
    public static final int MODE_OPLUS = 0;

    /** 手动连接：连已经开着的 CarLife 端口（本应用作为车机侧连出去）。 */
    public static final int MODE_PEER = 1;

    /** 小米 / 红米 / POCO：拉 CarWith（com.miui.carlink）。 */
    public static final int MODE_XIAOMI = 2;

    /** vivo / iQOO：拉 Jovi InCar（com.vivo.carlauncher）。 */
    public static final int MODE_VIVO = 3;

    /** 荣耀：拉荣耀车联（com.hihonor.auto）。 */
    public static final int MODE_HONOR = 4;

    /**
     * 按厂商猜档位：manufacturer + brand 小写后 contains 匹配。
     *
     * @return 命中的档位；识别不了返回 null（调用方保持默认 OPPO）。
     */
    public static Integer detect(String manufacturer, String brand) {
        String s = ((manufacturer == null ? "" : manufacturer) + " "
                + (brand == null ? "" : brand)).toLowerCase(Locale.ROOT);
        if (s.contains("honor")) {
            return MODE_HONOR;
        }
        if (s.contains("xiaomi") || s.contains("redmi") || s.contains("poco")) {
            return MODE_XIAOMI;
        }
        if (s.contains("vivo") || s.contains("iqoo")) {
            return MODE_VIVO;
        }
        if (s.contains("oppo") || s.contains("oneplus") || s.contains("realme")) {
            return MODE_OPLUS;
        }
        return null;
    }

    /** 档位的可读名称，用于 UI 与日志。 */
    public static String name(int mode) {
        switch (mode) {
            case MODE_OPLUS: return "OPPO Car+ 车联";
            case MODE_XIAOMI: return "小米 CarWith";
            case MODE_VIVO: return "vivo Jovi InCar";
            case MODE_HONOR: return "荣耀车联";
            case MODE_PEER: return "手动连接";
            default: return "未知车联";
        }
    }

    /** 该档位是否需要用户在厂商页面再点一次「连接」才会开端口。 */
    public static boolean needsManualConnect(int mode) {
        return mode == MODE_VIVO || mode == MODE_HONOR;
    }
}
