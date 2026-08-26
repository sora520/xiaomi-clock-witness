# 谁动了我的闹钟 · ClockWitness

[English](README.md) | 简体中文

「谁动了我的闹钟」（ClockWitness）是一个给小米时钟（`com.android.deskclock` 18.17.0，版本号 1306001700，HyperOS 4 Beta）加"闹钟到底响没响"记录的 LSPosed 模块，用完整证据链回答一个问题：**闹钟真的响了吗？**

解决的场景：睡过了，分不清是**自己没听见**，还是**闹钟根本没响**。ClockWitness 记录每次闹钟从登记到响铃最后一秒的完整链路，第二天醒来答案就在手机里。

> **重要**
>
> 模块目前**仅在 HyperOS 4 Beta**（小米时钟 `com.android.deskclock` 18.17.0，版本号 1306001700）上测试过，其他系统版本未测试。

## 界面截图

<p align="center">
  <img src="screenshots/settings-entry.jpg" width="260" alt="时钟设置页注入的入口项" />
  <img src="screenshots/history-page.jpg" width="260" alt="闹钟响铃记录历史页" />
  <img src="screenshots/notification.jpg" width="260" alt="响铃结果通知" />
</p>

<p align="center">
<sup>左：时钟 → 闹钟设置里注入的「闹钟响铃记录」入口 · 中：在时钟内打开的原生风格历史页 · 右：每次响铃结束后的静默结果通知</sup>
</p>

## 它记录什么

一次闹钟从登记到结束的完整证据链：

| 环节 | hook 点 | 记录内容 |
| --- | --- | --- |
| 登记 | `AlarmUtils.setServiceAlarm` | 闹钟被写进系统 AlarmManager 的时刻和计划触发时间 |
| 到点触发 | `AlarmService.onStartCommand` | 响铃指令是否送达（没送达 = 系统层面的"没响"） |
| 开始响铃 | `AlarmKlaxon.start` | 真实开始响铃的时刻、与计划时间的延迟、当时闹钟音量 |
| 铃声播放 | `DefaultPlaybackDelegate.play` 等 4 个播放代理的返回值 | 铃声**是否真的放出来了**（播放失败 = 实际没响） |
| 结束 | `snoozeAlarm` / `dismissAlarm` / `dismissTimer` / `handleAlertTimeout` | 手动关闭 / 稍后提醒 / 超时自动关闭（默认 10 分钟） |
| 停止 | `AlarmKlaxon.stop` / `AlarmService.onDestroy` | 响铃总时长 |

额外抓一种关键情况：**到点触发了但始终没进入响铃流程**（TRIGGER_NO_RING），会单独记录并提示——这通常意味着省电策略/后台限制把闹钟干了。

## 在哪看记录

1. **时钟 app 内**（主要入口）：时钟 → 设置 → 闹钟设置，列表最下面会多一项 **「闹钟响铃记录」**，点击在时钟内打开原生风格的历史页——复用时钟自己的 `SettingsActivity` 承载，主题/状态栏/侧滑转场动画与 HyperOS 完全一致；页面为圆角卡片列表，支持刷新/清空/导出，深色模式自动适配。（模块往 `AlarmSettingsFragment` 注入入口 + 接管 `SettingsActivity` 内容区）
2. **通知**：每次响铃结束，时钟会发一条静默通知，如「✅ 闹钟已响铃 · 07:00 / 延迟 2秒 · 响铃 3分12秒 · 手动关闭 · 音量10」；异常时是「⚠️ 铃声播放失败」「⚠️ 音量为 0」。

模块没有桌面图标——它没有任何需要打开配置的东西，装好后在 LSPosed 里启用即可，所有记录都在时钟 app 内查看。

记录直接写在**时钟应用自己的内部存储**里（`files/clock_witness_records.jsonl`，超 512KB 自动截半），由时钟进程读写——不依赖任何跨应用访问，包可见性/自启动限制都影响不到它；模块应用的 ContentProvider 只作为尽力而为的同步副本。

## 环境要求

- 已 root 并安装 **LSPosed**（Xposed API 93+）的设备（HyperOS/MIUI 上通常是 Zygisk + LSPosed）
- 小米时钟 `com.android.deskclock` **18.17.0（版本号 1306001700）**
- Android 8.0+（minSdk 26）
- 目前仅在 **HyperOS 4 Beta** 上测试过，其他系统版本未测试

## 使用步骤

1. 从 [Releases](../../releases) 下载 `ClockWitness-<版本>.apk` 并安装。
2. 打开 LSPosed → 模块 → 启用 **谁动了我的闹钟**，作用域勾选**时钟**（manifest 已声明推荐 scope，会自动预选）。
3. 强制停止时钟应用，或重启手机，使 hook 生效。
4. 正常设闹钟睡觉。第二天醒来，答案就在通知和记录页里。

## 记录字段速查

- `延迟`：实际开始响铃 − 计划时刻（秒级小延迟正常；被省电拖延会明显偏大）
- `响了 X 分 X 秒`：真实响铃时长（从开始响到停止）
- 结束原因：手动关闭 / 稍后提醒 / 超时自动稍后提醒 / 超时后自动关闭 / 被停止
- `音量 N`：开始响铃时闹钟流音量，**0 = 等于没响**
- 图标：✅ 正常响过 · ❌ 播放失败或音量为 0 · 🔇 静音闹钟（仅振动）· ⚠️ 触发未响铃

## 实现结构

| 组件 | 职责 |
| --- | --- |
| `hook/HookEntry.java` | 全部 Xposed 钩子：登记/触发/响铃/播放代理/结束停止，以及设置页入口注入与 `SettingsActivity` 接管 |
| `hook/Recorder.java` | 时钟进程内的 JSONL 追加记录器（512KB 上限）与静默结果通知 |
| `hook/HistoryUi.java` | 原生风格历史页（圆角卡片、深色模式、刷新/清空/导出） |
| `hook/AlarmInfo.java` / `hook/Json.java` | 闹钟快照模型与零依赖 JSON 写入 |
| `MainActivity.java` / `RecordsProvider.java` | 无桌面图标的备用查看器与 ContentProvider 同步副本（主要入口在时钟 app 内） |

存储位于时钟应用自己的 `files/clock_witness_records.jsonl`，模块应用不需要任何跨应用权限。每个钩子独立 try/catch——单个 hook 失败只记日志，绝不影响时钟运行。

## 排障

- logcat 过滤 `[ClockWitness]`，所有事件与错误都在（LSPosed 日志里也能看到）。
- 单个 hook 失败只记日志，不影响时钟运行。

## 已知限制

- 历史页跟随时钟应用语言，目前只有中文。
- 模块无桌面图标，卸载请走 系统设置 → 应用管理（LSPosed 模块列表也可直达）。

## 许可

[MIT](LICENSE)
