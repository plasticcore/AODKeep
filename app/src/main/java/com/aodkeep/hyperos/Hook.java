package com.aodkeep.hyperos;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * AOD Keep for HyperOS 1.0 (Redmi K40S / munch).
 *
 * 两个关键事实（都来自 aod.log / LSPosed 日志）：
 *
 * 1. AOD 的 doze 逻辑跑在 com.android.systemui 进程里（pid 4112），不是 com.miui.aod。
 * 2. 但 com.miui.aod.doze.* 这些类并不在 SystemUI 的 base dex 里，
 *    用 lpparam.classLoader 直接 findClass 会 ClassNotFoundException。
 *    它们由 SystemUI 的插件/AOD APK 通过另一个 ClassLoader 加载。
 *
 * 所以本模块不再直接 findClass，而是挂 ClassLoader.loadClass 和
 * BaseDexClassLoader.findClass，等目标类被真正加载的那一刻再 hook，
 * 这样不管它在哪个 APK、哪个 ClassLoader 里都能命中。
 *
 * 触发链：
 *   MiuiDozeScreenBrightnessController: sensor event:..., value:3.0
 *   AlarmTimeout: schedule BrightnessOffAlarmTimeout in 300000
 *   MiuiDozeScreenBrightnessController: Brightness Dark, pausing AOD
 *   DozeMachine: DOZE_AOD -> DOZE_AOD_PAUSING -> DOZE_AOD_PAUSED
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "AODKeep: ";
    private static final String SYSTEMUI = "com.android.systemui";
    private static final String AOD_APP = "com.miui.aod";

    private static final String CLS_BRIGHTNESS =
            "com.miui.aod.doze.MiuiDozeScreenBrightnessController";
    private static final String CLS_DOZE_MACHINE =
            "com.miui.aod.doze.DozeMachine";

    /** 防止同一个类被重复 hook。 */
    private static final Set<String> HOOKED =
            Collections.synchronizedSet(new HashSet<String>());
    /** 只打印一次 class seen 日志，避免刷屏。 */
    private static final Set<String> SEEN =
            Collections.synchronizedSet(new HashSet<String>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSTEMUI.equals(lpparam.packageName) && !AOD_APP.equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log(TAG + "loaded into " + lpparam.packageName
                + " (" + lpparam.processName + ")");

        // 有的版本类就在 base dex 里，先直接试一次
        tryDirect(lpparam, CLS_BRIGHTNESS);
        tryDirect(lpparam, CLS_DOZE_MACHINE);

        // 关键：拦截类加载，等 AOD 的类从插件/AOD APK 里被加载出来
        hookClassLoading();

        XposedBridge.log(TAG + "class loading hooks installed");
    }

    private void tryDirect(XC_LoadPackage.LoadPackageParam lpparam, String name) {
        try {
            onClassLoaded(XposedHelpers.findClass(name, lpparam.classLoader));
        } catch (Throwable t) {
            XposedBridge.log(TAG + name + " not in " + lpparam.packageName
                    + " base loader, will wait for it");
        }
    }

    private void hookClassLoading() {
        XC_MethodHook seen = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }
                Object result = param.getResult();
                if (result instanceof Class) {
                    onClassLoaded((Class<?>) result);
                }
            }
        };

        try {
            XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", seen);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook ClassLoader.loadClass FAILED: " + t);
        }

        try {
            Class<?> bdl = Class.forName("dalvik.system.BaseDexClassLoader");
            XposedBridge.hookAllMethods(bdl, "findClass", seen);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook BaseDexClassLoader.findClass FAILED: " + t);
        }
    }

    private void onClassLoaded(Class<?> c) {
        if (c == null) {
            return;
        }
        String n = c.getName();
        if (n.startsWith("com.miui.aod.") && SEEN.add(n)) {
            XposedBridge.log(TAG + "class seen: " + n + " via " + c.getClassLoader());
        }
        if (CLS_BRIGHTNESS.equals(n)) {
            hookBrightness(c);
        } else if (CLS_DOZE_MACHINE.equals(n)) {
            hookDozeMachine(c);
        }
    }

    /** 主 hook：暗光检查 + 调度 5 分钟 BrightnessOff 定时器的入口。 */
    private void hookBrightness(Class<?> c) {
        if (!HOOKED.add("brightness")) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(c, "checkToScreenOff", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    XposedBridge.log(TAG + "checkToScreenOff() -> blocked");
                    param.setResult(null);
                }
            });
            XposedBridge.log(TAG + "hooked checkToScreenOff on " + c.getClassLoader());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook checkToScreenOff FAILED: " + t);
        }
    }

    /** 兜底：不让状态机进入 PAUSING / PAUSED。 */
    private void hookDozeMachine(Class<?> c) {
        if (!HOOKED.add("dozemachine")) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(c, "requestState", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    String state = nameOf(param.args[0]);
                    if (state.contains("DOZE_AOD_PAUSING") || state.contains("DOZE_AOD_PAUSED")) {
                        XposedBridge.log(TAG + "requestState(" + state + ") -> blocked");
                        param.setResult(null);
                    }
                }
            });
            XposedBridge.log(TAG + "hooked DozeMachine.requestState on " + c.getClassLoader());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook DozeMachine FAILED: " + t);
        }
    }

    private static String nameOf(Object o) {
        if (o instanceof Enum) {
            return ((Enum<?>) o).name();
        }
        return String.valueOf(o);
    }
}
