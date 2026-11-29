## 2026-11-25：Impeccable 审查与第二阶段无障碍优化

- 已安装测试的基线：781 号工作流，APP 版本 0.3.58-dev / versionCode 358。
- 首轮候选版本：784 号工作流构建成功，APP 版本 0.3.59-dev / versionCode 359；签名验证及产物上传均成功，artifact ID 14986527586。
- 当前候选版本：0.3.60-dev / versionCode 360；开发分支 design/impeccable-native-audit-781。
- Impeccable 固定上游提交：b49177d32788f2dc585c42831d845dacf1ebed2c。
- 本轮新增：KeyboardView 按键虚拟无障碍节点、CandidateBarView 候选词虚拟节点与候选横向辅助滚动；保留现有触摸、手势和动画实现。
- 784 号已完成；本轮最新代码提交后触发下一轮固定签名构建，编号以 Actions 实际记录为准。
- PanelView 功能面板虚拟节点、TalkBack 焦点顺序、字体缩放、横竖屏/分屏、动态效果性能与全部自定义项仍待继续处理/真机验收。

---

## 2026-11-25：PanelView 触摸探索命中修复

- 当前分支：`design/impeccable-native-audit-781`。
- 869 号工作流（run ID `45608206745`）已完成：Release APK 构建、签名验证、Artifact 上传均成功；对应 APP `0.3.73-dev` / versionCode `30073`。
- 源码修复：`PanelView.accessibilityNodeIdAt` 先检查具体子控件，再检查滚动容器。此前滚动视口覆盖整个内容区且在命中顺序中优先，触摸探索可能把网格单元、开关和滑块误命中为滚动容器。
- 本轮提交：`b59b48c19d521aa3e39d8f2b50bf379d553622fe`。
- APP patch 版本递增至 `0.3.74-dev` / versionCode `30074`；版本提交：`e1e1baafffc405ffe0874d279ca1736a1afb4874`。
- 本轮新版本尚未构建；待 Release 编译、签名验证与产物上传。TalkBack 触摸探索、线性焦点导航、Switch Access 仍需真机验证。
- A 阶段继续开放：SideColumn 源码已有逐项虚拟节点、点击/焦点/辅助滚动实现，现需真机验收；各 Canvas 面板仍需逐项核对节点覆盖与操作语义，工具栏排序仍缺少明确的非拖拽辅助操作；B/C/D 及真机回归未完成。

## 2026-11-25：功能面板开关语义补齐

- `FunctionPanel` 的键盘设置开关与“候选区/键盘区同步调节”开关增加 `checked`，由现有 `PanelView` provider 暴露为 Switch/checkable 节点。
- 保留现有选中状态、持久化值、点击路径、视觉样式与布局；不修改其他功能开关行为。
- 源码提交：`a3f3fd06f8032565eff9e63453665ebdfa7122b9`。
- APP patch 版本递增至 `0.3.75-dev` / versionCode `30075`；版本提交：`e53f3e0af16b652f9b074646c97b6bd248172dc2`。
- 此提交触发新一轮签名 Release 构建；之前 #871 可能因同分支后续提交被并发策略取消，以最新 run 为准。
- 待 CI 编译/签名/产物检查与 TalkBack 真机验收。

## 2026-11-29：Impeccable A 阶段继续整改与签名构建核验

- 当前分支：`design/impeccable-native-audit-781`。
- 本次审计开始时最后一份有完整 Actions 证据的源码 SHA：`df615d904920c0de065f7fc55f9b84ca07d35b0a`。
- 已核实该 SHA 的固定签名 Release 工作流 #1132（run ID `46101907226`）与 Android 测试/Debug 工作流 #736（run ID `46101907244`）均成功；Rust/Android 测试各组 0 失败，Release 编译、apksigner v2 验证、固定证书与 Artifact 上传通过。
- #1132 Artifact ID：`15245588989`；APK SHA-256：`4660a63a9659d6a7234da7564bec7fc9f67a67df60625799b34e03778cb6a761`；Artifact ZIP SHA-256：`35ba5e5d130da4d91ecbccabea6e2eceaa7f8980b77a9af9986a8d4cf677678a`。
- #1132 版本：`0.3.103-dev` / versionCode `403`。签名证书 SHA-256 为 `10be9cc45f931581203433b7c1095ca9689bb643463821ef9b108314aa958b72`，与 #1049 的固定签名证书一致。
- A 阶段新增修复：`KeyboardView.relayout()` 在替换虚拟键槽前比较旧/新 slot；若同一虚拟 ID 对应的 Key 已变化，先清除旧 TalkBack 焦点；若悬停键的 Key 或命中矩形变化，先发送 HOVER_EXIT，避免键盘模式切换/窗口重排后焦点或悬停静默落到另一按键。提交：`ccfcd034ae04b06f052cd545543501e753580e15`。
- 候选版本号已递增为 `0.3.104-dev` / versionCode `404`，版本提交：`92e9000196ee13348e8552056a6ff40a057e82ce`。该候选尚未取得本轮 Actions 编译/测试/签名/Artifact 结果，不得视为可用版本。
- 本次连接器可读取 workflow job、日志与 Artifact，但没有列出 push-triggered workflow runs 的接口；`fetch_commit_workflow_runs` 只返回 PR 触发的 runs。因此新提交对应的 workflow 编号/状态待从 Actions 运行列表核实，不能猜测编号。
- 真机仍未验收：TalkBack 实际焦点与操作、1.5/2 倍字体及横屏/分屏/大屏、500 条列表帧率与内存、视频 Surface/云层纹理暂停恢复、拼音/五笔/手势/主题/面板完整回归。
- B/C/D 尚未完成，继续按 A→B→C→D 推进；保留所有输入逻辑、视觉、主题、动效与自定义选项。

