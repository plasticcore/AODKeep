package com.aodkeep.hyperos;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * AOD Keep for HyperOS 1.0 (Redmi K40S / munch).
 *
 * 日志证据（HyperOS 1.0, com.miui.aod）：
 *   MiuiDozeScreenBrightnessController: sensor event:..., value:3.0
 *   AlarmTimeout: schedule BrightnessOffAlarmTimeout in 300000
 *   MiuiDozeScreenBrightnessController: Brightness Dark, pausing AOD
 *   DozeMachine: DOZE_AOD -> DOZE_AOD_PAUSING -> DOZE_AOD_PAUSED
 *
 * 即：环境光 <= 阈值 时，AOD 启动 5 分钟定时器，超时后主动把息屏显示 pause 掉。
 * 本模块做两件事：
 *   1. 让 checkToScreenOff() 直接返回，不再调度这个 5 分钟定时器；
 *   2. 兜底拦截 DozeMachine 里进入 PAUSING / PAUSED 的状态请求。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "AODKeep: ";
    private static final String AOD_PKG = "com.miui.aod";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!AOD_PKG.equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log(TAG + "loaded into " + lpparam.packageName);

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
            XposedBridge.log(TAG + "hooked checkToScreenOff");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook checkToScreenOff FAILED: " + t);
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
            XposedBridge.log(TAG + "hooked DozeMachine.requestState");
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
