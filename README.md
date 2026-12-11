# AOD Keep（HyperOS 1.0 息屏常亮）

针对 **Redmi K40S / HyperOS 1.0（Android 14）** 的 LSPosed 模块：阻止“万象息屏”在暗光下自动暂停。

## 日志依据

抓到的 `aod.log` 里，灭屏流程是这样的（19:39–19:44）：

```
MiuiDozeScreenBrightnessController: sensor event:33171029, value:5.0 isPocketMode:false
MiuiDozeScreenBrightnessController: sensor event:33171029, value:3.0 isPocketMode:false
AlarmTimeout: AlarmTimeout schedule BrightnessOffAlarmTimeout in 300000
...
AlarmTimeout: AlarmTimeout executing BrightnessOffAlarmTimeout
MiuiDozeScreenBrightnessController: Brightness Dark, pausing AOD
DozeMachine: request: current=DOZE_AOD req=DOZE_AOD_PAUSING
DozeMachine: transition: old=DOZE_AOD_PAUSING new=DOZE_AOD_PAUSED
DisplayPowerController: Brightness [-1.0] reason changing to: 'screen_off'
```

结论：环境光降到 3–5 lux 后，`MiuiDozeScreenBrightnessController` 会挂一个 **300000 ms（5 分钟）** 的
`BrightnessOffAlarmTimeout`；5 分钟内一直暗着，就调用 `checkToScreenOff()` 把 AOD 从 `DOZE_AOD`
打到 `DOZE_AOD_PAUSED`，同时把屏幕彻底关掉。

### 关键：这段代码跑在 SystemUI 里

同一个日志里还能看到：

```
am_proc_start: [0,4112,1000,com.android.systemui,added application,com.android.systemui]
4112  4112 I DozeMachine: request: current=DOZE_AOD req=DOZE_AOD_PAUSING
```

即 pid 4112 是 **`com.android.systemui`**，AOD 的 doze 逻辑（`com.miui.aod.doze.*` 这些类）实际运行在
SystemUI 进程里；`com.miui.aod` 进程只负责设置界面（`AodStyleCategoriesActivity` 等）。

所以：

- 旧模块 KeepAOD 失效，不只是因为方法变了，更是因为它把作用域放在 `com.miui.aod`，根本没注入 SystemUI；
- **本模块必须勾选 SystemUI 作用域才会生效**，只勾“万象息屏”是看不到日志的。

## 模块做了什么

1. **作用域**：注入 `com.android.systemui`（主）和 `com.miui.aod`（设置界面，可选）。
2. **拦截类加载**：`com.miui.aod.doze.*` 这些类不在 SystemUI 的 base dex 里，直接 `findClass`
   会 `ClassNotFoundException`（它们由 SystemUI 的插件 / AOD APK 通过另一个 ClassLoader 加载）。
   模块挂 `ClassLoader.loadClass` 和 `BaseDexClassLoader.findClass`，等类被加载出来再 hook。
3. **主 hook**：`MiuiDozeScreenBrightnessController#checkToScreenOff` 直接返回，不再调度 5 分钟定时器。
4. **兜底 hook**：`DozeMachine#requestState` 里拦截 `DOZE_AOD_PAUSING` / `DOZE_AOD_PAUSED`。

所有 hook 都各自 try/catch，失败原因会写进 LSPosed 日志。

## 构建

### 方式 A：GitHub Actions（不用装 Android Studio）

1. 新建一个 GitHub 仓库（私有公有都行）。
2. 把本目录**所有文件**上传上去，注意 `.github/workflows/build.yml` 也要在（网页拖拽上传时 `.github`
   文件夹可能被忽略，可以手动 New file 建 `.github/workflows/build.yml` 再粘贴内容）。
3. 打开仓库的 **Actions** 页 → 选 `Build APK` → **Run workflow**。
4. 跑完后在该次运行页面底部 **Artifacts** 下载 `AODKeep-debug-apk`，解压得到 `app-debug.apk`。

### 方式 B：本地 Android Studio

直接用 Android Studio 打开本目录（需要 JDK 17、Android SDK 34），Run/Build 出 debug APK。

> 依赖：`de.robv.android.xposed:api:82`（来自 `https://api.xposed.info/`，已配阿里云备用仓库）。

## 安装与启用

1. 安装 APK（不会出现在桌面，属于正常的 Xposed 模块）。
   > 装过旧版本的话先卸载再装：CI 每次构建用的 debug 签名不同，覆盖安装会报“应用未安装”。
2. 打开 **LSPosed** → 模块 → 启用 **AOD Keep**。
3. 作用域勾选：
   - **系统界面 / System UI**（`com.android.systemui`）← 必须
   - 万象息屏（`com.miui.aod`）← 可选
4. **重启 SystemUI** 让模块注入（AOD 代码在 SystemUI 里，强制停止万象息屏没用）：

   ```bash
   su -c killall com.android.systemui
   ```

   或者直接重启手机。
5. 重新息屏，进暗处等 6 分钟以上验证。

## 验证

LSPosed → 日志，搜索 `AODKeep`，应该能看到：

```
AODKeep: loaded into com.android.systemui (com.android.systemui)
AODKeep: class loading hooks installed
AODKeep: class seen: com.miui.aod.doze.DozeMachine via ...
AODKeep: hooked DozeMachine.requestState on ...
```

息屏后如果还能看到 `checkToScreenOff() -> blocked` 或 `requestState(DOZE_AOD_PAUSING) -> blocked`，
说明 hook 已经命中。

> 如果只有 `not in ... base loader` 而没有 `class seen:`，说明 AOD 的类还没有被加载（息屏一次就会加载），
> 或者该类用了更特殊的加载方式，把完整日志发出来即可。

## 回滚

LSPosed 里取消勾选模块 → 重启 SystemUI（`su -c killall com.android.systemui`）或重启手机，立即恢复原行为；
或者直接卸载 APK。不会改动系统分区，不会变砖。

## 已知风险

- 暗光下 AOD 会一直亮：耗电增加（大概 0.5%–1.5%/h），AMOLED 长期静态显示有烧屏风险，建议用会移动位置的时钟样式。
- 注入 SystemUI 属于比较敏感的位置；如果出现 SystemUI 崩溃/重启，取消勾选并重启即可恢复。
- 如果 HyperOS 小版本更新后类名/方法名变了，看 LSPosed 日志里的 `FAILED` 行，把新的堆栈发出来即可按同样思路改。
