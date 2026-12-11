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

旧模块 KeepAOD 失效，是因为它 hook 的是 MIUI 14 的另一套逻辑，HyperOS 1.0 这里换成了上面这条链路。

## 模块做了什么

1. **主 hook**：`com.miui.aod.doze.MiuiDozeScreenBrightnessController#checkToScreenOff` 直接返回，
   不再调度 5 分钟定时器。
2. **兜底 hook**：`com.miui.aod.doze.DozeMachine#requestState` 里拦截
   `DOZE_AOD_PAUSING` / `DOZE_AOD_PAUSED`，防止其它路径把 AOD 暂停。

两个 hook 都各自 try/catch，一个失败不影响另一个；失败原因会写进 LSPosed 日志。

## 构建

### 方式 A：GitHub Actions（不用装 Android Studio）

1. 新建一个 GitHub 仓库（私有公有都行）。
2. 把本目录**所有文件**上传上去，注意 `.github/workflows/build.yml` 也要在（网页拖拽上传时 `.github`
   文件夹可能被忽略，可以手动 New file 建 `.github/workflows/build.yml` 再粘贴内容）。
3. 打开仓库的 **Actions** 页 → 选 `Build APK` → **Run workflow**。
4. 跑完后在该次运行页面底部 **Artifacts** 下载 `AODKeep-debug-apk`，解压得到 `app-debug.apk`。

### 方式 B：本地 Android Studio

直接用 Android Studio 打开本目录（需要 JDK 17、Android SDK 34），Run/Build 出 debug APK。

> 依赖：`de.robv.android.xposed:api:82`（来自 `https://api.xposed.info/`）。
> 如果构建时这个仓库拉不下来，把 `settings.gradle` 里的
> `maven { url = uri("https://api.xposed.info/") }` 换成
> `maven { url = uri("https://maven.aliyun.com/repository/public") }` 再试。

## 安装与启用

1. 安装 APK（不会出现在桌面，属于正常的 Xposed 模块）。
2. 打开 **LSPosed** → 模块 → 启用 **AOD Keep**。
3. 作用域勾选 **息屏与锁屏 / 万象息屏**（包名 `com.miui.aod`，模块已内置推荐作用域）。
4. **强制停止万象息屏**让它重新加载：
   ```bash
   su -c am force-stop com.miui.aod
   ```
   或者 设置 → 应用 → 万象息屏 → 强行停止。
5. 重新息屏，进暗处等 6 分钟以上验证。

## 验证

LSPosed → 日志，搜索 `AODKeep`，应该能看到：

```
AODKeep: loaded into com.miui.aod
AODKeep: hooked checkToScreenOff
AODKeep: hooked DozeMachine.requestState
```

息屏后如果还能看到 `checkToScreenOff() -> blocked` 或 `requestState(DOZE_AOD_PAUSING) -> blocked`，
说明 hook 已经命中。

再抓一次日志确认没有 `Brightness Off` / `pausing AOD`：

```bash
adb logcat -b all -v time | findstr /i "pausing AOD DOZE_AOD_PAUSED BrightnessOff"
```

## 回滚

LSPosed 里取消勾选模块 → 强制停止 `com.miui.aod`，立即恢复原行为；或者直接卸载 APK。
不会改动系统分区，不会变砖。

## 已知风险

- 暗光下 AOD 会一直亮：耗电增加（大概 0.5%–1.5%/h），AMOLED 长期静态显示有烧屏风险，建议用会移动位置的时钟样式。
- 拦截了 `DOZE_AOD_PAUSED` 后，个别场景（口袋模式、极端省电）下 AOD 也不会暂停，介意的话可以删掉
  `Hook.java` 里 `hookDozeMachine` 的调用，只保留 `checkToScreenOff`。
- 如果 HyperOS 小版本更新后类名/方法名变了，看 LSPosed 日志里的 `FAILED` 行，把新的堆栈发出来即可按同样思路改。
