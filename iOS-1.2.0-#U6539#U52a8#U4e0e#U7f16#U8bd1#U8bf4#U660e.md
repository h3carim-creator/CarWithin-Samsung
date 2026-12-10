# CarWithin iOS 1.2.0 — 450CL-C 圆屏 + 画面调节

基于 fork 的 Android v1.1.0 功能，为 iOS 端补上「春风 450CL-C 3.5 寸圆屏投屏」以及「边距 / 缩放 / 位移」调节，并配置 GitHub Actions 云端编译 unsigned IPA。版本号已升级到 **1.2.0（build 20）**，与 Android 版对齐，并作为附件一同发布在 GitHub Release `v1.2.0`。

> ⚠️ **未经实际测试**：本次发布的 IPA 为未签名构建，未在真机上完成完整功能验证。本机 CarPlay 启动、各车型出画、后台/锁屏行为仍需实机确认。详见文末「我验证了什么 / 没验证什么」。

## 改了什么

| 文件 | 改动 |
|---|---|
| `App/FrameAdjust.swift`（新增） | 画面调节数据结构（四边边距/缩放/位移），`UserDefaults` 持久化；CoreImage 合成算法逐行对齐 Android `InstrumentOutput.drawCropped`，保证两端所见即所得 |
| `App/CfmotoOutput.swift` | `CfmotoProfile` 新增 `frameAdjust` 字段与 `round35`（450CL-C）档位；`fittedImage` 在该档位应用调节算法 |
| `App/MotorcycleProfile.swift` | 新增 `cfmoto450CLC` 档位（H.264 over PXC 10920/10921/10922、25FPS、2.5Mbps、握手协商尺寸，实车 544×512）及说明文案 |
| `App/ReceiverViewController.swift` | 输出选择新增「春风 450CL-C 圆屏」；「画面」页新增「圆屏画面调节」入口 + 滑块页（边距/缩放/位移，可一键重置） |
| `App/Info.plist` | 版本 1.0.6 → 1.1.0（build 18 → 19）→ **1.2.0**（build 20，与安卓版对齐） |
| `.github/workflows/build-ios.yml`（新增） | macOS runner 上 `generate_project.py` + `xcodebuild`（unsigned）编译并打包 IPA，产出为 Actions artifact |

## 画面调节说明

- **四边边距**：正值把画面往内缩（该边留黑），0 = 铺满，范围 0–240 px。
- **画面缩放**：100% = 恰好填满边距安全区，>100% 放大（超出裁掉），<100% 缩小留黑，范围 50–200%。
- **画面位移**：正值 = 画面右/下移，范围 -100–100。

算法顺序与 Android 完全一致：黑底 → 按边距内缩得安全区 → 源画面按安全区宽高比等比居中裁切（不变形）→ 以安全区中心按缩放扩展/收缩 → 叠加位移 → 超出画布裁掉。默认参数下画面铺满，与原有行为一致，不影响其他仪表档位。

## 编译出的 IPA 能直接用吗？

⚠️ **关于"MFi 身份"的准确说明**：这个 App 不是 CarPlay 配件，**你不需要自己去申请苹果 MFi 认证、加入 MFi 计划或具备任何开发者资质**。但"本机 CarPlay"功能确实依赖一组配件身份数据（`certificate.p7b` / `leaf.cer` / `private.x963`，一组 Apple Accessories 签发的 EC 证书+私钥）——没有它，App 界面会显示"需要导入 MFi 身份"且"启动本机 CarPlay"按钮是灰的。这组证书是**上游公开 IPA 里现成的资源，可合法从安装包提取**（上游 `SOURCE-BUILD.md` 明确说明），**已内置进本 Release 的 IPA**，你拿到就能用，不用自己导入。

- 本 Release 的 IPA 已内置身份文件，**侧载后"启动本机 CarPlay"按钮即可点亮**，无需任何认证步骤。
- 唯一限制是 **unsigned IPA 需要侧载安装**（AltStore / 巨魔 / 爱思等，或用自己的开发者证书重签）。
- 如果你**从零用纯源码自行编译**，源码按上游约定不附带身份文件（也不应提交到公开仓库），需从已公开 IPA 提取这三个文件放进 `App/BundledIdentity/` 再打包——用的仍是现成公开数据，不是申请认证。

## 如何获取 IPA

1. **推荐**：直接在 GitHub Release `v1.2.0` 下载 `CarWithin-1.2.0-unsigned.ipa`（与 APK 同页）。
2. 侧载安装即可；身份文件已内置，无需导入认证。
3. 若从 Actions 的 Artifacts 直接下载 `CarWithin-iOS-unsigned`，注意 CI 从源码编译的产物**不含身份文件**（按钮会是灰的），需要按上文把三个身份文件放进包根目录，或用本 Release 的 IPA。

> Release 中的 IPA 已由 GitHub Actions 从源码真实编译产出（见文末"断线修复"记录），版本号 1.2.0（build 20）。

也可以本地编译（需 Mac + Xcode）：

```sh
python3 Tools/generate_project.py
xcodebuild -project TDSCarKit.xcodeproj -scheme TDSCarKit \
  -configuration Release -sdk iphoneos CODE_SIGNING_ALLOWED=NO \
  -derivedDataPath build/source build
```

## 我验证了什么 / 没验证什么

- ✅ Swift 改动文件括号平衡、枚举 switch 穷尽性、`CfmotoProfile` 构造调用点、YAML 语法均通过静态检查。
- ✅ 画面变换算法用 Python 模拟矩阵验证：crop 区域正确映射到 target，默认参数铺满画布。
- ✅ 云端 `xcodebuild` 真实编译（见 Actions 运行结果）——这是 Swift 语法与 API 用法的最终校验。
- ❌ 无法在沙箱做真机出画验证（需要实际 iPhone + 春风 450CL-C 仪表）。
- ❌ 未签名，无法在沙箱做 iOS 签名/安装验证。

---

## 断线修复（2026-12-05，已发布到 v1.2.0 Release）

真机日志 `CarWithin-diagnostics.txt` 显示：iPhone 本机 CarPlay 会话正常，但把画面转发到春风 450CL-C 仪表约 5~7 秒后，`TCP10920` 被仪表 reset（errno 54 / ECONNRESET），表现为"连上几秒就断"。

**根因**：春风仪表的通知类命令 `0x10470`（及 `0x104a0/0x103b0/0x103a0/0x10020`）需要回一个保留 identifier 的 `command+1` 空 ack，时间同步命令 `0x10450` 需要回带时区的 JSON。iOS 的 `PxcConnection.control()` 此前只记日志不回 ack，仪表等不到确认约 10 秒后主动断链。安卓实机版有对应处理（见 `TailingConnection.java`）。

**修复**：
- `App/PxcConnection.swift`：上述通知命令回 `command+1` 空 ack（保留 identifier）；`0x10450` 回时间/时区 JSON。
- `App/CfmotoOutput.swift`：450CLC 圆屏断线后统一走自动重连（带 3 分钟上限），不再失败一次就彻底停止。

**编译与交付**：
- 由 GitHub Actions 从源码真实编译（run `47476271323`，success），已注入内置 MFi 身份文件（`certificate.p7b`/`leaf.cer`/`private.x963`），按钮可点亮。
- 交付：`ipa/CarWithin-1.2.0-unsigned.ipa`（SHA-256 `5ef2269e…`）；另存一份 `ipa/CarWithin-1.2.0-断线修复测试版.ipa` 便于识别。
- **已发布到 v1.2.0 Release**：Release 内旧 IPA 已替换为本修复版（哈希 `5ef2269e…`），Release 说明已加入断线修复记录。tag 仍为 `ee47c36`，未新建版本。

**请重点验证**：投屏是否能持续超过 10 秒不再断；日志里应出现"会话通知 0x10470 已回 0x10471 确认"，且不再有"控制通道未命名命令 0x00010470"。若仍断，请导出新的诊断日志。

---

## 1.3.0 改动（待测试，未发布）

- **禁用检测更新**：移除"检查更新"入口，并让自动/手动检测检查直接返回，避免提示更新到上游原项目 App。版本记录页保留（仅本地展示，不弹升级）。
- **版本号**：1.3.0（build 21），与 Android 1.3.0 对齐。
- 编译走 GitHub Actions 临时分支 `ci/1.3.0-ios-build`（未改 main、未发 Release），产物注入内置 MFi 身份后交付。

---

## 450CLC 约 6 秒断连修复（2026-12-09，测试版，1.3.0 基础上）

真机日志显示：ack 与 SN 校验均已生效、本机 CarPlay 全程正常，但推给春风仪表的画面每约 120 帧（6~7 秒）后被仪表 reset（errno 54 / ECONNRESET），仪表随即反复重新握手。

**根因**：iOS 450CLC 用固定 25 FPS / 2.5 Mbit/s 编码（日志"协商@30，编码 25 FPS"），且只在首帧强制 IDR；而 Android 实机稳定版跟随仪表协商帧率（实车 30 FPS）、码率按比例换算到 3.0 Mbit/s、每 0.5 秒强制请求一个 IDR。仪表解码器长时间无关键帧/帧率节奏不符导致失步，主动 reset TCP10920/10922。

**修复**（`App/CfmotoOutput.swift`）：
- 编码帧率跟随仪表协商值，码率按本档位基准线性换算（450CLC 2.5M@25 → 30fps 时 3.0M）。
- 推帧循环每 0.5 秒强制请求一个 IDR 关键帧，对齐 Android `MirrorSession` 的 `REQUEST_SYNC_FRAME` 节奏。

**编译与交付**：GitHub Actions 从源码真实编译（临时分支 `ci/1.3.0-ios-framefix`，因 CI 只能读远端分支；未改 main、未发 Release），产物注入内置 MFi 身份文件后交付。**等你真机测试稳定后再决定是否推 main / 发版。**

**请验证**：投屏应能持续超过 30 秒不再断；日志"协商…编码 30 FPS / 3.0 Mbit/s"，且不再出现"TCP10920 链路中断：仪表接收 TCP失败（54）"。若仍断，导出新日志。

---

## 450CLC 约 7 秒断连·真正根因修复（2026-12-09，测试版，基于上一节）

真机日志再次显示：ack、SN 校验、30 FPS/3.0M 编码、每 0.5 秒 IDR 全部生效，但推帧每约 120 帧（6~7 秒）仪表仍 reset TCP10920（errno 54）。上一节的"帧率/IDR"修复**未能解决**。

**真正根因（对齐上游 xmz28/CarWithin 已合入的修复）**：450CLC 圆屏 HUID 为 `CRCP250600850`，属 **CRCP 固件**。上游源码注释明确：

> CRCP 竖屏仪表自己不发控制心跳，10922 的任一通道静默约 7 秒就会被仪表复位。

我们的 fork 基于旧版，`PxcConnection` 在 SN 校验、时间同步之后就再也不在 10922 控制通道发任何帧，控制通道静默约 7 秒 → 仪表 reset 整个会话。这与上游 issue #96/#119 的实测现象（约 7 秒 / ECONNRESET 54）完全一致，也是前两次修复（ack、IDR）都没命中的原因。

**修复**：
- `App/PxcConnection.swift`：移植上游主动心跳机制。新增 `sendsControlHeartbeat` / `heartbeatInterval` 参数、`heartbeatTimers` 字典；在 10922 控制通道连接建立的第一时间启动定时器，每 2 秒主动发 `0x70000000` 心跳（复用上游 `startControlHeartbeat`，写失败即触发会话重连，每 socket 去重，退出/关闭时清理）；`0x70000001`（心跳回执）与 `0x201c1` 静默忽略避免刷屏。
- `App/CfmotoOutput.swift`：`CfmotoProfile` 新增 `needsControlHeartbeat`，仅 450CLC 圆屏（`round35`）开启；5 寸/6.2 寸 CFDL16 固件保持关闭，不影响已稳定机型。

**编译与交付**：GitHub Actions 从源码真实编译（临时分支 `ci/heartbeat-ios-build`，run `48328019847`；未改 main、未发 Release），产物注入内置 MFi 身份文件后交付。**等你真机测试稳定后再决定是否推 main / 发版。**

**请验证**：投屏应能持续超过 30 秒不再断；日志应出现"已启动 CAR_CTRL 主动心跳（0x70000000，间隔 2.0s）"与"→ CAR_CTRL 心跳 #1/#30…"，且不再出现"TCP10920 链路中断：仪表接收 TCP失败（54）"。若仍断，导出新日志。

**参考**：上游 issue #96（约 7 秒 ECONNRESET 54）、#119（春风断连建议排查心跳机制）、MOTO-HUB 文档 `TBOX_STREAMING_CONTRACT.md`（固件心跳超时兼容处理）。
