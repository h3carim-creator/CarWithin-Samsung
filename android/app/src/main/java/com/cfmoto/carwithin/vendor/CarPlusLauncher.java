// 拉起厂商车联/互联 App：四家包名与入口不同，移植自 carone 的 CarPlusLauncher.kt。
// 本项目为 Android 工程（有 androidx），用 Java 实现；日志出口改为调用方注入的 Consumer<String>，
// 与 CarWithin 的 ProjectionService.record() 对接，避免引入 carone 的 AppLog 依赖。
package com.cfmoto.carwithin.vendor;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * 拉起厂商车联 App（手机端），七条通道由它自己监听，我们不 bind、不 hook。
 *
 * <p>四家规则（取自 carone 实机验证）：
 * <ul>
 *   <li>OPPO Car+ / 小米 CarWith：拉起后自动连 CarLife；</li>
 *   <li>vivo Jovi InCar / 荣耀车联：跳到厂商页面后需在手机端点一次「连接」才开端口；</li>
 *   <li>各厂商入口组件可能不存在，逐个做 enabled/exported/权限校验，最后退回 launchIntent。</li>
 * </ul>
 *
 * <p>包可见性：Android 11 起不声明 {@code <queries>} 时 getPackageInfo 一律抛
 * NameNotFoundException；本项目 Manifest 已声明全部目标包。
 */
public final class CarPlusLauncher {
    private CarPlusLauncher() {}

    /** 日志出口（由 ProjectionService 注入），可为 null。 */
    private static volatile Consumer<String> SINK;

    public static void setSink(Consumer<String> sink) {
        SINK = sink;
    }

    private static void log(String msg) {
        Consumer<String> s = SINK;
        if (s != null) {
            s.accept(msg);
        }
    }

    /** Car+ 本体（ColorOS 自带）。 */
    public static final String PKG_CAR_PLUS = "com.oplus.ocar";
    public static final String ACTIVITY_CARLIFE = "com.oplus.ocar.CarlifeActivity";
    /** 七通道由 OPPO 定制的 com.baidu.carlife.oppo 提供。 */
    public static final String PKG_CARLIFE_OPPO = "com.baidu.carlife.oppo";

    /** 显式组件：包名 + 类名 + 可选 action + 可选 int extra。 */
    public static final class Comp {
        public final String pkg;
        public final String cls;
        public final String action;
        public final String[] extraKeys;
        public final int[] extraValues;

        public Comp(String pkg, String cls) {
            this(pkg, cls, null, null, null);
        }

        public Comp(String pkg, String cls, String action) {
            this(pkg, cls, action, null, null);
        }

        public Comp(String pkg, String cls, String[] extraKeys, int[] extraValues) {
            this(pkg, cls, null, extraKeys, extraValues);
        }

        public Comp(String pkg, String cls, String action, String[] extraKeys, int[] extraValues) {
            this.pkg = pkg;
            this.cls = cls;
            this.action = action;
            this.extraKeys = extraKeys;
            this.extraValues = extraValues;
        }
    }

    /** 一家厂商互联 App 的全部入口。 */
    public static final class Vendor {
        public final String name;
        public final String pkg;
        public final List<Comp> launch;
        public final List<Comp> settings;
        public final List<String> alsoPkgs;

        Vendor(String name, String pkg, List<Comp> launch, List<Comp> settings, List<String> alsoPkgs) {
            this.name = name;
            this.pkg = pkg;
            this.launch = launch;
            this.settings = settings;
            this.alsoPkgs = alsoPkgs;
        }

        Intent asIntent(Comp c) {
            Intent i = new Intent();
            i.setComponent(new ComponentName(c.pkg, c.cls));
            if (c.action != null) {
                i.setAction(c.action);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (c.extraKeys != null && c.extraValues != null) {
                for (int k = 0; k < Math.min(c.extraKeys.length, c.extraValues.length); k++) {
                    i.putExtra(c.extraKeys[k], c.extraValues[k]);
                }
            }
            return i;
        }

        Intent launchIntent(Context ctx) {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            return i;
        }
    }

    private static final Vendor V_OPPO = new Vendor(
            "Car+ 车联",
            PKG_CAR_PLUS,
            Collections.singletonList(new Comp(PKG_CAR_PLUS, ACTIVITY_CARLIFE)),
            Arrays.asList(
                    new Comp(PKG_CAR_PLUS, "com.oplus.ocar.settings.connect.ConnectTypeRouteActivity",
                            new String[]{"protocol_type", "connect_type"}, new int[]{3, 1}),
                    new Comp(PKG_CAR_PLUS, "com.oplus.ocar.settings.connect.WirelessConnectGuideActivity",
                            new String[]{"type", "connect_type"}, new int[]{3, 1})
            ),
            Collections.singletonList(PKG_CARLIFE_OPPO)
    );

    private static final Vendor V_XIAOMI = new Vendor(
            "CarWith",
            "com.miui.carlink",
            Collections.singletonList(new Comp("com.miui.carlink", "com.miui.carlink.castfwk.usb.CarlifeAdbActivity")),
            Collections.singletonList(new Comp("com.carwith.launcher", "com.carwith.launcher.settings.phone.UCarScreenSettingsActivity")),
            Collections.singletonList("com.carwith.launcher")
    );

    private static final Vendor V_VIVO = new Vendor(
            "Jovi InCar",
            "com.vivo.carlauncher",
            Collections.singletonList(new Comp(
                    "com.vivo.carlauncher",
                    "com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity",
                    "vivo.carlauncher.intent.action.CARLIFE_WLAN")),
            Collections.singletonList(new Comp("com.vivo.carlauncher", "com.vivo.carlauncher.setting.phone.JoviInCarSettingActivity")),
            Collections.singletonList("com.vivo.car.networking")
    );

    private static final Vendor V_HONOR = new Vendor(
            "荣耀车联",
            "com.hihonor.auto",
            Arrays.asList(
                    new Comp("com.hihonor.auto", "com.hihonor.auto.settings.ManagerActivity"),
                    new Comp("com.hihonor.auto", "com.hihonor.auto.SupportCarListActivity")
            ),
            Collections.singletonList(new Comp("com.hihonor.auto", "com.hihonor.auto.settings.ManagerActivity")),
            Collections.singletonList("com.baidu.carlife.honor")
    );

    private static Vendor vendor(int mode) {
        switch (mode) {
            case VendorDetector.MODE_OPLUS: return V_OPPO;
            case VendorDetector.MODE_XIAOMI: return V_XIAOMI;
            case VendorDetector.MODE_VIVO: return V_VIVO;
            case VendorDetector.MODE_HONOR: return V_HONOR;
            default: return null;
        }
    }

    public static String vendorName(int mode) {
        Vendor v = vendor(mode);
        return v == null ? "厂商互联 App" : v.name;
    }

    /** 这家装了没：主包或任一辅助包出现就算在。 */
    public static boolean hasVendor(Context ctx, int mode) {
        Vendor v = vendor(mode);
        if (v == null) {
            return false;
        }
        if (installed(ctx, v.pkg)) {
            return true;
        }
        for (String pkg : v.alsoPkgs) {
            if (installed(ctx, pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean installed(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Intent 是否真能起来：组件存在、enabled、exported 且权限已授予。 */
    private static boolean canStart(Context ctx, Intent intent) {
        try {
            ActivityInfo ai = intent.resolveActivityInfo(ctx.getPackageManager(), 0);
            if (ai == null || !ai.enabled || !ai.exported) {
                return false;
            }
            if (ai.applicationInfo != null && !ai.applicationInfo.enabled) {
                return false;
            }
            String perm = ai.permission;
            if (perm == null) {
                return true;
            }
            return ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 拉起该档位的车联 App。
     *
     * @return true 表示已发出 Intent（不代表已在厂商页面完成连接）。
     */
    public static boolean launchVendor(Context ctx, int mode) {
        Vendor v = vendor(mode);
        if (v == null) {
            log("不支持的车联档位：" + mode);
            return false;
        }
        List<Intent> candidates = new ArrayList<>();
        for (Comp c : v.launch) {
            candidates.add(v.asIntent(c));
        }
        Intent main = v.launchIntent(ctx);
        if (main != null) {
            candidates.add(main);
        }
        for (Intent intent : candidates) {
            if (canStart(ctx, intent)) {
                try {
                    ctx.startActivity(intent);
                    log("已拉起 " + v.name + "（" + intent.getComponent() + "）");
                    return true;
                } catch (Throwable t) {
                    log("拉起 " + v.name + " 失败：" + t.getClass().getSimpleName());
                }
            }
        }
        log("没有可启动的 " + v.name + " 组件（是否已安装=" + hasVendor(ctx, mode) + "）");
        return false;
    }

    /** 跳厂商互联设置页：专用设置 Activity → 厂商主界面 → 系统设置。 */
    public static boolean openVendorSettings(Context ctx, int mode) {
        Vendor v = vendor(mode);
        List<Intent> candidates = new ArrayList<>();
        if (v != null) {
            for (Comp c : v.settings) {
                candidates.add(v.asIntent(c));
            }
            Intent main = v.launchIntent(ctx);
            if (main != null) {
                candidates.add(main);
            }
        }
        candidates.add(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        for (Intent intent : candidates) {
            if (canStart(ctx, intent)) {
                try {
                    ctx.startActivity(intent);
                    log("已打开 " + vendorName(mode) + " 的设置页");
                    return true;
                } catch (Throwable t) {
                    log("打开设置页失败：" + t.getClass().getSimpleName());
                }
            }
        }
        return false;
    }

    /** 强杀 Car+ 后台进程：上一轮会话没收干净时会占着七端口，只能杀掉重启。 */
    public static boolean killBackground(Context ctx) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return false;
            }
            am.killBackgroundProcesses(PKG_CAR_PLUS);
            log("已清理 Car+ 后台进程（上一轮会话残留）");
            return true;
        } catch (Throwable t) {
            log("清理 Car+ 后台进程失败：" + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 一行说明两包安装情况，便于进日志。 */
    public static String describe(Context ctx) {
        return "Car+ " + version(ctx, PKG_CAR_PLUS) + " / 车联组件 " + version(ctx, PKG_CARLIFE_OPPO);
    }

    public static String version(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
            // longVersionCode 需 API 28+，本项目 minSdk 26 故用兼容写法避免低版本 NoSuchFieldError。
            long code = android.os.Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + "(" + code + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "未安装";
        } catch (Throwable t) {
            return "查询失败";
        }
    }
}
