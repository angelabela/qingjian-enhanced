# Floating Scanner V2 — Design and Implementation Plan

> Status: In progress  
> Project standard: QDES 1.0  
> Compatibility baseline: Android minSdk 26 / targetSdk 36 from the current app module; verify API 26+ behavior and current target-device behavior before implementation.

## Non-negotiable constraints

1. Keep the existing scanner implementation (currently known as `ScanOverlayService`) intact and usable throughout this project.
2. Build V2 alongside V1. Do not delete, rename destructively, replace, or silently route the existing entry point to V2 before acceptance.
3. Provide an explicit, reversible way to launch V2 for development/testing. V1 remains the default/fallback until the user accepts V2.
4. Do not remove or regress existing scanner behavior, including continuous scanning, verification-code monitoring, vibration preferences, theme integration, and current permission/lifecycle handling. Confirm the actual current implementation before changing any of these.
5. Do not produce or deliver a release/install APK during intermediate stages. Build the final APK only after all agreed V2 capabilities, automated checks, regression checks, and acceptance criteria have passed.
6. Never claim real-device validation unless a test on the user's device is explicitly confirmed.

## Current V1 audit (baseline branch: `test/1130-raw-token-candidate-regression`)

- Existing floating implementation: `scan/ScanOverlayService.kt` (about 1,667 lines). It currently combines foreground-service and WindowContext lifecycle, overlay construction, drag/resize gestures, CameraX preview/analysis/capture, ZXing-C++ decoding, ML Kit barcode fallback, OCR capture, torch, scan-area geometry, deduplication/stability checks, prefix filtering, and result delivery.
- Existing full-screen scanner: `scan/BarcodeScannerActivity.kt`; it contains a separate CameraX/ML Kit scanning path and can also start the floating service based on the existing preference.
- Existing content helpers: `scan/ScanContent.kt` already parses Wi-Fi QR payloads, URLs, OTP-like codes, and phone numbers. V2 should reuse or extract this behavior behind a typed classifier rather than create divergent parsing rules.
- Existing settings: `scan/ScanPreferences.kt` and `settings/page/ScanSettingsActivity.kt` persist full/floating mode, auto-enter, vibration, and prefix filtering. These settings and their semantics must remain compatible.
- Existing Android dependencies already include CameraX, ML Kit barcode scanning, ML Kit Chinese text recognition, ZXing core, and ZXing-C++ Android bindings. Do not add another recognition dependency until a concrete capability gap is demonstrated.
- Current app module configuration is minSdk 26 / targetSdk 36, arm64-v8a only. The scanner V2 compatibility baseline follows the app module, not API 21.
- Repository design is native Android Views/Canvas, theme colors come from Rust Palette, and current theme/effect customization must remain intact.

### V1 risks to avoid repeating in V2

- The V1 service is a large mixed-responsibility class; V2 must separate overlay UI, camera lifecycle, frame processing, recognition adapters, classification, and actions.
- Avoid a second independent camera pipeline implementation hidden inside a screen Activity; use a shared camera/capture abstraction for V2 entry points.
- Keep CameraX lifecycle, image-proxy closure, cancellation, ML Kit client closure, and executor shutdown explicit and testable.
- Preserve the Android 11+ display-associated WindowContext behavior that protects the current Android 16 floating-window path.
- Do not change V1 settings defaults, permission flow, prefix filtering, auto-enter, continuous scanning, vibration, or existing scan-result broadcast while V2 is under development.

## Product goal

Create a modern, independently implemented floating visual-recognition tool for Qingjian. It should support:
- A draggable floating entry point with clear idle, scanning, success, and error states.
- A bounded selection/scan frame with magnified preview where practical.
- QR and common barcode recognition, with continuous and batch scan support.
- OCR for Chinese and English, with selectable/copyable recognized text.
- Local-first content classification for URLs, phone numbers, Wi-Fi payloads, verification codes, addresses, and general text.
- Contextual result actions, such as copy, open, translate, call, or save, with confirmation for potentially risky actions.
- Optional translation and scan history as later stages, not prerequisites for the first scanner foundation.
- Accessible labels, TalkBack support, and reduced-motion behavior.

## Architecture boundaries

Keep the new implementation isolated from V1 and from the input engine:
- Floating UI: presentation, drag gestures, state transitions, and result-sheet presentation only.
- Capture/input adapter: obtains only images/content permitted by Android APIs and explicit user consent. Never bypass secure-window or platform capture restrictions.
- Image pipeline: crop, rotate, scale, and bounded preprocessing.
- Recognition adapters: barcode and OCR engines behind interfaces; no engine-specific types leak into UI.
- Classifier: deterministic local classification with typed results.
- Action layer: validates and executes user-selected actions; never auto-open untrusted links or auto-connect to networks.
- Persistence: opt-in, minimal metadata/history; do not persist raw screenshots by default.
- Lifecycle coordinator: cancellation, resource release, permission revocation, and configuration changes.

Use explicit typed models and one source of truth for scanner state. Recognition must run off the main thread. Do not couple scanner work to Rust candidate prediction/rendering.

## Visual and motion rules

- Reuse Qingjian theme tokens; do not hard-code theme colors in feature components.
- Respect existing typography, spacing, corner-radius, and icon conventions after auditing the repository's actual design system.
- Use consistent touch targets (normally at least 48dp), contrast, and responsive bounds.
- Define named motion tokens for duration and easing; avoid arbitrary per-view timings.
- Dragging must remain finger-tracked. Cancel conflicting animations when a new gesture begins.
- State transitions must be reversible and must not leave stale overlays.
- Stop nonessential animation and release camera/image resources when hidden or stopped.
- Respect Android reduced-motion/accessibility settings; never rely on animation alone to communicate state.
- Blur, translucency, glow, and continuous effects must have a low-cost fallback.

## Privacy, permissions, and safety

- Use Android-supported APIs and request permissions only when the user invokes the corresponding capability.
- Explain screen capture/camera use at the point of need.
- Prefer on-device recognition. No screenshot or OCR text upload without explicit user consent.
- Do not persist source images by default.
- Treat OTPs, passwords, payment data, and other sensitive strings as sensitive; avoid logging their contents.
- Show the destination/domain before opening a URL. Require explicit user action for links, calls, Wi-Fi connections, and other external actions.
- Respect secure-window restrictions and app privacy boundaries.

## Staged delivery

### Stage 0 — Audit and isolation
- Inspect current branch, scanner entry points, `ScanOverlayService`, permissions, lifecycle, settings, theme tokens, dependencies, and relevant tests.
- Record V1 behavior and create a regression checklist.
- Identify the current capture mechanism and Android 16 compatibility risks.
- Create a V2 package/module boundary and a reversible developer/test entry point.
- No destructive edits to V1.

### Stage 1 — V2 foundation and floating interaction
- Implement V2 state machine, floating entry point, drag bounds, gesture cancellation, overlay lifecycle, and accessible state descriptions.
- Add unit tests for state transitions, bounds, and cancellation.
- Validate V1 still launches and behaves as before.

### Stage 2 — Capture and barcode recognition
- Add the capture adapter using supported Android APIs.
- Add QR/common barcode formats, duplicate suppression, continuous scanning, batch results, and vibration preference integration.
- Add malformed/low-light/rotated/partial-code test coverage.

### Stage 3 — OCR and result classification
- Add Chinese/English OCR adapter, selection/copy, typed local classifier, and contextual result panel.
- Cover URL, phone, Wi-Fi, OTP, address, and plain text; sensitive data must not be written to logs.
- Verify no main-thread recognition and correct cleanup after cancellation.

### Stage 4 — Polish and advanced capabilities
- Add magnified preview, optional translation, optional history, and refined motion/visual states.
- Verify accessibility, large font, landscape, split-screen, theme changes, and reduced motion.
- Translation/history must remain independently switchable if they add weight or privacy cost.

### Stage 5 — Acceptance and release
- Run build, unit/integration tests, lint/static checks, and the full V1 regression suite.
- Verify API compatibility and install/signature/version metadata.
- Complete user acceptance on the target device; distinguish automated validation from real-device validation.
- Only after all capabilities and acceptance criteria pass, create the final signed release APK and report versionName/versionCode separately from workflow number.

## Acceptance gates

A stage is not complete merely because it compiles. Each stage requires:
- A concise change list and affected-file list.
- Tests added/updated and their actual results.
- Explicit V1 regression status.
- Performance/lifecycle/privacy review relevant to that stage.
- No unresolved critical/high-severity defect.

The overall project is not accepted until V2 meets the agreed feature scope, V1 remains available for comparison, and the user confirms acceptance. APK generation/delivery is deferred until then.

## 实施记录

### Stage 1（悬浮入口与基础交互）— 已提交，待 CI 编译验证

本阶段已新增独立的 `ScannerV2OverlayService` 与 `ScannerV2EntryActivity`，并在「设置 → 扫码设置」增加独立的 V2 预览入口。

已实现：
- 单独的 V2 悬浮服务和预览 Activity，不复用 V1 的窗口、CameraX 生命周期或设置开关。
- 申请悬浮窗权限后可启动；入口为可拖动胶囊/悬浮球，点击展开或收起。
- 拖动坐标限制在当前显示区域，保存并恢复位置。
- 轻量入场和展开反馈动画；系统关闭动画时跳过动画。
- 使用当前青简主题 Palette 的品牌色、表面色和文字色。
- 提供独立关闭入口；V1 设置、默认值和扫码服务未被替换或删除。
- V2 当前没有启动相机、没有请求 CAMERA 运行时权限、没有采集屏幕或图像。

尚未完成：
- 本阶段代码尚未通过 Android CI 编译/测试；当前分支没有触发构建工作流。
- 尚未在真实设备验证悬浮窗权限返回、Android 16 显示边界、横竖屏变化和系统回收。
- 展开面板目前只是阶段占位提示，扫码框、相机预览、条码/OCR 均未接入。

下一阶段：完成 V2 扫描框视觉与触摸交互、尺寸/形状切换和屏幕边界适配；在此之前不接相机 pipeline。

### Stage 2（智能取景框交互骨架）— 已提交，待 CI 编译验证

已新增 `ScannerV2FrameView` 并接入 V2 悬浮服务：
- 展开悬浮入口时，在独立窗口显示取景框；收起时移除取景框，不影响 V1。
- 单指拖动取景框，位置按当前显示区域边界夹紧。
- 双指捏合调整取景框窗口尺寸，宽度限制 220–360dp，高度限制 150–280dp。
- 轻触切换横向/方形取景框样式；形状、位置和缩放尺寸在关闭预览后保存在 V2 独立偏好中。
- 修正双指缩放结束后的手指残留事件，避免第二根手指抬起后意外把取景框拖走。
- 窗口移除期间的布局更新采用安全检查，避免对已分离窗口继续更新。
- 辅助功能描述包含拖动、缩放和形状切换提示。
- 取景框使用青简主题品牌色绘制四角定位线和中心辅助线，并提供低成本入场动画。
- 仍然不启动 CameraX、不采集屏幕、不执行 OCR/条码识别；本阶段只实现交互与绘制层。

验证边界：源码已推送到功能分支，但没有触发 APK 工作流，因此尚无 Gradle/Android 编译结果，也未在 Android 16 真机验证多指事件、系统手势冲突、旋转/分屏后的窗口边界。下一步先补足尺寸/位置状态与显示配置变化处理，再进入相机适配前的测试。


### Stage 2.5（响应式几何与 ROI 映射基础）— 源码已提交，待 CI 验证

本阶段继续保持相机关闭，只完善取景框与后续相机适配之间的几何契约：

- 新增纯 Kotlin `ScannerV2Geometry`，提供屏幕边界夹紧、悬浮入口避让、预览坐标到源图像像素 ROI 的映射。
- ROI 映射显式要求 preview 与 image 的宽高，并区分 `FIT_CENTER`（留黑边/letterbox）和 `FILL_CENTER`（中心裁切）；输出像素矩形会裁剪到真实图像边界，不猜测图像尺寸。
- 悬浮入口展开时，取景框自动寻找最近的不重叠位置；拖动悬浮入口或取景框、缩放取景框时重新约束位置。
- 取景框宽高和坐标在屏幕配置变化后重新夹紧；悬浮入口本身也会按当前显示区域限制最大宽高，避免窄屏/分屏窗口下入口越界，并保存调整后的 V2 独立状态。布局尺寸读取关联的 WindowContext display metrics，不触碰 V1 设置。
- 新增 JUnit 几何测试：边界夹紧、入口避让、FIT_CENTER letterbox、FILL_CENTER center-crop、ROI 越界裁剪。

验证边界与后续事项：
- 本阶段尚未运行 Gradle/JUnit/Android 编译，测试结果待 CI；没有生成 APK。
- 尚未在 Android 16 真机验证旋转、分屏、外接显示器、系统栏/刘海安全区以及悬浮窗拖动手感。
- 当前 bounds 使用 overlay 所关联 Display 的 display metrics；后续接入真实 CameraX PreviewView 时，必须以 PreviewView 实际布局尺寸、实际 image proxy 尺寸、旋转角度和 PreviewView 的 scale type 建立变换，不能直接把当前屏幕坐标当作图像坐标。
- 如果窗口空间不足以放下两个悬浮元素，避让算法会优先保证取景框在边界内；无法同时满足不重叠时保留边界内位置，后续需在真机交互阶段评估是否改为自动收起入口或允许用户手动移动。
- 仍未启动 CameraX、未请求 V2 相机权限、未捕获图像、未运行条码/OCR。V1 `ScanOverlayService` 未修改。

下一步：先让无 APK 的 Android 编译/单元测试 CI 验证本阶段代码，再根据测试结果修正；通过后再做取景框视觉裁切区域与真实 PreviewView 的坐标对齐设计。


### Stage 3（取景孔径与图像坐标变换协议）— 源码已提交，待 CI 验证

- 取景框实际可扫描孔径已抽为共享几何计算，绘制与后续图像裁剪使用同一组内边距；方形样式保持原有视觉位置，不改变现有外观布局。
- ROI 转换现在显式支持 ImageProxy 的 0/90/180/270 度顺时针旋转，以及预览水平镜像；转换时先在显示方向坐标中处理 FIT_CENTER 留边或 FILL_CENTER 中心裁切，再逆变换回源图像像素，最后夹紧到图像边界。
- 新增测试覆盖扫描孔径、四种旋转方向、水平镜像和既有裁切映射。

重要边界：
- 这是可复用的纯几何层，不代表 CameraX 已接入。真正接入时仍须使用 PreviewView 实际尺寸、实际 scaleType、ImageProxy.imageInfo.rotationDegrees、图像真实宽高和相机前摄镜像配置，并验证 CameraX 的 ViewPort/cropRect 关系。
- 当前未申请相机权限、未打开相机、未处理 ImageProxy，也未进行真实识别。
- 尚未运行 Gradle 编译和 JUnit；项目 app 的 preBuild 当前挂有 Rust NDK、词库及在线 Emoji 数据准备任务，不能把普通 Android build/test 命令误当成无副作用的纯单元测试。后续需设计明确隔离这些打包前置任务的 CI 路径，且不得生成 APK。


### APK-free CI 验证通道

新增 `.github/workflows/scanner-v2-compile-tests.yml`：
- 仅在 V2 源码、V2 单元测试、相关 Gradle 配置或该 workflow 改动时运行，也可手动触发。
- 只执行 `compileDebugKotlin` 与 `testDebugUnitTest`。
- 显式排除 `cargoNdk`、`stageData`、`downloadNotoEmojiLottie`，避免调用完整打包前置下载任务。
- 不执行 `assembleDebug`、`assembleRelease`、签名、APK 上传；末尾检查 APK 输出目录没有 APK 文件。

此 CI 的目的仅为编译与 JVM 单元测试，不是可安装构建，也不替代完整发布前构建或真机验收。

### Stage 3 自动化验证结果（2026-12-01）

专用工作流 `scanner-v2-compile-tests` 的 Run #1（ID `46637902437`，提交 `85413fafc914edc34f9e334cc8bdebd235154fb7`）已完成，结论为 success：
- `compileDebugKotlin` + `testDebugUnitTest` 步骤成功。
- `Assert no APK was assembled` 步骤成功。
- 该工作流没有生成 APK；不代表 Release 构建或真机验收通过。

### Stage 3.1（状态机生命周期回归测试）— 已提交，等待 CI

新增 `ScannerV2ContractTest.kt`，为纯 Kotlin reducer 增加状态转换测试，覆盖：
- 打开后先请求相机权限，权限授予后进入启动态，CameraX 就绪后进入预览态。
- 权限拒绝、重新尝试、错误码规范化。
- 开始识别、结果展示、关闭结果后继续预览。
- 连续扫描继续、模式切换时清除旧结果。
- 闪光灯仅在相机活动状态允许开启，关闭时复位。
- 关闭过程拒绝迟到的 CameraReady/ResultFound 事件，Closed 后清理临时状态并保留用户选项。
- 形状和连续扫描选项可在未启动相机时保存。

本阶段只新增 JVM 单元测试，没有改变 V1/V2 运行时行为，没有请求相机权限、启动相机或生成 APK。等待专用 CI 报告真实测试结果。

下一阶段先以 reducer 测试和 CameraX 生命周期设计为基础，再接入相机权限与预览；相机服务类型、Android 14+ while-in-use 限制、Android 16 目标行为和悬浮窗口生命周期必须单独审查，不能直接把 V1 的实现复制到 V2。


### Stage 3.1（状态机生命周期回归测试）— CI 已通过

专用工作流 `scanner-v2-compile-tests` Run #4（ID `46640354903`，head SHA `b60c194c002ac3c677bb01c6798bb85b1fbb9b00`）已完成，结论为 success：
- Android Kotlin 编译成功。
- `testDebugUnitTest` 成功。
- `Assert no APK was assembled` 成功。
- 该次 CI 未生成 APK；未执行 Release 构建、签名或真机验收。

### Stage 3.2（异步会话代际保护）— 源码已提交，等待 CI

新增纯 Kotlin `ScannerV2SessionEpoch`，为每次扫描激活分配单调递增的 session epoch。CameraProvider Future、ImageAnalysis 帧和 ML Kit Task 可能在用户关闭扫描后才完成；后续 CameraX adapter 必须在回调提交状态/结果前核对 epoch，旧会话回调不得污染重新打开的新会话。

新增 JVM 测试覆盖：
- 每次重新打开获得不同 epoch。
- 关闭后重开，旧 epoch 回调被拒绝。
- 旧会话的迟到 end 操作不能结束新会话。
- 重复结束与空闲失效操作安全。
- 同一时间不允许启动两个活动会话。

本阶段只增加会话代际协议与测试，没有接入 CameraX、没有申请相机权限、没有启动相机、没有修改 V1，也没有生成 APK。后续实现 CameraX adapter 时，必须将 epoch 检查落实到 provider listener、analyzer、recognition completion 和主线程 UI 回调，并保证每个 ImageProxy 在所有路径恰好释放一次。


### Stage 3.3（CameraX 生命周期协调层）— 源码已提交，等待 CI

新增纯 Kotlin `ScannerV2CameraLifecycleCoordinator`，将未来 CameraX adapter 的生命周期顺序独立出来：
- 仅允许 IDLE → STARTING → BOUND → STOPPING → IDLE 的单会话流程。
- CameraProvider/绑定完成回调必须携带当前 session epoch；迟到的旧会话回调会被拒绝。
- 用户停止与相机绑定失败共用确定性清理顺序：先停止 analyzer，再 unbind camera use cases，再关闭识别客户端，最后关闭 analyzer executor。
- 各清理步骤独立保护；某一步异常不会阻止后续资源释放。
- 绑定失败只允许终止它自己仍处于 STARTING 的会话；epoch 校验与进入 STOPPING 在同一临界区完成，避免迟到失败回调误停新会话。

新增 5 项 JVM 测试覆盖绑定有效性、清理顺序、旧会话迟到回调、绑定失败和清理异常。

本阶段仅实现平台无关的生命周期协议，没有创建 CameraX provider/use case，没有申请 CAMERA 运行时权限，没有启动相机或生成 APK；V1 未修改。下一阶段再设计 Activity 前台授权流程和 Android 14+/target 36 camera foreground-service 启动约束，不能从当前 specialUse camera-free 服务直接切换为 camera FGS。


### Stage 3.4（相机前台服务启动门禁）— 纯 Kotlin 策略与测试已提交

依据 Android 官方前台服务规则，增加纯 Kotlin `ScannerV2CameraLaunchPolicy`，为下一阶段真正创建 Camera FGS 前提供可测试的启动门禁：

- 必须同时满足 Activity 当前可见、CAMERA 运行时权限已授予，策略才返回 Allowed。
- Activity 不可见时优先拒绝，即使系统权限查询曾返回已授予，也不能据此从后台创建 camera FGS。
- 缺少 CAMERA 权限时拒绝启动。
- 此策略是调用方的必要保护，不替代 Android 系统权限检查；实际启动仍需在可见 Activity 生命周期内执行，并处理 `SecurityException` 与 `ForegroundServiceStartNotAllowedException`。
- 新增 4 项 JVM 测试，覆盖允许启动、后台拒绝、权限缺失和双重条件均失败时的拒绝优先级。

本阶段没有修改 Manifest、EntryActivity 或悬浮服务；没有请求 CAMERA 权限、没有创建 camera FGS、没有启动 CameraX，也没有生成 APK。V1 未修改。

#### 下一阶段的实际接入约束

1. 在用户可见的 V2 EntryActivity 中请求 CAMERA 运行时权限；拒绝时保留 camera-free 悬浮预览，并给出可理解的原因。
2. 只有用户在可见 Activity 中明确点击“开始扫描”，且权限仍有效，才启动独立的 camera foreground service；不能让当前 specialUse 悬浮预览服务自行升级或从后台启动 camera FGS。
3. 独立 camera service 在创建后立即按 Android 要求调用 `startForeground`，Manifest 声明 `camera` 类型和 `FOREGROUND_SERVICE_CAMERA`；通知明确显示正在使用相机并提供停止入口。
4. 相机停止、权限撤销、Activity/overlay 关闭、服务销毁和启动异常均汇入已测试的生命周期协调器，确保 epoch 失效和资源按序释放。
5. 只有 camera FGS 骨架和权限流程验证通过后，才接入 CameraX Preview/Analysis。

Android 官方依据：
- camera 类型要求 CAMERA runtime permission 与 `FOREGROUND_SERVICE_CAMERA`，并受 while-in-use 限制。
- Android 14+ 对需要 while-in-use 权限的 FGS 在创建时进行检查；必须从可见 Activity 发起，不能仅凭后台 `checkSelfPermission` 返回 granted 推断可以启动。
- 前台服务需先 `startForegroundService()`，再由 Service 调用 `startForeground()`，并处理权限/启动异常。


### Stage 3.5（可见 Activity 相机权限申请）— 已提交，等待 CI

更新 `ScannerV2EntryActivity`，增加独立的「申请相机权限」操作：

- 只有用户主动点击按钮时才调用 Android CAMERA runtime permission 请求；进入 V2 预览或启动悬浮入口不会自动弹权限框。
- 申请前检查 Activity 处于 resumed 且未 finishing；后台/不可见状态不会触发权限请求。
- 已授权、用户拒绝、尚未授权均显示明确状态；拒绝权限不影响 camera-free 悬浮预览。
- 本阶段获得权限后不会启动相机，也不会启动 camera foreground service；页面明确提示当前只完成授权流程。
- 沿用已测试的纯 Kotlin launch policy；V1 权限流程和扫码实现未修改。

**为什么暂不启动 camera FGS：** Android 官方要求 CAMERA 权限在启动 camera 类型前台服务前已经授予，而且 Android 14+ 会在服务创建/提升时检查 while-in-use 状态。当前 V2 尚无 CameraX use case；单独启动一个不执行相机工作的 camera FGS 不符合实际功能边界。因此将 camera FGS 的注册、通知、start/stop 与 CameraX provider/use cases 放在同一阶段实现，确保服务启动后立即开始真实预览，并在关闭时一并释放资源。

本阶段没有创建 CameraX provider、没有打开摄像头、没有采集图像、没有 OCR/条码识别，也没有生成 APK。自动化 CI 结果待本次提交触发后确认；尚未在 Android 16 真机验证系统权限弹窗与拒绝/永久拒绝路径。

### Stage 3.6（CameraX 真实预览接入方案审查）— 实施前技术门禁

本次完成 V1 CameraX 代码、V2 窗口结构、Manifest 权限和当前依赖审查；本次只提交接入方案，不启动相机、不创建空转 camera FGS，也不生成 APK。

#### 已确认的复用条件

- 当前依赖已包含 CameraX camera-camera2、camera-lifecycle、camera-view 1.4.2；不再添加重复 CameraX 依赖。
- 当前依赖已包含 ML Kit Barcode 17.3.0、Chinese Text Recognition 16.0.1、ZXing core 3.5.3 和 ZXing-C++ Android 3.1.1；后续按识别模式按需创建客户端，不在预览启动时全部初始化。
- Manifest 已声明 CAMERA、FOREGROUND_SERVICE、FOREGROUND_SERVICE_CAMERA；现有 V1 camera service 和 V2 camera-free specialUse overlay service 分开注册。V2 需要新增独立 camera service 声明，不修改 V1 service。
- V1 ScanOverlayService.startCamera() 的可复用经验包括 PreviewView、ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST、UseCaseGroup + ViewPort 和 CameraX 生命周期绑定；V1 中大量 UI、前缀过滤、ZXing fallback、结果分发逻辑不复制到 V2。

#### V2 真实预览必须采用的窗口结构

V2 当前取景框是独立 WindowManager 窗口中的自绘 View。真实预览接入时不能简单把 PreviewView 叠加到现有取景框之上，否则窗口层级可能让预览遮住准星，或者取景框的半透明遮罩挡暗整个预览。

下一次运行时代码提交必须将 CameraX 预览 Surface 与取景框绘制放入同一个相机窗口根容器：底层 PreviewView，顶层透明取景框交互层。相机窗口的屏幕位置/尺寸必须与已保存的 V2 frame bounds 一致；相机窗口关闭后恢复 camera-free 取景框窗口。悬浮入口仍由现有 V2 overlay service 管理，V1 窗口不参与。

#### CameraX 坐标映射规则

- Preview 与 ImageAnalysis 应加入同一个 UseCaseGroup，通过真实 PreviewView 布局宽高、display rotation 和 ViewPort.FILL_CENTER 构建共享视口。
- ROI 优先使用 PreviewView.outputTransform 与 ImageProxyTransformFactory 输出的 transform，通过 CameraX CoordinateTransform 将取景框 aperture 映射到 ImageProxy 坐标；必须考虑 ImageProxy.cropRect、旋转和前摄镜像。
- 已有 ScannerV2Geometry.mapPreviewRectToImage() 保留为纯几何 fallback/单元测试工具，不得替代真实 CameraX transform，也不得假设 PreviewView 与 ImageProxy 的宽高比例相同。
- aperture 必须来自 ScannerV2FrameView.scanApertureRect()；绘制、自动对焦点和识别 ROI 使用同一个几何来源。

#### 相机服务启动与资源关闭顺序

1. 用户在可见 ScannerV2EntryActivity 明确点击「开始扫描」；重新检查 Activity resumed、CAMERA permission granted、悬浮窗权限和服务状态。
2. 由该可见 Activity 直接启动独立 ScannerV2CameraForegroundService；禁止由后台 V2 specialUse overlay service 启动 camera FGS。
3. camera service 在系统要求的时限内创建低重要性通知并调用 startForeground(..., FOREGROUND_SERVICE_TYPE_CAMERA)；通知必须说明相机正在使用，并提供显式停止 action。Android 13+ 未授予通知显示权限时仍须创建合法 FGS 通知，不得因此跳过 startForeground。
4. 服务创建 CameraX provider、Preview、ImageAnalysis 和 PreviewView，并绑定单一 session epoch；CameraProvider future 完成后必须检查 epoch 和 service 是否仍处于 STARTING。
5. analyzer 使用单线程 executor 与 STRATEGY_KEEP_ONLY_LATEST；每个 ImageProxy 在拒绝帧、无 media image、处理成功、处理失败、识别 Task 成功/失败和取消等所有路径恰好 close 一次。不得在关闭后才访问 PreviewView 或已销毁的 UI。
6. 停止时先失效 epoch，再 clearAnalyzer、unbind 当前 use cases、关闭已创建的识别客户端、关闭 executor、移除相机窗口并 stopForeground；各步骤独立保护，不能因一步异常跳过后续释放。
7. SecurityException、ForegroundServiceStartNotAllowedException、CameraProvider 获取/绑定失败、权限在运行中被撤销、用户从通知停止、系统销毁服务均进入同一幂等停止路径。

#### 下一次代码提交的验收范围

- 新增独立 camera service、相机窗口根容器/PreviewView、通知停止 action 和必要 Manifest service declaration。
- EntryActivity 只在用户点击开始扫描时启动 camera service；权限申请按钮与 camera-free 预览保持现状。
- 预览成功后才进入 reducer 的 PREVIEWING；启动失败显示稳定错误码并完整释放资源。
- 增加可测试的启动/停止策略与 ROI transform adapter 测试；APK-free CI 必须通过。
- 不在本次阶段混入 OCR/条码业务识别、翻译、历史记录或自动打开链接；先确认预览稳定、坐标一致、停止可靠，再分别接入识别。
- V1 ScanOverlayService、BarcodeScannerActivity、V1 偏好和旧入口保持不变。

本次审查未修改任何 V1 文件或 Manifest/运行时代码；没有请求相机、没有创建 camera FGS、没有打开摄像头、没有采集图像、没有执行 OCR/条码识别，也没有生成 APK。

### Stage 3.6A：独立 CameraX 实时预览接入（代码已提交，待 CI）

新增 `ScannerV2CameraForegroundService.kt`，并注册独立 camera FGS。入口页增加「开始真实相机预览」和「停止真实相机预览」：

- 只有用户在可见的 V2 EntryActivity 点击开始，且 CAMERA 与悬浮窗权限均满足，才启动服务。
- Camera service 立即创建低重要性 ongoing 通知，并提供「停止扫描」action；Android Q+ 显式声明 camera FGS 类型。
- 相机预览与取景框绘制放在同一个悬浮窗口根容器：PreviewView 在底层，取景框交互 View 在上层；预览模式下遮罩只压暗 aperture 以外区域。
- PreviewView 使用 COMPATIBLE implementation mode 与 FILL_CENTER；Preview 和 ImageAnalysis 放入同一个 UseCaseGroup，使用 PreviewView 的实际 ViewPort 绑定。
- ImageAnalysis 使用 KEEP_ONLY_LATEST 和单线程 executor；每一帧均在 finally 中 close，当前阶段只验证帧流，不做识别。
- 使用 session epoch 与 CameraLifecycleCoordinator 拦截过期 provider listener/analyzer callback；停止时按既定顺序释放 analyzer、CameraX use cases 和 executor。
- 服务启动、窗口附着或 CameraX bind 失败走统一停止路径；通知 action 和页面按钮均可停止相机。
- 未添加重复 CameraX SDK；新增 lifecycle-service 2.8.7 以便 Service 作为 CameraX LifecycleOwner。

#### 本阶段明确尚未完成

- 尚未将 aperture 通过 PreviewView.outputTransform / ImageProxyTransformFactory / CoordinateTransform 映射成 ImageProxy ROI；本次暂不裁切图像或做自动对焦。
- 尚未接入条码/OCR识别、结果分类、翻译、历史记录和自动打开链接。
- 还没有真机运行验证；CI 只验证 Kotlin 编译和 JVM 单元测试。
- V1 扫码服务与 V1 入口未修改；本次没有生成 APK。

下一步先修复 CI 反馈并补充服务启动/停止与 ROI transform 的可测适配层，再接入条码识别。


### Stage 3.6B：CameraX ROI 映射与紧凑窗口边界修正（代码已提交，待 CI）

- 新增 `ScannerV2CameraRoiMapper`：使用 `PreviewView.outputTransform`、`ImageProxyTransformFactory` 与 `CoordinateTransform`，将取景框实际 aperture 从 PreviewView 坐标映射到同一 `UseCaseGroup/ViewPort` 的 ImageProxy 原始缓冲区坐标。
- ImageProxy transform 明确保留原始 buffer 方向；最终 ROI 再与 `ImageProxy.cropRect` 求交并夹紧，避免把旋转后的显示坐标误当作原始像素坐标。
- 预览流进入 STREAMING 后缓存 PreviewView transform；取景框尺寸/形状变化时更新 aperture 快照。Analyzer 仅在两者都有效时计算 ROI，并将最新矩形留给后续识别阶段使用；当前仍未执行条码/OCR。
- analyzer 每帧继续在 finally 中 close ImageProxy；若运行期间 CAMERA 或悬浮窗权限失效，则切回主线程走统一失败/停止路径。
- 绑定 CameraX 后观察 CameraState；出现运行时相机错误时终止当前 session，沿用 epoch 防止旧回调影响后续会话。
- 修正窄屏/分屏尺寸边界：取景框最小宽高会按当前显示区域收缩，所有 `coerceIn(min,max)` 区间保证有效，避免小窗口下 min 大于 max 崩溃。

本阶段尚待 APK-free CI 验证。CameraX 的 ROI 映射代码已经接入 analyzer，但目前仅计算并缓存 ROI，不裁剪/解码图像，也不表示已在 Android 16 真机验证。若 CameraX transform 尚未就绪或 ROI 与 cropRect 无交集，该帧不会提交 ROI。V1 未修改；没有生成 APK。

下一步：先完成本阶段 Kotlin 编译和 JVM 测试，再补充可验证的 ROI 边界测试/错误恢复策略；通过后才开始条码/二维码识别。


### Stage 3.6B 补充：ROI 裁切边界测试与布局变化同步（代码已提交，待 CI）

- 将 CameraX transform 得到的浮点 ROI 与 `ImageProxy.cropRect` 的相交、向外取整和边界夹紧抽为纯 Kotlin `ScannerV2Geometry.clipRoiToCrop`。
- 新增 4 项 JVM 测试：部分相交时向外取整、完全在 crop 外时拒绝、空 crop 拒绝、四边越界时全部夹紧。
- 增加持续的 PreviewView layout listener；相机窗口缩放、设备布局变化后刷新 `outputTransform` 与取景孔径快照，不再只依赖首次 CameraX bind 时的布局。
- 服务停止时移除持续 layout listener 并清空 FrameView 引用，避免旧窗口回调在 session 结束后更新 ROI。
- CameraX 真实 transform 本身仍需设备运行验证；当前 JVM 测试验证的是 transform 输出后的裁切边界算法，不模拟 CameraX 硬件映射。

本补充未启用条码/OCR，也没有生成 APK；V1 未修改。


### Stage 3.7：取景框 ROI 条码/二维码识别（已接入，待 CI）

- 新增 ScannerV2YuvRoi：从 ImageProxy 的 YUV_420_888 三个 plane 中，只复制 CameraX transform 映射出的 ROI，按偶数边界对齐并打包成紧凑 NV21；不会把整帧图像交给 ML Kit。
- V2 独立创建 ML Kit BarcodeScanner，支持 QR、Code 128/39/93、Codabar、EAN、ITF、UPC、PDF417、Aztec、Data Matrix；没有新增重复识别依赖。
- 识别输入使用裁切后 ROI 的宽高和原帧 rotationDegrees。复制 ROI 后立即在 analyzer finally 中 close ImageProxy；ML Kit 异步任务只持有独立 NV21 字节，不再引用已关闭的 ImageProxy。
- 使用单个 in-flight 门闩避免 ML Kit 任务堆积；每次识别只在同一内容连续两帧确认后产生稳定命中，空结果/ROI 失效会重置确认窗口。
- CameraLifecycleCoordinator 停止顺序仍先 clearAnalyzer、unbind，再关闭识别客户端和 executor；若 ML Kit Task 仍在执行，则延迟 close 客户端直到 Task complete，避免任务与客户端关闭竞争。
- 新增 JVM 测试覆盖 ROI NV21 像素/色度平面布局、无效小 ROI、连续命中确认、内容变化和超时重置。

当前阶段只把稳定识别成功作为 V2 识别事件提示；结果详情卡片、复制/粘贴、网址/电话/Wi-Fi/验证码分类与 OCR 仍是后续阶段。CameraX 硬件 transform、不同设备 YUV plane stride 和实际扫码性能仍需 Android 设备验证；不能以 JVM 测试代替真机验收。V1 扫码实现未修改，也没有生成 APK。


### Stage 3.8：扫码结果卡片与内容分类（代码已提交，待 CI）

- 新增 `ScannerV2ContentClassifier`，将成功解码的 payload 分类为 Wi-Fi、网址、短信验证码、单个电话号码、多个电话号码或普通文本；优先复用既有 `ScanContent` 的 Wi-Fi/验证码/号码规则，不改变 V1 行为。
- 新增 JVM 测试覆盖 Wi-Fi 优先级、网址规范化、验证码必须带有明确上下文、单个/多个号码和普通文本。
- 稳定识别后在 V2 相机预览窗口显示结果卡片；支持复制文本、复制验证码、复制号码、拨号、打开网址，以及 Wi-Fi 名称/密码分别复制。
- Wi-Fi 密码默认不显示；识别内容不写入日志，也不通过 Toast 暴露。结果卡片显示期间暂停 ROI 分析；用户点击「继续扫描」后隐藏卡片、重置连续帧门闩并恢复识别。
- 关闭服务时清理结果卡片引用；V1 文件和旧扫码入口未修改。
- 本阶段尚待 APK-free CI 验证。JVM 测试不等同于 CameraX 真机测试；尚未验证不同相机设备的识别效果、系统拨号/浏览器跳转和悬浮窗点击行为，也没有生成 APK。

### Stage 3.9A（OCR 稳定结果门）— 源码已提交，等待 APK-free CI

新增纯 Kotlin `ScannerV2OcrResultGate`，先把 OCR 跨帧稳定性规则独立出来，再接入 ML Kit：

- 连续两帧在 1.8 秒窗口内识别到相同文本才输出，避免手持抖动时单帧误识别直接弹卡片。
- 只规范化换行和水平空白，不改写识别字符；空结果会清除待确认候选。
- 文本变化、确认窗口过期后重新计数；同一结果输出后不会重复弹出，直到内容变化或显式 reset。
- 对超过 4,000 字符的异常输出直接拒绝，不静默截断。
- 新增 7 项 JVM 测试，覆盖稳定确认、空白归一、文本变化、超时、空结果重置、超长拒绝和重复抑制。

本子阶段只新增纯 Kotlin gate 与测试，尚未启用 OCR 引擎或改动 V2 相机服务；V1 完全未修改。下一步待 CI 通过后，再接入现有 ML Kit 中文文字识别器，且只提交已裁切的取景框 ROI。


### Stage 3.9B：取景框 ROI 中文 OCR 接入与识别门闩修复（源码已提交，待 APK-free CI）

- 复用项目现有 ML Kit Chinese Text Recognition 客户端；仅在用户切换到「文字 OCR」模式时按需创建，不增加重复依赖。
- 相机工具栏增加「二维码 / 条码」与「文字 OCR」模式切换；模式选择独立保存，默认仍为条码模式。切换模式会清除旧模式的稳定命中状态和结果卡片。
- OCR 与条码共用 CameraX ROI transform、YUV_420_888 → ROI NV21 裁切和单任务 in-flight 门闩；ML Kit 只接收 ROI 的 NV21 字节，不接触整帧或已关闭的 ImageProxy。
- OCR 输出经过 Stage 3.9A 的两帧稳定确认后复用结果分类卡片；识别文字不写入日志，复制动作仍由用户主动触发。
- analyzer 每一帧仍在 finally 中关闭 ImageProxy；旧 session epoch、模式切换和服务停止时的迟到回调均被拦截；识别客户端在正在执行的 Task 完成后才关闭。
- 代码复查发现一个识别门闩所有权边界：若当前帧在尚未取得 in-flight slot 时发生异常，不能释放另一帧/异步任务持有的门闩。现统一通过当前帧的 `releaseRecognitionSlot()` 仅释放自己成功取得的 slot，避免异常路径误清除其他任务的状态。

本阶段尚待 APK-free CI 验证。当前 OCR 使用中文 ML Kit 模型；英文/多语言识别效果、低光/倾斜/小字表现、真实 CameraX ROI 坐标和设备性能仍需后续 Android 设备验收。V1 扫码代码未修改；没有生成 APK，也没有声称完成真机验证。


### Stage 3.9C：OCR 长文本结果卡片与恢复路径完善（源码已提交，待 CI）

- 结果正文放入固定最大高度的纵向滚动容器，长 OCR 内容可完整浏览和选择，不再把预览窗口整个挤满。
- 操作按钮放入横向滚动容器，多个号码/文本等操作较多时不再挤出卡片边界。
- 继续扫描时同时重置条码与 OCR 两套稳定结果门闩，避免 OCR 模式复用旧稳定状态。
- 如果结果窗口恰好在展示时已不可用，清除暂停标记，避免相机分析永久停住。
- 保持识别内容仅在本地结果卡片中呈现，复制必须由用户主动点击；日志不包含 OCR 文本。

### Stage 3.9C 验证与 Stage 3.9D：结果正文自适应高度（代码已提交，待 CI）

- Stage 3.9C 的滚动容器布局参数已修复为通用 `ViewGroup.LayoutParams`；`scanner-v2-compile-tests #47` 已通过 Kotlin 编译、JVM 单元测试和 no-APK 断言。
- 结果正文不再固定占用 168dp：短文本按内容高度显示，长文本最多增长到 168dp，超过后在卡片内部纵向滚动。
- 操作区继续保持横向滚动，防止操作按钮较多时溢出。
- 正文最大高度通过单一常量控制；卡片仍由底部锚定，不改变 V1 扫码逻辑。
- 本阶段只验证编译与 JVM 测试；动态测量、触摸滚动、文本选择和真实相机窗口表现仍需 Android 设备验收。未生成 APK。

### Stage 3.9E：识别失败打断连续帧确认（代码已提交，待 CI）

- 条码与 OCR 的 ML Kit Task 失败时，若当前 session 与识别模式仍匹配，会重置对应稳定结果门，避免把失败帧前后的两次成功结果拼成“连续两帧确认”。
- 迟到的旧模式失败回调不会清理新模式的确认状态；session epoch 失效或服务停止后的失败回调也不会改变门闩。
- OCR 稳定门新增测试：两次相同文本之间显式 reset 后，必须重新获得两次成功输入才输出。
- 失败日志只保留异常诊断信息，不记录识别文本或 payload。
- 仅修改 V2 相机服务、OCR gate 测试和本设计记录；V1 未修改，不生成 APK。


### Stage 3.9E 验证与 Stage 3.9F：失效 ROI 后拦截迟到识别结果（代码已提交，待 CI）

- `scanner-v2-compile-tests #50` 已通过 Kotlin 编译、JVM 单元测试和 no-APK 断言；覆盖 Stage 3.9E 的识别失败重置逻辑。该结果不是 Android 真机验收。
- 进一步检查 analyzer 与 ML Kit 主线程回调的并发后，发现 ROI transform 暂时无效时虽然会 reset 两套稳定结果门，但同一 session 中先前提交的异步 Task 仍可能稍后成功，并把已清空的确认门重新填入旧结果。
- 新增纯 Kotlin `ScannerV2ResultGateEpoch`：每个异步识别任务捕获当前 generation；ROI、模式、session 或失败路径重置门时递增 generation。旧 Task 的成功回调只有 generation 仍匹配时才能写入结果门；旧 Task 的失败回调也不能清理更新一代的状态。
- generation 检查与 gate 的 accept/reset 操作在同一同步边界内执行，避免 analyzer 线程重置与 ML Kit 主线程回调并发读写。
- 新增 JVM 测试覆盖：失效后旧识别结果不再执行、当前 generation 可正常处理、旧失败回调不能重置新一代 gate。
- 本阶段仅处理 V2 异步结果确认状态；不改变 V1，不生成 APK。CI 通过也不代表真实相机 ROI、ML Kit 识别质量或 Android 16 真机行为已验收。


### Stage 4.1：取景框无障碍尺寸与形状操作（代码已提交，待 CI）

- `ScannerV2FrameView` 为 TalkBack 节点增加三个可执行自定义动作：放大取景框、缩小取景框、切换取景框形状；不再要求用户必须完成双指捏合或轻触手势。
- 放大/缩小沿用现有 `onResize` 与边界归一化路径，完成后持久化位置和尺寸；形状切换沿用现有设置持久化回调。
- 无障碍节点在 Android 11（API 30）及以上提供状态描述；较低版本不访问该 API，避免旧系统运行时崩溃。
- 本阶段只补充可访问性动作，不改相机、识别和 V1；待 APK-free CI 验证，尚未进行 TalkBack 真机验收，也没有生成 APK。


### Stage 4.2 — Compact windows, landscape and large-font adaptation

- Floating entry width is recalculated from the active font scale when expanded; the width remains capped by the current display width.
- Entry height grows at larger font scales, and its custom-drawn title/subtitle use scaled density with end ellipsizing so text cannot draw outside the overlay.
- Frame labels and gesture hints use scaled density and end ellipsizing. The scan aperture reserves additional top/bottom space for enlarged labels.
- Configuration changes recalculate expanded-entry dimensions, preserve its right edge where possible, clamp it to the current display bounds, and re-normalize the scan frame.
- Geometry tests cover a narrow split-style window, a short landscape window, and enlarged-font aperture insets.
- System application-overlay windows are display-scoped; these changes validate compact display bounds and rotation behavior, not confinement to an individual split-screen app pane. Real-device split-screen and large-font checks remain required.


### Stage 4.4 — System-bar and display-cutout safe bounds
- Added a shared display-safe-bounds resolver. On Android 11/API 30 and later it reads the active overlay WindowContext's current WindowMetrics and subtracts persistent system-bar and display-cutout insets (ignoring visibility so bounds remain stable while bars transiently hide).
- Floating entry and scan-frame initial placement, drag, resize, persisted-position restoration, and configuration-change clamping now use the safe rectangle instead of the raw full-display width/height.
- On API 26–29, retain the existing display-metrics fallback because WindowMetrics/typed insets are unavailable.
- Added JVM tests for inset-safe clamping and oversized overlays.
- This is automated geometry coverage only; OEM overlay positioning, gesture navigation, cutouts, and split-screen behavior still require target-device validation.

### Stage 4.3 — Camera preview configuration synchronization

- The camera foreground service now handles display/configuration changes while its preview window is attached: it clamps the saved frame size and position to the refreshed display bounds, updates the existing overlay window, and persists the normalized geometry.
- Preview-to-image transform and aperture caches are invalidated during the resize. The PreviewView is requested to lay out again; after layout, the aperture and streaming output transform are refreshed rather than allowing analysis to reuse the previous transform.
- Drag and pinch callbacks now read current display metrics instead of retaining the metrics captured when the camera window was first created.
- Camera preview and floating-entry drag/resize/configuration paths now resolve fresh logical display metrics from the active display context before clamping bounds; they do not reuse the initial WindowContext metrics snapshot.
- The analyzer now reads the aperture and CameraX `OutputTransform` from one immutable volatile snapshot. A layout/configuration change invalidates the whole snapshot first; it is republished only after the PreviewView/frame layout pass, so a frame cannot combine geometry from two different layouts.
- A display/configuration change also clears the latest ROI and advances the result-gate generation. ML Kit callbacks submitted against the previous preview geometry are ignored instead of repopulating the new session's stability gate with a stale result.
- The frame and entry views read scaled density dynamically so an updated font scale is used on subsequent drawing.
- Automatic compilation/unit tests do not replace physical-device rotation, font-scale, and split-screen checks. No APK has been produced in this stage.

### Stage 4.5 — Camera permission and service-shutdown audit

- Audited the V2 camera entry path: the visible EntryActivity checks its resumed/visible state and CAMERA grant immediately before service launch; overlay permission is checked separately before creating the camera foreground service.
- The camera service checks CAMERA and overlay permission again before opening CameraX, and the analyzer rechecks both while frames are arriving. A revoked permission or overlay grant routes the active epoch through the shared failure/stop path.
- CameraState runtime errors, CameraProvider acquisition/bind failures, explicit stop actions, and service destruction converge on the same idempotent cleanup path.
- The lifecycle coordinator invalidates the active session epoch before releasing resources, then clears the analyzer, unbinds CameraX, closes recognition clients (deferring client closure until an in-flight ML Kit task completes), and shuts down the analyzer executor. Cleanup steps are isolated so one exception does not skip later releases.
- Existing JVM lifecycle tests cover stale bind rejection, stop ordering, repeated stop, matching-epoch bind failure, and cleanup continuation after an injected release failure. Launch-policy tests cover invisible-activity and missing-camera-permission denial.
- API 26–29 still use display-metrics fallback and do not yet subtract system-bar/display-cutout insets. This remains a documented compatibility limitation; do not infer API 26–29 cutout-safe positioning from API 30+ WindowMetrics tests.
- Android documentation confirms that WindowMetrics bounds are not inset-adjusted, and that ignoring-visibility insets remain stable while system bars are transiently hidden. WindowContext is the supported context for TYPE_APPLICATION_OVERLAY windows. These API contracts support the current API 30+ approach, but do not prove OEM-specific overlay coordinate behavior.
- No runtime code was changed in this audit. V1 remains untouched. No APK was assembled and no physical-device permission-revocation, OEM overlay, or TalkBack test is claimed.

### Stage 4.6 — API 26–29 legacy visible-display bounds investigation

- Investigated the pre-Android 11 fallback. API 26–29 do not expose `WindowManager.currentWindowMetrics` or the API 30 typed `WindowInsets.Type.systemBars()/displayCutout()` path used by Stage 4.4.
- The platform `View.getWindowVisibleDisplayFrame(Rect)` API (available since API 3) is a stronger candidate than hard-coded status/navigation-bar dimensions: its contract describes the overall visible display area for the attached window and says it accounts for screen decorations whether the window is placed inside them or underneath them. It also explicitly returns raw display size when the View is not attached, so it must only be sampled after the overlay root is attached.
- This API returns a `Rect`, not an Insets object. Do not treat `rootWindowInsets.systemWindowInsetTop` or `DisplayCutout.safeInsetTop` as absolute screen coordinates, and do not add/subtract them from `LayoutParams.x/y` without an independently verified coordinate transform. API 28 exposes `WindowInsets.getDisplayCutout()`, but the platform documentation notes that the cutout may already have been consumed during dispatch under the default/never cutout mode; therefore it is not a guaranteed universal fallback.
- Proposed implementation direction: on API 26–29, attach the overlay root first, sample `getWindowVisibleDisplayFrame`, validate the returned rectangle against the active display dimensions and the root's screen location, then use the validated rectangle as display-space bounds for clamping. Re-sample after configuration/layout changes. If the result is empty, implausible, or cannot be shown to share the coordinate origin used by overlay `LayoutParams.x/y`, retain the conservative metrics fallback rather than applying guessed insets.
- Before enabling that path in runtime code, add a small pure geometry adapter and tests for non-zero display-frame origins, invalid/empty frames, and oversized overlays; then verify the coordinate relationship on API 26–29 devices/emulators with status/navigation bars, gesture navigation, rotation, and API 28+ cutouts. OEM overlay behavior still needs physical-device validation.
- No runtime code changed in this investigation. API 26–29 are still on the documented DisplayMetrics fallback until the coordinate contract is validated. V1 remains untouched; no APK was assembled.

### Stage 4.8 — Periodic camera-session access monitoring

- Added a main-looper access monitor to the V2 camera foreground service. While a camera session is active, it rechecks CAMERA runtime permission and overlay permission every 1,000 ms; loss of either permission routes the matching session epoch through the shared stop/cleanup path.
- The monitor is bound to the active session epoch, removes its pending callback before cleanup, and does not reschedule after a stale epoch or stop transition. The analyzer retains its per-frame permission checks as an additional fast path when frames are arriving.
- Added a pure Kotlin access policy and JVM coverage for all four combinations of camera/overlay permission state.
- APK-free workflow #82 (run ID 46665477248, commit 779fb9fc1976630ec2dba080c7b5d69b7342f9f4) passed Kotlin compilation, JVM unit tests, and the no-APK assertion. Earlier superseded runs #79–#81 were cancelled; #82 is the authoritative successful run.
- This reduces permission-revocation detection delay when camera frames stop arriving; it does not guarantee immediate cleanup after Android kills the process. The service remains START_NOT_STICKY and does not automatically resume scanning after process/service reclamation.
- No APK was assembled and no physical-device permission-revocation test is claimed.

### Stage 4.9 — Camera lifecycle and recovery boundary review

- Reviewed the periodic access monitor, session epoch checks, lifecycle coordinator, analyzer ownership, CameraX binding, and shutdown ordering. The monitor runs on the main looper; stop removes its callback before coordinator cleanup. The coordinator invalidates the session epoch before releasing resources, then clears frame analysis, unbinds CameraX, closes recognition clients, and shuts down the analyzer executor. Each cleanup step is isolated so a failure does not skip later releases.
- CameraX Preview and ImageAnalysis are placed in the same UseCaseGroup with the PreviewView ViewPort, keeping preview and analysis crop geometry aligned. CameraState errors and provider/bind failures route to the current session's failure/stop path; stale callbacks are rejected by the session epoch.
- The camera selector is currently fixed to CameraSelector.DEFAULT_BACK_CAMERA. There is no user-facing front/rear camera switch. This is an explicit remaining capability gap, not a lifecycle defect; do not add a switch implicitly as part of the audit.
- The access monitor, CameraX lifecycle and resource-release paths have automated source/JVM coverage where applicable, but this review is not a stress test of OEM camera drivers, permission revocation on a physical device, process death, or camera contention with other apps.
- This stage was a source review and documentation update only; no runtime code changed, no APK was assembled, and V1 remains untouched.

### Stage 4.10 — CameraX bind exception recovery

- Expanded the local CameraX bind failure boundary from `RuntimeException` to `Exception`. Camera contention and provider/device unavailability must enter the matching session's shared failure/cleanup path even when the thrown exception is not a runtime subtype.
- APK-free workflow #83 (run ID 46666767235, commit 2fb72efc42f50f19b06c9c97b76f89e9c16fdc22) passed Kotlin compilation, JVM unit tests, and the no-APK assertion.

### Stage 4.11 — PreviewView ViewPort readiness

- The initial PreviewView layout callback no longer removes itself when `viewPort` is temporarily null. It remains available for a later layout pass and only proceeds to bind CameraX after a valid ViewPort is available.
- If the current activation cannot transition to the coordinator's BOUND phase, the service now stops the camera session and itself instead of retaining an idle foreground service/access monitor.
- APK-free workflow #84 (run ID 46667555962, commit cef8cf2f662462197b65ab1643351d3fdccd14a0) passed Kotlin compilation, JVM unit tests, and the no-APK assertion.

### Stage 4.12 — Restart after completed cleanup

- Fixed a same-Service-instance restart deadlock: `stopping` is reset only after coordinator cleanup, overlay/resource teardown, and foreground-notification removal have completed.
- During cleanup the flag remains set and the session epoch is invalidated as before; after cleanup the service can accept a newer ACTION_START and begin a fresh epoch.
- Existing lifecycle coverage verifies that a late bind from the previous epoch cannot bind the newly started session.
- APK-free workflow #85 (run ID 46668348644, commit 09df91e8bfcf40ac50b53acba5282151291b3a7c) passed Kotlin compilation, JVM unit tests, and the no-APK assertion.

### Stage 4.13 — Per-session LiveData observer cleanup

- Preview stream-state and CameraX camera-state observers are now retained as per-activation references, epoch-guarded, and explicitly removed when that activation stops.
- This prevents observers registered by a previous scan activation from remaining attached to the Service lifecycle and reacting during a later activation.
- APK-free workflow #86 (run ID 46669952391, commit 4fcb22aa4a90aa4298d3a82e8875c26a4f5f063e) passed Kotlin compilation, JVM unit tests, and the no-APK assertion.

### Stage 4.14 — Session-isolated deferred ML Kit client cleanup

- Replaced the shared deferred-close boolean with a queue of detached recognizer-client pairs. Every stopped activation contributes only its own detached BarcodeScanner/TextRecognizer instances when an ML Kit task is still in flight.
- Task completion drains and closes the queued old instances; it never looks up the live recognizer fields, which may already belong to a restarted session. Barcode and text client closure remain independently guarded so one close failure cannot block the other.
- Added the pure Kotlin `ScannerV2DeferredCleanupQueue` helper and JVM tests covering drain/clear behavior, multiple stopped sessions, and a subsequent batch after draining.
- APK-free workflow #91 (run ID 46670871531, commit 525bf704e8f8e0afea41b626fe9070c9f2a05121) passed Kotlin compilation, JVM unit tests, and the no-APK assertion. Superseded runs #87–#90 were cancelled; #91 is the authoritative successful run.
- This remains automated lifecycle coverage; rapid stop/restart behavior, CameraX device contention, and ML Kit task completion under real device load still require physical-device validation. No APK was assembled and V1 remains untouched.


### Stage 4.15 — Pending PreviewView bind-listener teardown

- The PreviewView layout listener used to wait for a non-null ViewPort is now retained as a per-session reference. If the session becomes stale/stopping, or a valid ViewPort is obtained, the listener removes itself and clears the field only when the field still points to that exact listener instance.
- Session teardown explicitly removes any still-pending bind listener from the old PreviewView before dropping the view references. This prevents a never-laid-out old PreviewView from retaining the listener closure and its Preview/ImageAnalysis/provider references after stop or rapid restart.
- APK-free workflow #92 (run ID 46672070070, commit d5bbc5794f86e3eca6648404cb373a5d371cfa98) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- This is compile/JVM validation only. No CameraX OEM-device behavior or physical-device stop/restart test is claimed; no APK was assembled and V1 remains untouched.

### Stage 4.16 — ROI-only YUV plane access

- Removed the intermediate full-plane ByteArray copies from the camera analyzer path. ScannerV2YuvRoi.plane() now creates a sliced ByteBuffer view and the ROI converter reads only the required Y/U/V sample positions while producing the owned, tightly packed NV21 ROI buffer.
- The slice preserves the source buffer's current position/limit semantics without mutating the CameraX-provided buffer state. Pixel-stride and row-stride indexing remain validated against the sliced buffer limit; malformed/short planes still reject the frame rather than reading outside the available bytes.
- Added JVM coverage for a non-zero source buffer position and bounded limit, checking the converted ROI bytes and confirming the original buffer position/limit are unchanged. Existing interleaved chroma pixel-stride and odd-edge ROI tests remain in place.
- APK-free workflow #96 (run ID 46673667137, commit eebe34145ce2c11e94995b65373beb36509dd8ac) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion. Runs #94 and #95 were superseded/cancelled; #96 is authoritative.
- This reduces per-frame temporary allocation for full camera planes, but does not establish a measured FPS or memory improvement on a physical device. Camera throughput, device-specific YUV plane layouts, and thermal behavior still require target-device testing. No APK was assembled and V1 remains untouched.
### Stage 4.17 — Scan payload handling and URL action boundary

- Reviewed the barcode/OCR success paths and result-card actions. Decoded payloads are not written to logs; Wi-Fi passwords remain hidden in the result body and can only be copied through an explicit action. URL opening, phone dialing, and all copy actions are explicit user actions; recognition itself does not launch external activities or populate the clipboard.
- Hardened URL classification: only HTTP/HTTPS URLs are eligible for the open action; credential-bearing URLs, invalid ports, and malformed host labels are rejected as ordinary text. Host validation checks label boundaries/length and accepts valid subdomains and bracketed IPv6 literals.
- Added classifier tests for unsafe schemes, embedded credentials, invalid ports, malformed host labels, and valid subdomains/ports. No OCR content is persisted or transmitted by this classification layer.
- This review does not establish that arbitrary OCR text is inherently non-sensitive; OCR text remains visible in the result card and selectable/copyable only through user interaction. No automatic redaction is applied to general text.
- URL opening remains delegated to Android's ACTION_VIEW after an explicit tap. This is not a sandboxed web preview; the user should only open links they trust.

### Stage 4.18 — Result-card sizing in compact preview windows

- The OCR result body previously used a fixed 168dp maximum height regardless of the camera preview window height. In a compact or split-screen layout, the body plus title/actions/padding could exceed the preview window and clip the action row.
- Added the pure Kotlin ScannerV2ResultCardSizing helper. The body scroll viewport now uses the current preview container height, keeps the configured 168dp cap on larger windows, and reserves space for the card title/actions/padding. A 24dp minimum body viewport is retained for very compact windows; the body itself remains vertically scrollable.
- Added JVM tests for large previews, compact previews, very small previews, density scaling, and a not-yet-measured container fallback.
- The sizing logic is compile/JVM-testable; actual split-screen, rotation, OEM overlay sizing, and TalkBack layout still require device validation. No APK was assembled and V1 remains untouched.

### Stage 4.19 — Result-card accessibility and large-font action layout

- The result card is now a focusable accessibility container with a polite live region and announces a generic completion message when shown. The announcement deliberately does not include OCR/QR payload text, avoiding an unsolicited spoken disclosure of a password, verification code, URL, or phone number.
- Result action buttons now use wrap-content height with a 42dp minimum and vertical padding. The horizontal action viewport grows with scaled text metrics instead of remaining fixed at 48dp; body-height reservation accounts for the resulting action-row height.
- Added JVM coverage for action-row growth and reserved chrome under larger font scale. Existing result body sizing tests continue to cover compact/large preview bounds.
- TextViews and Buttons continue to use SP text sizes, allowing Android font scaling. Physical TalkBack focus order, speech behavior, font scale 1.5x/2x, rotation, and split-screen must still be checked on supported devices. No APK was assembled and V1 remains untouched.

### Stage 4.20 — Result-card touch routing and final large-font action sizing

- Reviewed the overlay view hierarchy and touch ownership. The full-window frame view remains beneath the result card; the result card is added as the topmost child, so its buttons and horizontal action scroller receive touches instead of the frame's drag/pinch/tap gesture handler while the card is visible. The frame gesture handler does not intercept the result card's child events.
- Found and corrected one remaining fixed-height exception: the Continue scanning button was still assigned a fixed 42dp layout height even after its text/padding had become scalable. It now uses wrap-content height with its 42dp minimum, matching the other result actions.
- The overlay window remains NOT_FOCUSABLE by design so it does not steal normal input focus from the foreground app. The result card uses accessibility live-region announcement and focusable semantics, but physical TalkBack traversal/activation on TYPE_APPLICATION_OVERLAY must be verified on target Android/OEM builds; this code review does not claim device-level accessibility certification.
- No APK was assembled and V1 remains untouched.

### Stage 4.21 — Configuration-change remeasure and attached accessibility announcement

- Audited the result-card lifecycle across display rotation/window-size changes. The card remains a child of the preview overlay root and is bottom-anchored; its custom ScrollView computes its body cap from the root's current height during measure. Explicitly request layout for both root and existing result card after the preview window bounds are updated, so the card is remeasured against the new height rather than retaining the previous orientation's measured dimensions.
- Moved the generic accessibility announcement to a posted callback after the card has attached to the overlay window, and guard it by result-card identity plus `isAttachedToWindow`. This prevents a queued announcement from an old/replaced card after mode switch or teardown. The announcement never includes recognized payload text.
- Removed the simultaneous live-region announcement to avoid duplicate speech. The overlay window intentionally remains non-focusable to preserve the foreground app's text input; real TalkBack traversal and speech behavior still require device verification.
- No APK was assembled and V1 remains untouched.
### Stage 4.22 — Atomic stable-result presentation across scan resets

- Audited the race between ML Kit success callbacks and user-driven Continue scanning / recognition-mode changes, as well as ROI-triggered gate resets. Previously, a callback could pass the generation check and return a stable payload, then a concurrent reset could occur before the callback set `showingResult` and attached the result card.
- Barcode and OCR success handlers now perform stable-gate acceptance, the `showingResult` transition, and result-card presentation inside the same synchronized result-gate epoch action. A reset therefore serializes either before the callback (making the old generation stale) or after its presentation; it cannot slip between acceptance and presentation.
- Added a JVM concurrency regression test proving generation invalidation waits for an in-progress current-generation presentation action and that the old generation is rejected afterward.
- APK-free workflow #111 (run ID 46679398596, code/test commit 0546116ca6a94cd52675a077834c05513720c416) was still running when this documentation entry was added. Its final compile/test and no-APK result must be checked before treating Stage 4.22 as CI-verified.
- This is automated compile/JVM concurrency coverage only. Continue-scan timing, CameraX/ML Kit behavior under real camera load, and UI interaction on the target device still require physical-device validation. No APK was assembled and V1 remains untouched.
### Stage 4.23 — Retry recognition when the result card cannot attach

- Reviewed the full result-card transition and asynchronous task completion paths. Found an edge case: the OCR/barcode stability gate marks a payload as emitted before the result card is attached. If the preview overlay root is no longer available (or card attachment throws during a window transition), the UI could remain without a result card while the gate suppresses the same unchanged content on subsequent frames.
- Added a single `presentStableResult` path for OCR and barcode. The result is now considered visible only after card creation/attachment succeeds. If the overlay root is unavailable or attachment fails, the error is logged without payload data and both stability gates are reset so the same content can be recognized again on a later frame.
- Added JVM coverage that resets an emitted OCR candidate after a simulated presentation failure and confirms the same text can pass the two-frame stability gate again.
- APK-free workflows #112/#113 are validating the runtime and test commits; the final authoritative run must be checked before calling this stage CI-verified.
- This is automated compile/JVM coverage only. Overlay teardown timing and recognition recovery under actual CameraX/ML Kit load still require physical-device testing. No APK was assembled and V1 remains untouched.

### Stage 4.24 — Prevent stale analyzer frames from recreating OCR clients

- Reviewed rapid stop/restart and deferred ML Kit client cleanup. Found that an analyzer frame could acquire the recognition slot, then continue into OCR client acquisition after its session had already been invalidated and the previous session's resources detached.
- OCR client acquisition now checks the captured session epoch and stopping state while holding the same resource lock used by teardown. A stale frame releases its recognition slot and exits instead of creating a recognizer after cleanup.
- APK-free workflow #114 (run ID 46681745787, code SHA 43d38f076b2047f944127f7b6d2acb17e0343bd7) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- This does not constitute real-device CameraX/ML Kit stress validation. No APK was assembled and V1 remains untouched.

### Stage 4.25 — Serialize recognition-slot acquisition with completion

- A further concurrency review found that analyzer threads acquired the global recognition slot with an atomic compare-and-set outside the resource lock, while ML Kit completion released the slot under that lock. An old task's completion could therefore race a new session's acquisition and clear the new task's occupied state.
- Recognition-slot acquisition now uses the same resource lock as completion and deferred recognizer cleanup, and also checks the session epoch/stopping state within that critical section. This makes acquisition, release, and detached-client draining mutually ordered.
- APK-free workflow #115 (run ID 46682387045, code SHA d605b89aa926ab1f8892a0be8feb4736958e2382) is the authoritative compile/test validation for this change; verify its final result before marking this stage CI-verified.
- No APK was assembled and V1 remains untouched.


### Stage 4.25 — Serialize recognition-slot acquisition with completion

- A further concurrency review found that analyzer threads acquired the global recognition slot with an atomic compare-and-set outside the resource lock, while ML Kit completion released the slot under that lock. An old task's completion could therefore race a new session's acquisition and clear the new task's occupied state.
- Recognition-slot acquisition now uses the same resource lock as completion and deferred recognizer cleanup, and also checks the session epoch/stopping state within that critical section. This makes acquisition, release, and detached-client draining mutually ordered.
- APK-free workflow #115 (run ID 46682387045, code SHA d605b89aa926ab1f8892a0be8feb4736958e2382) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- No APK was assembled and V1 remains untouched.

### Stage 4.26 — Cover stale bind failures and stop/restart serialization

- Added JVM race regression coverage proving that a bind failure callback from an ended activation cannot stop the next activation.
- Added a controlled cleanup interleaving test: while the previous activation is in STOPPING and resource release is blocked, a new activation must be rejected; after cleanup completes, a new activation can begin normally.
- These tests exercise the lifecycle coordinator's epoch matching and the rule that the phase remains STOPPING until all ordered cleanup steps finish.
- APK-free workflow #117 (run ID 46683251227, code SHA 3febc035ca379a8cd8b0ff7fdf0c30340b78bbc3) is validating the new tests; verify its final result before treating Stage 4.26 as CI-verified.
- These are JVM lifecycle tests, not physical-device CameraX stress tests. No APK was assembled and V1 remains untouched.


### Stage 4.27 — Do not let a stale bind callback stop a newer session

- Reviewed the CameraX provider-future and PreviewView layout-bind completion paths against rapid stop/restart.
- Found that the fallback branch after `onCameraBound(epoch)` returned false called the service-wide `stopCameraSession()` and `stopSelf()` unconditionally. A stale callback must not have authority to stop whatever activation currently occupies the service.
- The branch now checks that its captured epoch is still current and routes only that activation through `failSession(epoch)`. A stale callback becomes a no-op; current-session failure still follows the normal cleanup path.
- APK-free workflow #118 (run ID 46683935525, code SHA a70996f450a88cd352fd2e5c9be7b637b625c0d7) is validating this runtime change. Check its final compile/test and no-APK result before marking Stage 4.27 CI-verified.
- This closes a stale-callback authority gap in code review; it does not replace device stress testing of CameraX permission revocation and rapid restarts. No APK was assembled and V1 remains untouched.


### Stage 4.27 — Do not let a stale bind callback stop a newer session

- Reviewed the CameraX provider-future and PreviewView layout-bind completion paths against rapid stop/restart.
- Found that the fallback branch after `onCameraBound(epoch)` returned false called the service-wide `stopCameraSession()` and `stopSelf()` unconditionally. A stale callback must not have authority to stop whatever activation currently occupies the service.
- The branch now checks that its captured epoch is still current and routes only that activation through `failSession(epoch)`. A stale callback becomes a no-op; current-session failure still follows the normal cleanup path.
- The first validation run #118 was superseded by the next lifecycle fix; the final validation for the combined runtime head is tracked by #119.
- No APK was assembled and V1 remains untouched.

### Stage 4.28 — Serialize ML Kit task submission with recognizer teardown

- Reviewed the interval between reading a live ML Kit recognizer field and submitting `process(input)`. A stop could detach and close the recognizer after the field was read but before task submission, even though recognition-slot ownership was already acquired.
- Barcode and OCR paths now check session epoch, stopping state, and active mode while holding `scannerCloseLock`, and submit `process(input)` before releasing that same lock. Teardown can therefore only detach/close the recognizer after task submission has returned; in-flight task cleanup continues through the existing deferred-client queue.
- OCR client creation is included in the same critical section, so a stale analyzer frame cannot create a client or submit work after teardown has begun.
- APK-free workflow #119 (run ID 46684106818, code SHA c2ecff3690d6f18203b9877929a406d1e7d2b48c) is validating the combined runtime changes. Check its final Kotlin compile/JVM test and no-APK steps before marking Stage 4.28 CI-verified.
- This is concurrency hardening based on code review and JVM validation; CameraX/ML Kit behavior under real device stress still requires device testing. No APK was assembled and V1 remains untouched.


### Stage 4.29 — Clear resource references before best-effort release

- Audited exception paths in the lifecycle coordinator's independent cleanup steps.
- The service previously nulled its `ImageAnalysis` and analyzer-executor fields only after calling `clearAnalyzer()` / `shutdownNow()`. If either release call threw, the coordinator would continue to later cleanup steps, but the service could retain a stale reference.
- Cleanup now detaches each field first, then performs the potentially failing release call. This preserves the coordinator's continue-on-error behavior without retaining the released resource in the live service fields.
- The latest combined code head is being validated by the scanner-v2 compile/test workflow; verify the run matching the final code SHA before marking this stage CI-verified.
- No APK was assembled and V1 remains untouched.


### Stage 4.30 — Isolate service teardown failures

- Reviewed the camera service stop path used by explicit stop, permission loss, CameraX startup/bind failure, and service destruction.
- Previously, observer removal, overlay removal, layout-listener removal, or foreground-notification removal could throw before later cleanup ran. The service could also remain marked as stopping, preventing a later activation in the same service instance.
- Teardown now detaches observer/view/listener references before attempting their platform release operations. Each operation is independently guarded and logged without scan payload data; the final state reset is protected by `finally`.
- The lifecycle coordinator still invalidates the session epoch before releasing analyzer, CameraX use cases, ML Kit clients, and executor. Individual resource cleanup remains best-effort and ordered.
- APK-free workflow #121 (run ID 46685465299, code SHA 38992604987d8d6a8ac10d60af8fe45c6ebfb224) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- This is automated compile/JVM validation and static lifecycle review only. Permission revocation, process death, overlay removal, and same-process restart still require physical-device testing. No APK was assembled and V1 remains untouched.


### Stage 4.31 — Release display-specific window references during camera teardown

- Reviewed the overlay teardown path after the camera session has stopped.
- The service now detaches its WindowManager and display-specific preview Context references together with the preview root before attempting removeView(). The removal uses the detached manager reference, while the live service no longer retains an old display window environment after teardown.
- APK-free workflow #123 (run ID 46686504367, code SHA d230cb1f2968c783987811a46e2750ebec0290ac) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- This verifies compile/JVM behavior, not OEM overlay teardown or rotation behavior on a physical device. No APK was assembled and V1 remains untouched.

### Stage 4.32 — Audit startup rollback, permission monitoring, and process reclamation

- Rechecked foreground promotion, lifecycle coordinator begin, access-monitor startup, overlay attachment, ML Kit client creation, analyzer/executor setup, CameraX provider acquisition, and PreviewView layout/bind callbacks.
- Synchronous initialization failures route through the current session's failure path; provider/bind callbacks check their captured session epoch, so a stale callback cannot tear down a newer activation. The one-second access monitor checks both CAMERA and overlay permissions and stops the matching session when either is revoked.
- onDestroy() invokes the same best-effort stop path. Android may reclaim the process without delivering onDestroy(); app-level cleanup cannot be guaranteed in that case, and the OS is responsible for reclaiming process-owned resources. No claim of an application cleanup callback on process death is made.
- No extra onTaskRemoved() stop hook was added: the camera preview is hosted by a foreground service and should not be implicitly coupled to the entry Activity/task lifetime. Process death and OEM-specific service behavior still require device validation.
- This stage is a source/lifecycle audit only; no runtime code changed and no new CI run was triggered. No APK was assembled and V1 remains untouched.


### Stage 4.33 — Guard the camera-free preview launch and cover its Activity in CI

- Reviewed the V2 entry Activity's camera-free floating-preview launch separately from the camera foreground-service launch.
- The camera-free preview now refuses to start unless the entry Activity is resumed and not finishing. Service-start SecurityException and IllegalStateException are caught and reported to the user rather than escaping the click/result callback.
- Found that the scanner-v2 compile/test workflow path filter covered the V2 package but not the V2 entry Activity, so edits to that Activity could bypass the dedicated CI. Added the exact entry Activity path to the workflow trigger.
- APK-free workflow #124 (run ID 46687484164, code SHA 73700154c0b7be30404ff79a6fc1f00e162d6f12) is validating the Activity and workflow-trigger changes. Verify its final Kotlin compile/JVM test and no-APK steps before marking this stage CI-verified.
- No APK was assembled and V1 remains untouched.


### Stage 4.34 — Roll back partial camera-free overlay initialization

- Audited the camera-free preview service independently from the CameraX service. Display-context creation, WindowManager acquisition, safe-bounds/layout initialization, and overlay attachment can fail after the foreground notification has already been promoted.
- Wrapped display/window initialization in a rollback path. On failure it detaches and independently attempts to remove any attached frame/entry windows, removes the foreground notification, logs the failure without scan content, and stops the service.
- Normal service destruction now uses the same best-effort view/notification cleanup, so a failed frame removal does not prevent entry-window removal or foreground-notification removal.
- This is automated source/compile validation only; OEM overlay failure injection still requires device testing. No APK was assembled and V1 remains untouched.

### Stage 4.35 — Keep camera-free and CameraX preview modes mutually exclusive

- The camera-free prototype and CameraX service each own their own floating entry/frame windows. Starting one mode from the V2 entry Activity now requests the other service to stop first, preventing both sets of windows from intentionally stacking.
- The camera-free service also has guarded startup rollback and explicit foreground-notification removal. The CameraX service retains its separate permission checks and ordered CameraX/ML Kit cleanup.
- APK-free workflow #127 (run ID 46688489623, code SHA 58676406c1cac0d23f1359164615e89c7e438c51) passed Android Kotlin compilation, JVM unit tests, and the no-APK assertion.
- Service stop/start ordering, overlay handoff, and notification behavior still require physical-device testing. No APK was assembled and V1 remains untouched.

### Stage 4.36 — Monitor overlay permission in camera-free preview mode

- Compared the camera-free preview service with the CameraX service's one-second access monitor. The CameraX service already stops when overlay permission is revoked, but the camera-free service previously checked permission only during startup.
- Added a main-thread one-second monitor after the entry overlay is successfully attached. It stops the service if Settings.canDrawOverlays() becomes false or if the entry window is no longer attached, allowing the common best-effort teardown path to remove any remaining frame/entry windows and the foreground notification.
- The monitor callback is removed before teardown begins, preventing a queued callback from outliving the service's cleanup.
- The two foreground services use distinct notification IDs and channel IDs, so their ongoing notifications do not overwrite one another.
- APK-free workflow #128 (run ID 46689262740, code SHA 3c0bbcb93506c923518d7f0500d6aadd5308825c) is validating the permission-monitor change. Check its final Kotlin compile/JVM test and no-APK steps before marking this stage CI-verified.
- Permission revocation and overlay removal still require physical-device/OEM validation. No APK was assembled and V1 remains untouched.


### Stage 4.37 — Roll back partially attached camera-free overlay views

- Reviewed the camera-free entry and scan-frame attachment paths. Both paths call addView() and then start an entrance animation inside the same failure boundary; if attachment succeeded but animation startup threw, the old catch path cleared the stored View reference without removing the attached window.
- Both failure paths now attempt removeView() while the local View reference is still available, then clear the service field. Removal failures are isolated and logged so the normal service teardown can continue.
- Runtime code commit: 381bab8f8547be7e8123371c8b24b4841ce1ac65. APK-free workflow validation is pending; no APK was assembled and V1 remains untouched.
- Failure injection and OEM WindowManager behavior still require physical-device validation.


### Stage 4.38 — Audit rapid preview-mode handoff and foreground-service declarations

- Re-read both V2 service command paths and the entry Activity's mode-switch actions. The CameraX service rejects duplicate starts while a session is active or teardown is in progress; explicit stop invalidates the lifecycle epoch before CameraX/ML Kit resources are released, then removes its preview window and foreground notification. Its start/stop commands are serialized on the service main thread.
- The camera-free service uses START_NOT_STICKY, handles explicit stop through stopSelf(startId), and centralizes access-monitor, frame/entry window, and foreground-notification release in onDestroy(). Its permission monitor stops the service when overlay permission is revoked or the entry window detaches.
- Confirmed manifest declarations: CAMERA service uses foregroundServiceType="camera" and FOREGROUND_SERVICE_CAMERA; camera-free preview uses foregroundServiceType="specialUse", the matching special-use subtype property, and FOREGROUND_SERVICE_SPECIAL_USE. Both services have distinct notification/channel IDs.
- The Activity requests the other service to stop before starting the selected mode. Because stopService() is a stop request rather than an application-level teardown-completion callback, strict zero-overlap handoff under OEM scheduling is not claimed from source inspection alone. Verify rapid repeated mode switching and notification/window handoff on physical devices; no additional runtime change was made in this audit.
- This is a source/manifest audit only; no APK was assembled and V1 remains untouched.


### Stage 4.39 — Audit CameraX/ML Kit startup rollback and cleanup fault isolation

- Reviewed the full CameraX activation path from foreground promotion through lifecycle epoch creation, preview-window attachment, barcode recognizer creation, analyzer/executor setup, provider acquisition, PreviewView layout, and CameraX bind. Failures after epoch creation route through failSession(epoch); the matching session is invalidated and the coordinator runs the ordered cleanup path. Provider/layout callbacks check the captured epoch before mutating or stopping service state.
- Preview-window attachment assigns the root reference before WindowManager.addView()/entrance animation. If either operation fails after attachment, the common stop path still has the root reference and attempts removeView().
- Reviewed OCR lazy initialization and ML Kit task completion against teardown: recognizer acquisition/submission is serialized with detach/close through scannerCloseLock; detached clients with in-flight tasks are deferred; completion drains only the detached cleanup queue. Stale generations cannot publish results into a newer ROI/session.
- Lifecycle coordinator tests already cover ordered cleanup, exactly-once stop, stale bind rejection, matching bind failure, and continuing later cleanup steps when an earlier release operation throws. Camera lifecycle race tests cover rejecting a new activation while prior cleanup is blocked.
- No new runtime change was justified by this source audit. Remaining platform-specific risks are actual CameraX hardware contention, ML Kit device behavior, and WindowManager/OEM exception timing; these require device testing. No APK was assembled; V1 remains untouched.


### Stage 4.40 — Make result-card dismissal resilient to Window/View teardown

- Found three result-card detach paths (recognition-mode switch, replacement by a new result, and Continue scanning) that called FrameLayout.removeView() before clearing service state. If Window/View teardown caused removal to throw, Continue scanning could leave showingResult=true and keep analysis paused; a mode switch could leave stale result state.
- Added one clearResultCard(resetGates) path. It detaches resultCard and clears showingResult before attempting hierarchy removal, isolates removeView failure with runCatching, and resets result gates when the caller requests a fresh scan. All three paths now use it.
- Runtime commit: 64b8008a8470bca9b2e5e30e043297d03b0cfcea. APK-free CI validation pending. No APK was assembled; V1 unchanged.
- UI/window teardown failure injection and repeated Continue/mode-switch behavior still require Android device validation.


### Stage 4.41 — Roll back partially attached result cards

- Follow-up review of result-card presentation found that FrameLayout.addView(card) could theoretically throw during concurrent WindowManager teardown after the child had been partially attached. The presentation wrapper would reset the stable-result gate, but an attached child without a service reference could remain in the parent until the entire preview window was removed.
- Wrapped the card attachment with rollback: if addView throws, check whether the card acquired the expected parent and attempt removeView before rethrowing. Rollback failure is isolated and logged without including decoded content; the existing presentation failure path resets the gate so a later frame can retry.
- Runtime commit: 51de6d2ef26b150b8ed545f2b67a4a398908f458. APK-free CI validation pending. No APK assembled; V1 unchanged.


### Stage 4.42 — Cancel pending result announcements during teardown

- Reviewed the CameraX service stop path and the result-card accessibility announcement posted after attachment. The callback already checked card identity and attachment state, but removing the card did not explicitly cancel a queued `View.post()` callback; a detached card could therefore retain a pending announcement runnable until its queue was processed.
- Added an owned `resultAnnouncement` reference. `clearResultCard()` now detaches that reference first, explicitly removes the pending callback from the card, and then attempts hierarchy removal with independent failure isolation. The callback clears its own reference after execution and still checks both current-card identity and attachment before announcing.
- Camera session teardown now calls `clearResultCard(resetGates = false)` while the preview root is still available, before invalidating/removing the root window. This releases the child and cancels the announcement at the earliest controlled teardown point; later cleanup remains best-effort.
- Runtime commit: 227407fc1d9f9c2ccadfed0de9a12f30b9af2221. The dedicated APK-free compile/JVM-test workflow should validate this runtime change. No APK was assembled; V1 remains untouched.
- Android TalkBack behavior, WindowManager teardown timing, and callback cancellation under OEM-specific view queues still require physical-device validation.


### Stage 4.43 — Isolate unexpected analyzer frame exceptions

- Audited the per-frame ImageAnalysis callback from ROI mapping through YUV-to-NV21 conversion, ML Kit task submission, listener registration, and ImageProxy release.
- Confirmed ImageProxy.close() remains in the callback's finally block, so all ordinary early returns and caught frame-processing failures release the camera frame; ML Kit receives an owned NV21 ROI copy rather than retaining the ImageProxy.
- The frame callback previously caught only RuntimeException. Broadened this boundary to Exception so an unexpected checked/platform exception during frame processing is logged and contained rather than escaping the single-thread analyzer executor. Recognition-slot release remains guarded by the per-frame ownership flag, and ImageProxy.close() still runs in finally.
- Runtime commit: 56af9c20d2ce9389a2cb43b3222acbc468cb9686. APK-free Kotlin/JVM CI validation pending. No APK was assembled; V1 remains untouched.
- CameraX ImageProxy close behavior and ML Kit task/listener exception behavior still need device-level validation; this change does not claim physical-device testing.


### Stage 4.44 — Guard deferred PreviewView geometry publication

- Reviewed the CameraProvider future listener and PreviewView bind/transform layout callbacks against stop/restart. The bind listener is explicitly detached during teardown, provider callbacks check their captured session epoch, and the main-thread callback path is serialized with service stop.
- Found one deferred transform-layout runnable that checked the session before posting but did not re-check when the runnable later executed. A queued callback from an old PreviewView could therefore publish geometry after its activation had stopped (and, in a narrow stop/restart window, read fields belonging to a replacement view).
- The posted runnable now re-checks the captured session epoch, stopping state, and PreviewView identity immediately before publishing. This prevents stale layout work from mutating the active preview geometry snapshot.
- Runtime commit: c37dd844d0db2013e1ae5459590eceb78e9e9932. APK-free Kotlin/JVM CI validation pending. No APK was assembled; V1 remains untouched.
- Actual CameraX transform behavior during rapid rotate/resize/stop/restart still requires Android device validation.
