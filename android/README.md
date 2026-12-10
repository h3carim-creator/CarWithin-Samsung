# CarWithin Android

**简体中文** · [English](README.en.md) · [CarWithin 项目首页](../README.md)

CarWithin 在同一台 Android 手机上接收系统 CarLife 画面，支持手机预览、触控回传和 Wi-Fi Direct 仪表投屏。

> **本 Fork 附加功能（春风 450CLC 圆屏版）**：新增「春风450CLC 3.5寸(圆屏)」输出选项；设置页新增「Car+ 画面边距」（上/下/左/右四滑块 + 圆屏实时预览，边距 0 = 画面铺满整个圆、四边与圆边重合）；投屏页与诊断页可「一键复制日志 / 清空日志」。详情见 [仓库首页](../README.md)。

> **多品牌车联支持（本次新增）**：在保留 OPPO Car+ 的基础上，接入小米 CarWith、vivo Jovi InCar、荣耀车联。应用按 `Build.MANUFACTURER / Build.BRAND` **自动检测机型**并拉起对应车联 App；也可在「设置 → 车联品牌」手动指定或切回自动。四家均走百度 CarLife+ 七端口通道，画面/触控/投屏链路共用，仅「拉起哪家 App」和手机身份证明策略不同（OPPO 严格 MD5，其余宽松放行，逻辑参考 [carone](https://github.com/taksssss/carone)）。

## 支持的车联品牌

| 手机品牌 | 车联 App | 包名 | 连接动作 |
|---|---|---|---|
| OPPO / 一加 / 真我 | Car+ 车联 | `com.oplus.ocar` | 拉起后自动连 CarLife |
| 小米 / 红米 / POCO | CarWith | `com.miui.carlink` | 拉起后自动连 CarLife |
| vivo / iQOO | Jovi InCar | `com.vivo.carlauncher` | 跳厂商页面后需在手机端点一次「连接」 |
| 荣耀 | 荣耀车联 | `com.hihonor.auto` | 跳厂商页面后需在手机端点一次「连接」 |

自动检测优先按厂商/品牌关键字匹配，识别不了时默认 OPPO（历史行为）。「设置 → 车联品牌」可手动覆盖，切回「自动检测机型」即恢复按机型判断。

## 下载与安装

从 [GitHub Releases](https://github.com/xmz28/CarWithin/releases) 下载带有 Android APK 附件的版本，在手机上打开 APK 并按系统提示安装。最低安装目标为 Android 8.0（API 26）。同机 CarLife 还需要手机自带兼容的车联组件（见上表四家之一）。OPPO Car+ 已真机验证；小米 / vivo / 荣耀为本次新增接入，需按各自机型与车联版本独立验证。

## 开始使用

1. 打开手机 Wi-Fi，让仪表进入其投屏或导航互联模式。
2. 在 CarWithin 首页打开「当前输出」，选择仪表类型，扫描并连接自己的仪表。首次扫描按系统提示授予附近设备或位置权限。
3. 回首页点「启动本机 CarLife」。应用会按机型自动拉起对应车联 App：OPPO / 小米跳转后一般自动连上；vivo / 荣耀跳转后需在厂商页面再点一次「连接」，端口开启后本应用自动接上。进入车联画面后可回 CarWithin 查看界面或切换全屏。应用会向已连接的仪表发送画面，后续启动也会尝试重连上次成功连接的仪表。
4. 无画面时，从「当前输出」先测试动态测试图。使用结束后，在首页停止 CarLife。

### Samsung / 通用 Android 原生螢幕投屏（本地修改版）

本修改版另提供「啟動 Samsung 原生投屏」入口：通过 Android MediaProjection 请求用户授权，直接擷取当前手机屏幕，不再依赖 OPPO Car+、小米 CarWith、vivo Jovi InCar 或荣耀车联。授权后把 Google Maps 切到前景，CarWithin 会将画面送往已连接的 CFMOTO 450CLC 圆屏仪表。

- 先连接 CFMOTO 仪表，再启动 Samsung 原生投屏并允许系统的屏幕共享提示。
- 建议手机横向显示 Google Maps；仪表预览会尽量完整缩放画面，而不是裁掉手机屏幕上下区域。
- 此模式是单向画面传输，不提供仪表触控回传到手机；导航操作仍需在手机上完成。
- Android 会在状态栏显示屏幕共享/投屏提示；点击「停止 Samsung 原生投屏」即可结束。

「设置 → 画面帧率」可选 20、25 或 30 FPS，用于本机 CarLife 和九号 5 寸。实际帧率取决于手机和仪表。其他仪表沿用各自的投屏预设。

## 兼容性

| 设备或功能 | 验证范围 |
|---|---|
| OPPO PHB110，Android 16 | 已验证本机 CarLife 出画与触控 |
| 九号 KZ110 5 寸 | 已验证 OPPO 同机 CarLife 到仪表出画 |
| 九号 7 寸、九号 4.3 寸 | 实验模式，待对应仪表验证 |
| 台铃 4.3 寸、极核 6.2 寸 | 已接入协议预设，待 CarWithin 真机验证 |
| 春风 CFMOTO 450CLC 3.5 寸圆屏（本 Fork） | 已真机验证 CarLife 出画与连续推流（OnePlus PLZ110 / Android 17，仪表 CFMOTO-8C48FB） |
| Samsung Galaxy S24 Ultra | 已加入 MediaProjection 原生画面来源代码；尚待 S24 Ultra 与 450CL-C 实车验证 |

## 从源码构建

用 Android Studio 打开本目录。需要 JDK 21 和 Android SDK 37。首次构建由 Gradle Wrapper 下载对应版本和依赖。

为保持与仓库历史 APK 相同的调试签名，构建前先在本目录恢复固定 keystore：

```bash
base64 -d debug.keystore.b64 > app/debug.keystore
./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon
```

Windows PowerShell 可用：

```powershell
certutil -decode debug.keystore.b64 app/debug.keystore
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug --no-daemon
```

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

Linux 或 macOS 使用 ./gradlew，参数相同。Debug APK 位于 app/build/outputs/apk/debug/。正式发行包使用发布者自己的发行签名；应用版本和构建号定义在 app/build.gradle.kts。

Android 的「关于 → 检查更新」从仓库 Latest 读取 update.json。独立发布且不标记 Latest 的 Android 包请从 Releases 手动下载。

代码按仓库的 [AGPL-3.0](../LICENSE) 发布。复用模块和第三方文本见 [Android 第三方声明](THIRD_PARTY_NOTICES.md)。
