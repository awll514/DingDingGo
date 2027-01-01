# 钉钉GO · 开发与维护交接文档（v1.0.0）

> 最后更新：2027-01-01 · 目标设备：Redmi K90 至尊版（HyperOS 3 / Android 16 / API 36）  
> 仓库：`https://github.com/awll514/DingDingGo.git` · 分支：`master` · 包名：`com.dingdinggo.app` · 版本：`1.0.0`（`versionCode = 1`）

---

## 一、v1.0.0 正式版核心状态

1. **包名与构建配置**
   - `namespace` 与 `applicationId` 统一为 `com.dingdinggo.app`，已移除 `debug` 构建的 `.debug` 后缀。
   - 签名配置：如果项目根目录存在本地 `keystore.properties`（已被 `.gitignore` 忽略，不提交仓库），`debug` 与 `release` 构建类型会自动共用其中的 `release` 签名；多台电脑同步测试时，只需把本地签名密钥库与 `keystore.properties` 复制到另一台电脑根目录即可实现免卸载无缝覆盖安装。若缺失 `keystore.properties`，`debug` 构建仍回退使用默认本地调试签名，确保开源/克隆可直接编译。
   - 源码目录：`app/src/main/java/com/dingdinggo/app/`、单测目录：`app/src/test/java/com/dingdinggo/app/`、Room Schema：`app/schemas/com.dingdinggo.app.data.db.AppDatabase/`。

2. **已完成的核心链路与近期关键修复**
   - **双通道打卡与锁屏解锁可靠性加固**：
     - `RootShell.launchPackage` 已移除 `monkey` 启动方式（实测 `monkey` 会向系统注入 `MonkeyRotationEven#injectEvent`，意外关闭系统「方向锁定」），改用 `cmd package resolve-activity --brief -c android.intent.category.LAUNCHER` 解析真实入口 Activity 后由 `am start -n` 拉起。
     - `PunchEngine.unlock` 与 `RootShell.dismissKeyguard`：优先调用 `wm dismiss-keyguard` 直接唤起 PIN 面板（避免锁屏通知堆积、杂志锁屏或唤醒过渡吞掉上滑触摸手势），备用上滑坐标调至底部安全区 `(300, 2350 -> 300, 1050)`；仅在失败重试（`attempt > 0`）时执行 `clearPinField(password.length)`（规避首轮 12 次退格键消耗 ~5.25 秒撞上 HyperOS 锁屏 10 秒超时）；每轮尝试前校验亮屏并即时重唤醒；`RootShell.inputText` 排空子进程输出防阻塞，`isAvailable()` 的 `false` 缓存 30 秒自动过期重探。
     - `AccessibilityKeeper.ensureEnabled` 在 `settings get` 返回空或超时时增加了 `Settings.Secure.getString` 兜底检查，避免误覆写其它已开启的无障碍服务。
   - **钉钉娘双窗口悬浮控制条（`ControlHudOverlay.kt`）**：
     - 拆分为 `mascotHost` 与 `bubbleHost` 两个协调同步位置的 `WindowManager` 窗口，解决气泡展开/收起时悬浮像素精灵坐标跳变（瞬移）的问题。
     - 文案读取配置中的实际 `clockInMinute`（经 `ControlHudCopyFormatter` 格式化），展示动态上班时间与二次元气泡状态；提供暂停/继续（`II` / `▶`）与取消（`X`）操作，贴边吸附时自动反向展开气泡。
   - **系统原生通知体系（`PunchNotifier.kt`）**：
     - 成功/失败/阻塞通知统一采用 Android / HyperOS 原生 `Notification.BigTextStyle` 样式（移除了自定义深色卡片 `RemoteViews`），保留失败通知的「立即重试」`PendingIntent` 与代码级 `Vibrator` + `ToneGenerator` 双重反馈。
     - 已清理废弃的 `notifyTest` 方法与旧通知 XML 布局，`MainViewModel` 启动前台服务异常兜底改调真实的 `PunchNotifier.notifyStartBlocked`。
   - **液态玻璃管线与平面化 UI 优化**：
     - 基于 `io.github.kyant0:backdrop-android:2.0.1` 的三层管线：`bgBackdrop`（仅录制 `FlowingBackground`）→ `contentBackdrop`（主内容层）→ `combinedBackdrop`（供悬浮胶囊底栏采样并写入 `SharedBackdrop.sceneBackdrop`）。
     - 首页「最近失败」提示条、「立即手动打卡」按钮及状态按钮统一平面液态玻璃质感，倒计时/提前时长超过 60 分钟自动格式化为 `X 小时 Y 分 Z 秒`（`PunchSchedule.formatRemainSeconds` / `normalizeDurationDisplay`）。
     - 全局按钮统一点击即时震动（`View.performClickHaptic()` / `HapticFeedbackConstants.KEYBOARD_TAP` 在 `onClick` 直接触发，而非长按才触发）。
   - **同窗全屏玻璃弹层宿主（`GlassModalHost.kt`）**：
     - `ConfirmDialog` 与 `TimeEditorSheet` 优先挂载到 `MainActivity` 根布局最顶层宿主 `GlassModalHostLayer`，背景模糊直达状态栏与导航栏边缘，避免弹窗外状态栏出现清晰割裂带；独立 `Dialog` 降级路径保留 `DialogSystemBlur`（以 `lp.packageName == ctx.packageName` 精准识别本应用窗口）。
   - **循环防串扰时间滚轮（`GlassWheelTimePicker.kt` / `TimeEditorSheet.kt`）**：
     - `WheelColumn` 使用 `WHEEL_LOOP_CYCLES = 2_000` 虚拟循环列表实现 24 小时（`23 ↔ 00`）与 60 分钟（`59 ↔ 00`）首尾循环滚动，滚动停稳接近边界时静默拉回中央区域；点击可见项也可平滑居中。
     - 通过 `hourState` / `minuteState` + `rememberUpdatedState` 消除跨列闭包覆盖串扰；在 `!listState.isScrollInProgress` 下才响应外部补对齐，不打断手指甩动惯性；`SelectedMinuteReadout` 隔离状态读取，避免拖动期间外层玻璃面板重组。
   - **蓝牙考勤机特征与安全阀（`BleScanReceiver.kt` / `BtScanner.kt` / `BtDeviceLearner.kt` / `BtPunchRule.kt`）**：
     - 稳定特征为 `ServiceUuid = 0000fe3c-0000-1000-8000-00805f9b34fb`（16-bit `0xFE3C` + 22 字节 Manufacturer Data + 设备名/SN），兼容未配对设备 BLE RPA 随机 MAC 轮换（`UUID` 必选 + `MAC`/`名称` 增强确认）。
     - 窗口内扫描已由 `SCAN_MODE_LOW_POWER` 调整为 `SCAN_MODE_BALANCED`（窗口外仍完全停止），提高有效时段捕捉率；首页与设置页 UI 文案均明确展示当前学习到的设备名称、MAC 与 `UUID 0xFE3C` 特征。
   - **调度 RETRY 保活与 UCWebView 点击稳定性修复（2026-11-18，`AlarmScheduler.kt` / `PunchEngine.kt` / `PunchAccessibilityService.kt`）**：
     - `AlarmScheduler`：`markSlotFired()` 不再同步写入 `justFiredTargetAt`，仅在 `onPunchFinished(markFired = true)` 结案后写入；新增 `shouldRegisterImmediateFire()` 防止已触发过 `FIRE` 后再次立即重排，确保 `PREWARM`/`FIRE` 失败后 `RETRY` 补执行闹钟不被误取消。
     - `PunchEngine`：`clickPunchButton()` 在 `PunchAccessibilityService` 在线且 `readAllText()` 非空时不再触发 `RootShell.dumpUiHierarchy`（避免 `uiautomator dump` 踢掉无障碍服务），改为第 1/3 次优先手势点击、第 2 次优先 `ACTION_CLICK`，并把 `lastClickDiagnostic` 与页面文本摘要记录入 `trace`；`holdUntilTarget` 预热结束时复检亮屏与解锁状态；`prepareScreen()` 明确区分记录初始亮屏 / WakeLock / Root `keyevent 224` 唤醒来源。
     - `PunchAccessibilityService`：新增 `AccessibilityTextMatcher`（忽略空白与换行拆分），节点与文本遍历上限提至深度 `64` / `3000` 节点，第 3 轮子树聚合不再要求 H5 父容器 `isClickable == true`，并在 `clickNode()` 校验屏幕边界且支持手势点击失败后回退 `ACTION_CLICK`。
   - **公司 Wi-Fi + 蓝牙考勤机双通道早到触发与后台定位修复（2026-11-21）**：
     - 声明 `ACCESS_BACKGROUND_LOCATION` 并实现前/后台定位分步申请（优先通过 Root `pm grant` 静默授予），在活动窗口内增加 4 秒 `SCAN_MODE_LOW_LATENCY` 主动脉冲扫描（90 秒节流 + `WakeLock`）与亮屏/解锁复检；
     - 新增公司 Wi-Fi 事件驱动触发链路（`WifiStatusParser` / `WifiPresenceReader` 含 `cmd wifi status` Root 兜底 / `WifiTriggerStore` / `WifiTriggerMonitor` / `ArrivalTriggerCoordinator` 60 秒共享防抖），首页与设置页补齐 `WifiStatusCard` 与 `WifiSettingsGroup`。
   - **早上首次触发迟到确认（2026-11-21）**：
     - 新增 `LateConfirmRule` / `LateConfirmStore` / `LateConfirmCoordinator` / `LateConfirmOverlay` / `LateConfirmReceiver`；
     - 早上首次由定时闹钟、蓝牙或 Wi-Fi 触发且落入迟到区间（超过目标 + 55 秒、3 小时内、今日未打卡且未问过）时，发送高优先级通知（`确认打迟到卡` / `今天不打` + 代码级震动提示音）并在亮屏已解锁时同步弹出 60 秒自动关闭确认窗（锁屏期间触发则在 15 分钟内首次解锁自动补弹；超时严格默认不打卡，且仅放行 `CLOCK_IN`，绝不绕过下班早退红线）；首页手动迟到打卡同步增加明确迟到二次确认。
   - **钉钉「已经打过卡了」弹窗识别与清理（2026-11-26，`DingTalkUi.kt` / `PunchEngine.kt`）**：
     - 新增 `ALREADY_PUNCHED_DIALOG_SIGNALS` 与 `containsAlreadyPunchedDialog()`（覆盖 `你已经打过卡了`、`已经打过卡了，上班时间以最早打卡时间为准` / `下班时间以最晚打卡时间为准`），并在 `isTargetDone()`、`judgeResult()`、`isAttendancePage()`、`waitUntilInRange()` 中按班次归属校验（避免早班弹窗误判为下班已完成/成功），完成后顺手点击「我知道了」关闭弹窗并重新回读状态卡实际打卡时间。
   - **停留超时弹窗恢复与手动上班卡全时段放行（2026-11-30，`DingTalkUi.kt` / `PunchEngine.kt` / `PunchForegroundService.kt`）**：
     - 新增 `SESSION_EXPIRED_DIALOG_SIGNALS`（`页面停留时间过长，请退出考勤重新进入`）识别与自动恢复：`isAttendancePage()` 在出现超时弹窗时返回 `false`，并在导航入口、预热等待、外勤等待、按钮点击与结果校验 5 个环节自动点击「确定」/返回退出旧页面并重新进入考勤页。
     - `PunchForegroundService` 与 `PunchEngine.resolveTimeWindowVerdict()` 放行 `SOURCE_MANUAL` 触发的 `CLOCK_IN` 在任意时间手动打卡（不再因过早被拒）；`CLOCK_OUT` 早退红线（`target + 2s`）与自动闹钟上班卡窗仍严格保持不变。
   - **事件驱动极速识别与预热期即时结案优化（2026-12-02，`accessibility_service_config.xml` / `PunchAccessibilityService.kt` / `PunchEngine.kt` / `DingTalkUi.kt`）**：
     - **无障碍 0ms 投递与单遍快照**：`notificationTimeout` 降至 `0`；`PunchAccessibilityService` 新增 `beginPunchSession()` / `endPunchSession()` 执行会话开关（空闲后台零处理，保证零消耗）、`signalTexts` 高价值信号独立缓存（防被 UCWebView 每秒时钟刷新挤出）、`awaitUiUpdateSince()` 事件即时唤醒、`captureSnapshot()` 单遍遍历快照、`hasDingTalkWindow()` 多窗口检测，以及 `findClickableByText()` 系统索引快路径。
     - **预热期极速打卡秒结与毫秒级确认**：`launchDingTalk()` 无障碍在线时取消无谓 `8 秒` 硬等，改为事件驱动探测就绪或实时极速打卡信号；`matchLiveFastPunchEvent()` 实时匹配钉钉通知/横幅并带时效窗口与下班早退红线校验；`holdUntilTarget`（PREWARM）等待期间同步监听实时极速打卡与状态卡完成态，已打完即刻结案（绝不提前点击）；`clickPunchButton()` 与 `verifyResult()` 移除硬编码 `1.5 秒` 等待改为事件驱动 + 复用当轮快照（`extractActualTimeWithPopupCleanup` 附带 `600ms` 短重试）。
     - **状态卡与词表修复**：`DingTalkUi.NOT_DONE_SIGNALS` 补充 `"缺卡"`，修复横排两栏状态卡仅渲染 1 个状态词时第一栏 `CLOCK_IN` 的状态与时间提取，并扩展 `"打卡·成功 09:28"` 与 `"09:28 正常 已打卡"` 格式解析。
   - **考勤页停留超时弹窗多窗口识别与全链路闭环恢复（2026-12-08，`DingTalkUi.kt` / `PunchAccessibilityService.kt` / `PunchEngine.kt`）**：
     - **词表与多窗口排序定位**：`SESSION_EXPIRED_DIALOG_SIGNALS` 补充 `"停留时间过长"` / `"退出考勤重新进入"`、`SESSION_EXPIRED_CONFIRM` 扩展至 `"确定"` / `"我知道了"` / `"重新进入"`；`PunchAccessibilityService` 新增 `AccessibilityWindowFilter` 放行辅助弹窗宿主窗口、`dingTalkRoots()` 按 `win.layer` 降序排列确保顶层弹窗优先、新增 `findClickableByTextInMatchingRoot()` 与 `getNodeCenterInScreen()` 精确点击弹窗内按钮而不误点底层考勤页或触发 `uiautomator dump`。
     - **全链路实时检测与闭环恢复**：新增 `PunchEngine.evaluateVerifyStep()` 纯函数，在 `verifyResult()` 实时窗口文本命中超时弹窗时毫秒级中断 9 秒等待并在 `execute()` 最多 2 轮闭环重进；同步在 `clickPunchButton()` 点击前、`holdUntilTarget` 每轮预热等待、`tryQuickPunchEntry()` 等待循环及 `tapAndVerify()` 补齐弹窗拦截，并在 `dismissSessionExpiredAndLeaveAttendance()` 中分 3 轮递进关窗 + 返回/切回 `LaunchHomeActivity` 兜底 + 清理旧事件残留。
   - **钉钉主界面误判为考勤页修复与点击重导航兜底（2026-12-11，`PunchEngine.kt` / `PunchAccessibilityService.kt`）**：
     - `isAttendancePage()` 新增 `isDingTalkMainScreen()` 硬排除钉钉主界面（底部 `消息`/`工作台`/`通讯录` 及顶部 `日历`/`待办`/`通话`），并排除 `工作通知` 列表与 `考勤打卡：` 消息预览中的 `上班打卡·成功`/`上班打卡·迟到`/`下班打卡提醒` 等通知短语（仅在具备 `hasStrongAttendanceStructure()` 强结构时放行）；
     - `PunchAccessibilityService` 在打卡会话内跟踪 `currentDingTalkActivity`（过滤瞬态弹窗类名），`looksLikeAttendancePage()` 对 `LaunchHomeActivity`/`EnterpriseOAListActivity` 增加二次防线；
     - `navigateWithAccessibility()` 支持已在工作台页时直接查找考勤入口；`execute()` 在 `clickPunchButton` 失败且检测到已不在考勤页时自动补走一次重导航并重过安全闸门后补点。
   - **上午极速打卡消息预览与重复状态卡误判为下午下班打卡修复（2026-12-12，`PunchAccessibilityService.kt` / `PunchEngine.kt`）**：
     - `AccessibilityWindowFilter.shouldCacheAccessibilityEvent()` 过滤非通知类的钉钉主界面、工作通知列表及消息预览（如上午的 `考勤打卡：09:30 极速打卡·成功`），避免写入 `recentTexts`/`signalTexts`；导航进入考勤页成功后先做一次带时效校验的 `tryFinishFromLiveFastPunch`，随即 `resetEventHistoryOnly()` 清理导航前历史事件；
     - `PunchEngine.findValidSuccessSignal()` 与 `judgeResult()` / `evaluateVerifyStep()` 透传 `nowMillis`/`targetAt`，逆序逐行校验，匹配通用成功词前剔除对侧班次成功短语，并对带时间戳信号强制 `[-2min, +5min]` 近期时效与下班红线校验；
     - `extractActualPunchTime()` 移除 `BANNER_TIME_AFTER_REGEX` 中的裸 `已打卡` 并禁止跨「上班/下班」匹配、按匹配片段过滤班次，且快照提取开启 `requireFreshBanner = true`；
     - `collectSnapshot()` / `collectText()` 对同节点 `text == contentDescription` 去重，`isTargetDone()` / `extractStatusCardTime()` 两栏横排分支通过 `dedupeAdjacentTimedDoneHits()` 防止重复采集的 `09:30已打卡` 串味到第 2 栏下班卡。
   - **手动打卡优先级、跳过日全链路拦截与不在公司误触发修复（2027-01-01）**：
     - **手动立即执行打卡高于防迟到与跳过日**：`HomeScreen` 移除手动打卡的红色防迟到阻断弹窗（统一走常规确认窗）；`MainViewModel.manualPunch()` 无条件对 `CLOCK_IN` 放行 `EXTRA_ALLOW_LATE=true` 并清掉挂起的迟到确认通知/弹窗；`PunchSchedule.inferManualKind()` 修复两班都未打时 14:01~18:29 被误推断为 `CLOCK_OUT` 遭早退红线拦截的问题；`PunchEngine.execute()` 增加 `bypassSkip`、`PunchForegroundService` `ACTION_RESUME` 放行手动上班卡（严守下班早退红线不变）。
     - **跳过日全链路生效**：`PunchSchedule.resolveSkipTargetDateKey()` 确保生效日且今日上下班未全完成时，即便已过 18:32 定时点也准确显示「跳过今天的自动打卡」；`AppConfig.skipDate()` / `cancelSkip()` 改为同步 `commit()`；`MainViewModel.setSkipToday()` 立即触发 `AlarmScheduler.scheduleNext()`、`BtScanner.renewAndReschedule()`、`KeepAliveService.refresh()` 并清理当日迟到确认；`PunchAlarmReceiver`、`PunchForegroundService`（自动来源静默退出）、`BtScanner.shouldKeepScanAliveNow()`、`KeepAliveService.buildStatusText()` 及 `MainViewModel.refreshHealth()` 全面接入跳过日拦截。
     - **蓝牙考勤机严格匹配 + 到岗触发失败退避/当日熔断 + 统计页排除**：抽离纯规则 `BtDeviceMatchRule` 与 `ArrivalBackoffRule`；`BtScanner` 彻底移除 `return hasUuid || uuidUnknown` 假匹配兜底，未学习或 MAC/载荷指纹/真实设备名均不命中时一律拒绝（防家里陌生 `0xFE3C` 阿里系设备误触发），`BtDeviceLearner` 学习时同步保存厂商/服务数据十六进制指纹；`ArrivalTriggerCoordinator` 接入 `AlarmScheduler.readDoneToday()`、单班 10 分钟退避与 2 次失败当日熔断（外勤超时放弃或用户点悬浮条「X 取消」立即熔断）；`PunchEngine.isAttendancePage()` 排除钉钉考勤「统计」页（含 `出勤统计` / `对统计结果有疑问`）。
   - **设置页分组结构（`SettingsScreen.kt`）**：
     - 依次为：自动打卡 → 外观 → 打卡时间 → 蓝牙自动打卡 → 公司 Wi-Fi 自动打卡 → 安全 → 通知 → 打卡日志 → 关于（`版本 1.0.0`）→ **调试（「预览钉钉娘悬浮窗」与「预览迟到确认弹窗」）** → **权限与保活**。

---

## 二、关键约束与避坑备忘

1. **后端与保活红线**
   - 必须保持 `AlarmManager.setExactAndAllowWhileIdle`（预热 75 秒 + 准点 + 120 秒补执行）与 `BOOT_COMPLETED` 重排，不依赖 `WorkManager` 做准点触发。
   - 后台（`onStop` 后）严禁持续渲染：`FlowingBackground(paused = true)` 停止时间推进，悬浮控制条仅在执行阶段驻留。
   - 打卡成功必须以钉钉界面真实文本反馈为准（先查失败/外勤信号再查成功信号），记录于数据库 `evidence` 字段。
2. **HyperOS 3 设备特性**
   - 不声明 `neverForLocation` 是为了避免系统黑名单静默丢弃 iBeacon/特定考勤机广播，代价是本机必须同时申请 `BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`。
   - 深度 Doze 下系统蓝牙控制器会处于 `Suspended`（真机实测休眠期间广播会延迟至 AP 唤醒后才批处理上报），因此蓝牙通道作为增强唤醒，准点闹钟仍是兜底主力。
   - 钉钉考勤页为 `UCWebView` 且页面时钟每秒刷新：`uiautomator dump` 会稳定超时（`ERROR: could not get idle state.`）并注册 `UiTestAutomationService` 导致 `PunchAccessibilityService` 被系统解绑，在线读屏时严禁混用 `dumpUiHierarchy`。
   - KernelSU 默认对 `adb shell`（uid 2000）隐藏 `su`、仅对授权 App UID 放行，`adb shell su` 报 `not found` 不代表 App 无 root 权限。
   - `adb install` 新包名时需保持屏幕解锁，否则 MIUI 安全中心会直接返回 `INSTALL_FAILED_USER_RESTRICTED`。
   - 通知发出后必须保留代码级 `Vibrator` + `ToneGenerator` 反馈（防止通知渠道被系统/用户静音）。
3. **跨列 / 动效与 Backdrop 注意事项**
   - `effects` 链路顺序固定为 `vibrancy() -> blur(...) -> lens(...)`；不要增加全树重组的 `LaunchedEffect` 读状态。
   - 弹窗等跨层组件优先走 `LocalGlassModalHost`，使背景录制统一覆盖系统栏区域。

---

## 三、开发、测试与验收命令

```powershell
# 1. 运行全部单元测试（26 个测试类 / 230 个用例）
#    因 AGP 9.x 下 testDebugUnitTest 存在运行时 classpath 缺陷，统一使用该脚本直跑 JUnitCore
powershell -ExecutionPolicy Bypass -File run-tests.ps1

# 2. 编译签名版 Release / Debug APK（需根目录配置 local.properties，签名需 keystore.properties）
.\gradlew.bat :app:assembleRelease :app:assembleDebug --console=plain --no-daemon

# 3. 检查设备闹钟、无障碍、进程与电池白名单状态
.\verify-alarm.ps1
```

> 另一台电脑协同开发：先克隆仓库 `master` 分支，配置 `local.properties`（`sdk.dir=...`），再将本机的 `dingdinggo-release.jks` 与 `keystore.properties` 私下复制到项目根目录即可（切勿提交进 Git）。
