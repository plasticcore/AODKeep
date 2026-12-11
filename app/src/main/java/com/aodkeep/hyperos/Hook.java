package com.aodkeep.hyperos;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * AOD Keep for HyperOS 1.0 (Redmi K40S / munch).
 *
 * 重要：HyperOS 1.0 上，万象息屏的 doze 逻辑并不跑在 com.miui.aod 进程里。
 * 抓到的日志显示真正执行 AOD 的进程是 com.android.systemui：
 *   am_proc_start: [0,4112,1000,com.android.systemui,added application,com.android.systemui]
 *   4112  4112 I DozeMachine: request: current=DOZE_AOD req=DOZE_AOD_PAUSING
 * 而 com.miui.aod 进程只负责设置界面（AodStyleCategoriesActivity 等）。
 * 所以模块必须注入 SystemUI 才能碰到 com.miui.aod.doze.* 这些类。
 *
 * 触发链（来自 aod.log）：
 *   MiuiDozeScreenBrightnessController: sensor event:..., value:3.0
 *   AlarmTimeout: schedule BrightnessOffAlarmTimeout in 300000
 *   MiuiDozeScreenBrightnessController: Brightness Dark, pausing AOD
 *   DozeMachine: DOZE_AOD -> DOZE_AOD_PAUSING -> DOZE_AOD_PAUSED
 *
 * 本模块：
 *   1. 让 checkToScreenOff() 直接返回，不再调度 5 分钟定时器；
 *   2. 兜底拦截 DozeMachine 进入 PAUSING / PAUSED 的状态请求。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "AODKeep: ";
    private static final String SYSTEMUI = "com.android.systemui";
    private static final String AOD_APP = "com.miui.aod";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        boolean isSystemUi = SYSTEMUI.equals(lpparam.packageName);
        boolean isAodApp = AOD_APP.equals(lpparam.packageName);
        if (!isSystemUi && !isAodApp) {
            return;
        }

        XposedBridge.log(TAG + "loaded into " + lpparam.packageName
                + " (" + lpparam.processName + ")");

        hookCheckToScreenOff(lpparam);
        hookDozeMachine(lpparam);
    }

    /** 主 hook：暗光检查 + 调度 5 分钟 BrightnessOff 定时器的入口。 */
    private void hookCheckToScreenOff(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.miui.aod.doze.MiuiDozeScreenBrightnessController",
                    lpparam.classLoader);

            XposedBridge.hookAllMethods(clazz, "checkToScreenOff", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    XposedBridge.log(TAG + "checkToScreenOff() -> blocked");
                    param.setResult(null);
                }
            });
            XposedBridge.log(TAG + "hooked checkToScreenOff in " + lpparam.packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook checkToScreenOff FAILED in "
                    + lpparam.packageName + ": " + t);
        }
    }

    /** 兜底：即使定时器漏网，也不让状态机进入 PAUSING / PAUSED。 */
    private void hookDozeMachine(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.miui.aod.doze.DozeMachine",
                    lpparam.classLoader);

            XposedBridge.hookAllMethods(clazz, "requestState", new XC_MethodHook() {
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
            XposedBridge.log(TAG + "hooked DozeMachine.requestState in " + lpparam.packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook DozeMachine FAILED in "
                    + lpparam.packageName + ": " + t);
        }
    }

    private static String nameOf(Object o) {
        if (o instanceof Enum) {
            return ((Enum<?>) o).name();
        }
        return String.valueOf(o);
    }
}
