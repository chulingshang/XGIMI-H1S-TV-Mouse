# XGIMI H1S 电视鼠标（TV Mouse）

给**没有触摸屏、只有 D-pad 遥控器**的 Android TV / 投影仪加一个鼠标指针。

本项目是为 **极米 XGIMI H1S 投影仪（Android 5.1.1 / API 22 / armeabi-v7a）** 写的，
但思路适用于任何 D-pad-only 的 Android 设备。

> ⚠️ **本项目代码由 AI 生成**（DeepSeek Harness 会话中与 AI 协作完成），
> 参考了下列开源项目的设计思路，见 [参考项目](#参考项目)。
> 代码按 MIT 协议开源，仅供参考，使用风险自负。

---

## 它解决什么问题

Android TV 上的很多应用（尤其是网页套壳、自绘界面、云游戏、远程桌面）只能用触摸操作，
遥控器方向键根本点不到。市面上现成的 TV 鼠标方案（MATVT、tvpointer 等）大多要求
**Android 8.0+ / API 24+**，在 Android 5.1 的老投影仪上直接装不上。

本项目在 **API 22** 上实现了一套可用的鼠标模式：

| 操作 | 效果 |
|---|---|
| 方向键 ↑↓←→ | 移动白色光标环（长按加速） |
| OK / Enter | 点击光标所在位置 |
| MENU | 开 / 关鼠标模式 |
| VOL + / − | 调光标速度 |
| 语音「打开优酷」 | 打开鼠标模式（见下方“语音启动”） |
| `http://<设备IP>:8899/on` | 手机/浏览器远程打开 |

---

## 技术要点（为什么这么写）

### 1. 光标用无障碍悬浮窗画

`AccessibilityService` + `TYPE_ACCESSIBILITY_OVERLAY`（API 22 刚好引入）画一个
33×33 的白色圆环 + 一个高亮框，`FLAG_NOT_TOUCHABLE` 保证它不吃触摸事件。

### 2. 按键：`onKeyEvent` 过滤

服务声明 `canRequestFilterKeyEvents="true"` + `flagRequestFilterKeyEvents`，
在 `onKeyEvent()` 里处理方向键 / OK / MENU / 音量键。

### 3. 点击：三级降级

1. 先用无障碍节点 `ACTION_CLICK`（原生控件最稳）；
2. 节点点不动（WebView / 自绘界面）→ 写 `/sdcard/touch.cmd`，交给一个
   带 `uinput` 权限的守护进程注入真实触摸事件；
3. 再不行 → 尝试 `su -c input tap`（本机无 su 时跳过）。

守护进程 `tvctl-touch`（`assets/tvctl-touch`，来自作者早前的 TV Click 项目）
以 root 身份创建 `/dev/input/eventN` 虚拟触摸屏，监听 `/sdcard/touch.cmd`。
本 App 自己拿不到 `uinput` 权限（`/dev/uinput` 属 `system:net_bt_stack`），
所以只能复用这个已有守护，或在有 root 的机器上自行拉起。

### 4. 按键过滤互斥（本项目最坑的地方）

在极米这套 ROM 上实测发现：**同一时刻只有一个无障碍服务能收到过滤后的按键**。
只要极米语音（`com.xgimi.duertts`）或 TV Click 也开着，方向键就永远送不到我们这里，
表现为“光标画出来了但按键不动”。

所以 `MouseSwitch` 做了**独占切换**：

- 打开鼠标 → 把无障碍列表整体换成「只有 TV Mouse」，其它服务先存起来；
- 关闭鼠标 → 把之前存的那份列表原样写回去。

### 5. 语音启动（极米专属，可选）

极米语音说「打开优酷」时，云端下发的是 `LaunchApp com.cibn.tv`（硬编码包名）。
所以本项目把包名伪装成 `com.cibn.tv`、label 写成「优酷」，语音就能拉起本 App。
`MainActivity` 用 `Theme.NoDisplay`，启动即开鼠标、不弹任何页面。

> 这一步是**极米私有链路**，其它设备没有意义，可以删掉 `MainActivity` 的伪装。

### 6. 开机自启（需要系统权限）

`BootReceiver` 监听 `BOOT_COMPLETED`，开机后按上次状态重新设置无障碍列表。
这需要 `WRITE_SECURE_SETTINGS`（signature 级权限），普通安装拿不到，
所以要把 APK 放到 `/system/priv-app/`（需要 root + 可写 /system）。

---

## 安装

### 方式 A：普通安装（不重启自启，需手动开无障碍）

```bash
adb install -r apk/TVMouse-v1.2.apk
# 然后在 设置 → 辅助功能 里打开「电视鼠标」
```

### 方式 B：系统应用（开机自启，推荐）

```bash
adb root
adb push apk/TVMouse-v1.2.apk /sdcard/TVMouse.apk
adb shell mount -o rw,remount /system
adb shell mkdir -p /system/priv-app/TVMouse
adb shell cp /sdcard/TVMouse.apk /system/priv-app/TVMouse/TVMouse.apk
adb shell chmod 644 /system/priv-app/TVMouse/TVMouse.apk
adb shell sync
adb shell mount -o ro,remount /system
adb reboot
```

重启后 `BootReceiver` 会自动把服务加进无障碍列表，无需再手动开。

### 卸载 / 回滚

```bash
adb root
adb shell mount -o rw,remount /system
adb shell rm -rf /system/priv-app/TVMouse
adb shell mount -o ro,remount /system
adb reboot
```

---

## 从源码构建

`app/build.ps1` 是 Windows PowerShell 构建脚本，需要：

- Android SDK build-tools 33.0.2（`aapt2` / `zipalign` / `apksigner` / `d8`）
- `platforms/android-33/android.jar`
- JDK 17 或 21
- 一个独立的 `r8.jar`（新版 d8，老版 d8 在 JDK 21 上会崩）

脚本用 `aapt2 → javac → d8 → 打包 → zipalign → apksigner` 手工流水线，
不依赖 Gradle。改一下脚本顶部的路径即可复用。

> 注意：`assets/tvctl-touch` 是一个预编译的 ARM 二进制（来自作者早前的 TV Click 项目），
> 没有源码。如果你的设备没有这个守护进程，点击会退化成“仅无障碍节点点击”。

---

## 已知限制

- **按键过滤互斥**：鼠标开着时，极米语音 / TV Click 的无障碍能力会被摘掉，按 MENU 关闭后自动恢复。
- **点击依赖守护进程**：`tvctl-touch` 需要有 `uinput` 权限的进程拉起；没有它时，WebView / 自绘界面点不动。
- **伪装包名**：占用 `com.cibn.tv`，装真正的优酷 TV 版会冲突。
- **只在极米 H1S（Android 5.1.1）实测过**，其它设备请自行验证。

---

## 参考项目

本项目的设计思路参考了以下开源项目（它们大多要求 API 24+，无法直接在 H1S 上运行）：

- [virresh/matvt](https://github.com/virresh/matvt) — MATVT，经典 TV 虚拟鼠标，用 ADB 协议注入 `input tap`
- [eskey-tech/tvpointer](https://github.com/eskey-tech/tvpointer) — 无障碍服务实现的方向键指针（Apache-2.0）
- [haarshpandey797/androidtv-pointer](https://github.com/haarshpandey797/androidtv-pointer) — D-pad 指针 + `dispatchGesture` 点击
- [virusdeflect21/foss-browser-android-tv](https://github.com/virusdeflect21/foss-browser-android-tv) — TV 浏览器带 remote mouse pointer

---

## 免责声明

- 本项目代码由 AI 生成，作者不对其正确性、安全性作任何保证。
- 把 APK 放进 `/system/priv-app/` 会修改系统分区，操作不当可能导致设备无法开机，请先做好备份。
- 伪装包名、修改无障碍列表等操作有副作用，使用前请理解其原理。

## License

[MIT](LICENSE)