# 知学 Android 0.2.0 开发进度

更新于 2026 年 12 月 14 日，时间按北京时间记录。对应[方案 C 与首版验收矩阵](./知学Android_0.2.0_架构与界面升级方案.md) · [独立核验报告](./知学Android_0.2.0_独立核验报告_20261214.md) · [代码审查报告](./知学Android_0.2.0_代码审查报告_20261214.md) · [功能验收报告](./知学Android_0.2.0_功能验收报告.md) · [安卓开发文档](./安卓开发文档.md)。

**当前状态：独立核验提出的 7 个问题已全部修复并有回归证据；随后完成全量代码审查，又修复 3 个缺陷（签到核对列表归属、回执写库失败后的重复创建、反馈校验异常）。全量 JVM 单测 165 项、设备测试 52 项通过，两个核验类在隔离运行中分别 7 项与 1 项通过，Lint 无错误；Debug `0.2.0 (15)` 在 Android 15 模拟器安装运行。** 12 月 13 日的记录保留在第二至九节，第十节为核验问题修复，第十一节为代码审查。

剩余工作集中在真实账号与测试环境联调、服务端更新接口、正式签名与真机验收，详见第七节与第十节末尾。

## 一、版本与工作区

| 项目 | 2026-12-14 核对结果 |
| --- | --- |
| Git 基线 | 分支 `codex/android-0.1.13`，HEAD 为 `ba30e12`（提交名 “Upgrade Zhixue Android to the modular 0.2.0 preview”，已包含 10 个模块、核验用例与文档）。本轮改动未提交，留在工作区 |
| 开发版本 | [app 构建配置](./app/build.gradle.kts)：`asia.iceleo.study`，`0.2.0`，versionCode 15，minSdk 26，compileSdk/targetSdk 35。本轮未改变版本码，避免与用户手机已安装的 15 冲突 |
| 变更保护 | 未执行 `git reset --hard`、`git clean`，未整项目覆盖，未提交或推送。核查以只读方式对比原路径与 `core/`、`feature/` 新路径 |
| 模块 | `:app`、`:core:data`、`:core:database`、`:core:designsystem`、`:core:ui`、`:feature:home`、`:feature:learning`、`:feature:task`、`:feature:wallet`、`:feature:account`，共 10 个 |

迁移后 Git 会同时列出原 `app` 路径的删除和 `core/`、`feature/` 的未跟踪文件，接手时两侧都要检查。备份或提交须按路径审阅，避免把测试日志、本地工具链和无关资料一起纳入。

根目录还有两份未跟踪资料需先审阅再决定是否入库：`zhixue-main-host-fingerprint-20261211.redacted.md`（主机指纹记录）与 `学习通授权播放_后端接口方案.md`。`.android-toolchain/`、`local.properties` 与各类密钥文件已在 [.gitignore](./.gitignore) 中排除。

## 二、本轮完成的改动

### 1. 恢复编译（P0，已完成）

| 问题 | 处理 |
| --- | --- |
| [StudyApp.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyApp.kt) 引用已删除的 `StudyViewModel.Factory` | 生产入口改为 Hilt 宿主的默认 `viewModel()`；`StudyApp` 仍接受外部传入的 `StudyViewModel`，测试注入方式不变 |
| `ChaoxingAttendanceWorkspace` 参数不匹配 | 按新签名命名传参：`state`、`refresh`、`pendingRefresh`、`loadChat`、`submit`、`openTasks`、`openAccount`，并新增 `reconcileSubmission`；`submit` 传入当前页面、活动与证明并返回受理结果 |
| 设备测试跨模块可空属性无法智能转换 | `StudyViewModelRegressionTest` 中先取局部变量再判断，不再依赖跨模块属性智能转换 |

`:app:compileDebugKotlin` 与 `:app:compileDebugAndroidTestKotlin` 均通过。

### 2. 任务详情接入新路由（P0，已完成）

- [StudyApp.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyApp.kt) 的任务详情分支改为调用 [DashboardTaskDetailRoute](./feature/task/src/main/kotlin/asia/iceleo/study/ui/DashboardTaskDetailRoute.kt)，删除页面内原有的 `LaunchedEffect` 状态轮询、`liveStatus`、`statusMessages`、`refreshVersion` 与 `delay(5_000)` 循环。
- 状态、进度、失败原因、智教云消息去重、终态补读最后一页日志统一由 [TaskDetailViewModel](./feature/task/src/main/kotlin/asia/iceleo/study/ui/TaskDetailViewModel.kt) 与 `TaskLogLoader` 负责；一个可见详情只有一轮查询，离开页面即随 `repeatOnLifecycle` 停止。
- 手动刷新、结束任务按钮与结束前二次确认保留；结束结果仍按会话写入 `courseTaskStop` 后触发一次状态刷新。

### 3. 会话管理（P0，已完成）

- 钱包查单改走 `WalletStore.lookupOrder`，密码夹改走 `StudyViewModel.vaultItems(session)`，界面层不再直接调用 `api.rechargeOrders` 或新建 `AccountSettingsApi`。
- 页面在进入时捕获当前 `StudySession`，会话失效一律交给 `expireSession(session)` 比对身份后再退出。A 账号的过期响应在 B 登录后返回时，B 保持登录。
- 第三方平台失效沿用 `LearningStore.invalidatePlatform`：只清理该平台缓存并提示重新授权，不动知学登录。
- 旧会话缺少 `localId` 时分配新值并尝试写回；写回失败时返回 `saved = false`，`StudyViewModel` 据此在启动时提示“无法保存登录”，并提供“重试”动作重新持久化。

### 4. 任务回执持久化（P0，已完成，数据库升级到 v2）

- [StudyDatabase.kt](./core/database/src/main/kotlin/asia/iceleo/study/database/StudyDatabase.kt) 新增 `pending` 列，与 `taskId` 分开存放“本次是否待核实”和“上次成功编号”，版本升到 2，并提供 `MIGRATION_1_2` 与 [2.json](./core/database/schemas/asia.iceleo.study.database.StudyDatabase/2.json)。
- `reserve` 只置待核实标记，**不再删除上一次成功编号**；`confirm` 写入新编号并清除标记；`dismiss` 仅解除标记，没有成功编号时删除空行。
- [CourseTaskRepository](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt) 区分两类失败：回执异常或结果不明（`COURSE_TASK_UNCONFIRMED`、`INVALID_RESPONSE`）保留待核实标记；明确拒绝（余额不足、参数错误、已有任务、会话过期等）解除标记但保留旧编号。
- 启动恢复时，待核实记录显示为未确认状态并阻止重复创建；成功后仍需用户操作才会重新创建，重启不会自动重发。
- 回执读取失败不再静默吞掉：`SessionState.SignedIn.receiptsError` 会在界面提示并提供“重试”，由 `retryCourseTaskReceipts()` 重新读取。

### 5. 签到提交（P0，已完成）

- [LearningState.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt) 的 `reconcileAttendance` 只在平台明确回传“已签到”时清除提交结果。刷新列表仍显示“待签到”不再清除未确认结果，避免过期响应覆盖提交结论。
- 未确认结果保持可见并继续阻止重复提交，同时提供显式入口“已核对记录，本次未签到，允许重新提交”（`dismissAttendanceSubmission()`）。
- 提交完成后刷新签到记录；已确认与未确认结果都会刷新对应活动列表，便于用户比对记录。
- 提交仍然串行：请求进行中或同一活动已有结果时直接拒绝，避免并发与重复提交。

### 6. 界面与交互（P1，已完成本轮范围）

- [StudyComponents.kt](./core/designsystem/src/main/kotlin/asia/iceleo/study/ui/StudyComponents.kt) 新增 `StudySkeleton`、`SkeletonCard`、`SkeletonList`（脉冲式骨架屏），工作台与学习服务列表首次加载时改用骨架卡片，刷新时保留内容并显示轻量提示。
- 导航新增转场：底部三个入口之间淡入淡出，二级页面短距离水平进退，返回使用反方向，随系统动画时长缩放。
- 主题、圆角、字体与间距沿用已统一的 Material 3 方案：主色 `#4F46DF`，浅色背景 `#F5F6FB`，深色背景 `#101220`；深色与跟随系统已在模拟器抽查。
- 既有能力复核：工作台下拉刷新、卡片水波纹、任务进度 350 毫秒动画、空状态、失败重试、键盘避让（`imePadding`）、内容最大宽度 640dp 均保留。

### 7. 应用内更新（客户端部分完成）

- Debug 构建不再因为 `UPDATE_SIGNER_SHA256` 为空而直接停用更新检查：签名校验始终保留，Debug 以“已安装包自身证书”为信任锚，Release 仍要求构建环境提供指纹；两者都不通过时在“我的 → 检查更新”显示渠道停用原因，而不是静默失败。
- 冷启动、回到前台（新增 `LifecycleEventEffect(ON_RESUME)`）、登录后与手动检查共用 `check()`，由本地周期与“稍后提醒”决定是否真正发请求。
- 下载进度、断点续传记录、SHA-256、包名、版本递增、签名一致性、系统安装器调用与重启恢复沿用已有实现，未降低任何校验。

## 三、本轮修改文件

| 模块 | 文件 | 改动 |
| --- | --- | --- |
| `:app` | [StudyApp.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyApp.kt) | Hilt 获取、签到路由参数、任务详情新路由、会话身份比对、骨架屏与转场、回执/登录保存重试提示 |
| `:app` | [StudyViewModel.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyViewModel.kt) | 回执恢复（pending 映射）、`retrySessionSave`、`retryCourseTaskReceipts`、`dismissAttendanceSubmission`、`cached.saved` |
| `:app` | [SessionState.kt](./app/src/main/kotlin/asia/iceleo/study/ui/SessionState.kt) | 新增 `receiptsError` |
| `:app` | [StudyApplication.kt](./app/src/main/kotlin/asia/iceleo/study/StudyApplication.kt) | Room 迁移 `addMigrations(*StudyDatabaseMigrations)` |
| `:app` | [MainActivity.kt](./app/src/main/kotlin/asia/iceleo/study/MainActivity.kt) | 回到前台触发更新检查 |
| `:app` | [UpdateViewModel.kt](./app/src/main/kotlin/asia/iceleo/study/ui/update/UpdateViewModel.kt) · [UpdatePackage.kt](./app/src/main/kotlin/asia/iceleo/study/data/update/UpdatePackage.kt) | 渠道信任判定与停用原因文案 |
| `:app` | [StudyViewModelRegressionTest.kt](./app/src/androidTest/kotlin/asia/iceleo/study/ui/StudyViewModelRegressionTest.kt) · [TaskReceiptPersistenceTest.kt](./app/src/androidTest/kotlin/asia/iceleo/study/ui/TaskReceiptPersistenceTest.kt) · [DatabaseMigrationTest.kt](./app/src/androidTest/kotlin/asia/iceleo/study/ui/DatabaseMigrationTest.kt) | 智能转换修复、回执用例改为断言 `pending` 且不再在后台线程断言、新增 v1→v2 迁移用例 |
| `:core:data` | [CourseTaskRepository.kt](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt) | `CourseReceipt.pending`、失败分类、保留旧编号 |
| `:core:data` | [StudySessionStore.kt](./core/data/src/main/kotlin/asia/iceleo/study/data/StudySessionStore.kt) | `SavedStudySession.saved`、`localId` 迁移写回结果 |
| `:core:data` | [CourseTaskRepositoryTest.kt](./core/data/src/test/kotlin/asia/iceleo/study/data/CourseTaskRepositoryTest.kt) | 新增 6 项回执规则单测 |
| `:core:database` | [StudyDatabase.kt](./core/database/src/main/kotlin/asia/iceleo/study/database/StudyDatabase.kt) · [2.json](./core/database/schemas/asia.iceleo.study.database.StudyDatabase/2.json) | 版本 2、`pending` 列、迁移、DAO 语义 |
| `:core:designsystem` | [StudyComponents.kt](./core/designsystem/src/main/kotlin/asia/iceleo/study/ui/StudyComponents.kt) | 骨架屏组件 |
| `:feature:home` | [DashboardScreen.kt](./feature/home/src/main/kotlin/asia/iceleo/study/ui/DashboardScreen.kt) | 任务列表骨架屏 |
| `:feature:learning` | [LearningStore.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningStore.kt) · [LearningState.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt) | 提交后刷新、`dismiss` 入口、`reconcile` 规则 |
| `:feature:learning` | [LearningScreens.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningScreens.kt) · [AttendancePrompt.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/AttendancePrompt.kt) · [ChaoxingAttendanceWorkspace.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/ChaoxingAttendanceWorkspace.kt) | 骨架屏、未确认结果与“已核对”入口 |
| `:feature:task` | 未改代码 | 新路由与 ViewModel 已在本轮接入使用 |

## 四、验证记录

全部命令在项目根目录的临时盘符 `Z:` 下执行，使用 `.android-toolchain` 内的 JDK 17（Corretto 17.0.21）、Android SDK 35 与 Gradle 8.11.1。

| 检查 | 命令 | 结果 |
| --- | --- | --- |
| 主程序编译 | `gradle :app:compileDebugKotlin` | 通过，此前 2 处 5 条诊断全部消除 |
| 设备测试编译 | `gradle :app:compileDebugAndroidTestKotlin` | 通过 |
| JVM 单测（全模块，强制重跑） | `gradle --rerun-tasks testDebugUnitTest` | **143 项通过，0 失败 0 错误 0 跳过，14 个套件**；其中 `core:data` 130、`feature:task` 6、`:app` 7 |
| Lint（全模块） | `gradle lintDebug` | 12 月 13 日 0 错误、21 条警告；12 月 14 日复核 0 错误、26 条警告 |
| Debug 包 | `gradle :app:assembleDebug` | 12 月 13 日产物 12,173,754 字节；**12 月 14 日复核产物见第十节** |
| 设备测试包 | `gradle :app:assembleDebugAndroidTest` | `app-debug-androidTest.apk` 生成 |
| 设备测试（Android 15 模拟器 `ZhixueApi35`，API 35 x86_64） | `gradle :app:connectedDebugAndroidTest` | **51 项通过，0 失败，用时 71.2 秒** |
| Release 构建 | `gradle :app:assembleRelease :app:bundleRelease` | 通过（R8 + 资源压缩）：`app-release-unsigned.apk` 1,881,914 字节、`app-release.aab` 4,523,451 字节，均为 `0.2.0 (15)` |
| 安装与启动 | `adb install -r`、`adb shell am start -W` | 安装成功；冷启动 1688 毫秒进入登录页；进程存活，`logcat -b crash` 无记录 |
| 外观抽查 | `adb shell cmd uimode night yes/no` | 浅色与深色登录页均正常渲染，见 `.android-toolchain/0.2.0-signin.png`、`0.2.0-signin-dark.png` |
| 大字体与横屏 | `adb shell settings put system font_scale 1.5`、`user_rotation 1` | 150% 字体无截断与重叠；横屏可滚动、无崩溃，见 `0.2.0-font150.png`、`0.2.0-landscape.png`；验证后已恢复 1.0 与竖屏 |

设备测试覆盖 14 个套件：`FeedbackAttachmentsTest` 6、`UpdatePackageTest` 1、`AnnouncementContentTest` 2、`AnnouncementsScreenTest` 2、`DatabaseMigrationTest` 2、`FeedbackScreenTest` 1、`LearningScreensTest` 9、`NativePagesNavigationTest` 5、`RechargeOrderDetailTest` 2、`SessionPersistenceTest` 2、`SignInScreenTest` 3、`StudyViewModelRegressionTest` 8、`TaskReceiptPersistenceTest` 3、`WalletAndAppearanceTest` 5。

`DatabaseMigrationTest` 用 v1 的建表语句与 identity hash 手工写出旧库，再由 Room 加 `MIGRATION_1_2` 打开，验证旧行保留成功任务编号、`pending` 为 false，迁移后仍可继续预留、拒绝重复预留与确认新编号。

### 旧版覆盖安装

在同一模拟器上以桌面保留的 `知学-0.1.13.apk` 建立升级样本：安装 0.1.13（14）并启动，向应用私有 `shared_prefs` 写入标记文件，再用 `adb install -r` 覆盖安装 0.2.0（15）。结果为 `Success`（同证书，否则会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`），标记文件在升级后仍在，升级后的 0.2.0 冷启动 1588 毫秒进入登录页且无崩溃。登录态、课程快照与任务回执的跨版本保留仍需真实账号样本。

### 本轮修掉的一个真实缺陷

设备测试 `TaskReceiptPersistenceTest.interruptedStartReservesBeforeSendingAndDoesNotReplayOnRestart` 首次运行失败并导致进程崩溃。定位结果为**产品缺陷而非用例问题**：`RoomReceiptStore.reserve` 插入的新行 `pending` 取默认值 `false`，待核实标记从未真正写入，导致同一课程可以重复发起创建、重启后也读不到待核实记录。修正为 DAO 在写入时强制 `pending = true`，并在用例中断言该字段。修复后该套件与全量设备测试均通过。JVM 单测使用假实现，无法发现这类 Room 映射问题，保留设备测试作为该规则的守门用例。

## 五、编译与构建状态

- 主程序、设备测试源码、单测、Lint、Debug、Release 全部通过，无已知编译阻塞。
- 构建脚本 [build-android.ps1](./build-android.ps1) 行为未变：自动处理中文路径的临时盘符与本地工具链。CI [android.yml](./.github/workflows/android.yml) 覆盖 `assembleDebug`、`assembleDebugAndroidTest`、`testDebugUnitTest`、`lintDebug` 以及 Release APK/AAB。
- Release 未配置签名输入时生成未签名产物，属预期行为；正式分发需按[安卓开发文档](./安卓开发文档.md)提供 `ZHIXUE_RELEASE_*` 或 `local.properties`。

## 六、APK 与产物

| 产物 | 路径 | 版本 | 说明 |
| --- | --- | --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` | `0.2.0 (15)` | 12,190,138 字节，SHA-256 `f7ee371c55c0414a76fb158f121cecfb5e814a588a3c8e7987d7ca01a35044b8`；已在模拟器安装、启动并通过全部设备测试 |
| 设备测试 APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | — | 默认套件 52 项；核验类需另行加入后单独运行 |
| Release APK | `app/build/outputs/apk/release/app-release-unsigned.apk` | `0.2.0 (15)` | 1,881,914 字节，未签名，未安装验证 |
| Release AAB | `app/build/outputs/bundle/release/app-release.aab` | `0.2.0 (15)` | 4,545,127 字节，未签名，待正式签名后上传 |

构建输出目录会随重新构建变化，分发前须重新核对包内版本号与签名。

## 七、遗留问题与外部依赖

### 需服务端或第三方提供

1. **应用内更新接口**：`GET https://study.iceleo.asia/api/v1/app/update` 匿名请求仍返回 HTTP 401，需服务端放开该方法的匿名访问；客户端已按约定发送 `platform=android`、`channel=self`、`versionCode`、`installId`。
2. **正式签名证书与更新指纹**：发布环境需提供 `ZHIXUE_RELEASE_*` 四项与 `ZHIXUE_UPDATE_SIGNER_SHA256`，否则 Release 产物未签名、更新渠道在 Release 包中显示为停用。
3. **QQ 原生登录与首次绑定**：需要移动端授权回调与会话兑换接口；当前登录页只保留邮箱登录与网页授权入口说明。
4. **在线支付与商城下单**：微信/支付宝需要后端下发 App 支付参数；商城当前服务端关闭下单，客户端可查看已有订单。
5. **智慧树完整日志契约**：`/course/zhihuishu/tasks/{id}` 的完整日志字段仍待确认，当前按执行消息去重展示。
6. **智慧职教完成邮件实际送达**：客户端已按 `email_notify` 开关提交，送达结果需联调核对。
7. **学习通单账户代签与后台自动签到**：首版验收清单中的两项能力后端未提供，客户端仅有前台监控与本人提交。

### 需真实账号或测试环境验证

- 17 项功能中凡涉及写操作的部分（注册、找回密码、选课与任务创建、签到提交、兑换与支付、账号修改、邀请奖励、反馈提交、商城下单）均需测试账号与测试活动，详见[功能验收报告](./知学Android_0.2.0_功能验收报告.md)。
- 真机验收（Android 8.0+）尚未执行：登录、余额对照、五个学习入口返回栈、公告展开、断网重试、退出登录。
- 覆盖安装：同证书 0.1.13 → 0.2.0 的覆盖安装与设置文件保留已在模拟器完成（见第四节）；登录态、课程快照与任务回执的跨版本保留仍需真实账号样本。
- 更新通道 U01–U22：需服务端返回可更新与无更新两种数据，并准备同签名的两个版本做真实覆盖升级。

## 八、下一阶段任务

| 顺序 | 任务 | 完成条件 |
| --- | --- | --- |
| 1 | 真机验收 0.2.0 体验包 | 按[功能验收报告](./知学Android_0.2.0_功能验收报告.md)第 01–17 项记录入口、状态、返回与证据 |
| 2 | 用测试账号联调写操作 | 创建任务、签到、兑换、反馈、邀请奖励在测试环境跑通并记录成功与失败分支 |
| 3 | 服务端更新接口与签名配置 | 匿名查询放通、提供两个同签名版本，完成 U01–U22 与覆盖升级 |
| 4 | 智慧树日志与智慧职教邮件 | 与服务端确认字段契约并补充实际送达核对 |
| 5 | 发布候选包 | 全模块单测、设备测试、Lint、Release 签名构建，留存版本、证书指纹与 APK 摘要 |

## 九、接手复测命令
从项目根目录运行 [build-android.ps1](./build-android.ps1) 可自动处理中文路径与本地工具链；单独执行 Gradle 时使用 JDK 17、Android SDK 35，并在英文路径或临时盘符下运行。

```powershell
# 两套源码编译
.\gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin

# 全模块单测与 Lint（离线模式要求依赖已缓存）
.\gradlew.bat --offline --rerun-tasks testDebugUnitTest
.\gradlew.bat lintDebug

# 项目根目录运行，包含 assembleDebug、全模块 testDebugUnitTest 与 lintDebug
.\build-android.ps1

# 设备测试：先启动模拟器或连接真机
.\gradlew.bat :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest

# 发布构建（需先配置签名输入）
.\gradlew.bat :app:assembleRelease :app:bundleRelease
```

后续每轮在此追加日期、基线提交、变更范围、实跑命令、报告与产物版本、剩余阻塞。验收项仅在对应操作实际通过后更新状态。

## 十、12 月 14 日独立核验 7 个问题的修复与复测

基线为提交 `ba30e12`（原 `e84cf61` 加全部模块迁移工作已入库），问题来源见[独立核验报告](./知学Android_0.2.0_独立核验报告_20261214.md)。核验用例保存在 `verification/0.2.0/`，**不参与默认测试套件**；需要时复制到 `app/src/androidTest/kotlin/asia/iceleo/study/ui/` 重新构建设备测试包并单独运行（原因见下文“核验类不进入默认套件”）。

### 修复前后逐条对照

| # | 场景 | 修复前实际表现 | 根因 | 修复后结果 |
| --- | --- | --- | --- | --- |
| 1 | 签到请求已发出后断网 | 返回 `OFFLINE`，同一活动立即重发，共 2 次写请求 | [StudyApi](./core/data/src/main/kotlin/asia/iceleo/study/data/StudyApi.kt) 只在课程任务上记录“已发送”，签到发送后断网被当作未发送 | 传输层记录请求体是否已写出。发送后失败统一映射为新增的 `UNCONFIRMED_WRITE`，进入待核实并阻止重发。`offlineAfterBodyWasSentBlocksRetry` 通过，写入 1 次 |
| 2 | 跨活动签到防重 | A 未确认后提交 B 成功，再点 A 又发出第 3 次请求 | [LearningState](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt) 只保留最近一次提交，B 覆盖了 A 的待核实状态 | 按“页面 + 课程 + 活动 + 活动标识”保存待核实记录（`pendingAttendance`），B 不覆盖 A；活动行内提供“已核对记录，允许重新提交”。`blocksAAfterUnconfirmedAThenB` 通过，累计写入 2 次 |
| 3 | 智慧职教已签核对 | 刷新同一 `signId` 得到 `myStatus=1` 后仍保留待确认提示 | [LearningRecords](./core/data/src/main/kotlin/asia/iceleo/study/data/LearningRecords.kt) 对已签条目清空提交目标，核对逻辑靠目标匹配，无法识别已签 | 条目新增只读 `activityKey`（智慧职教为 `signId`，学习通为活动标识），核对按活动标识匹配；已签后清除提示并继续禁用提交。`icveSignedResultReconcilesUnconfirmedSubmission` 通过 |
| 4 | 同课再次创建失败后旧任务入口消失 | 402 后用 R 点处理，返回课程页旧任务按钮消失 | [StudyViewModel](./app/src/main/kotlin/asia/iceleo/study/ui/StudyViewModel.kt) 只保留“本次尝试”状态，失败即覆盖上次成功编号 | 新增 `confirmedTaskIds`，与本次尝试分开保存；失败、进入钱包、返回及重启后仍显示“打开上次创建的任务”；解除失败时恢复该编号。`confirmedCourseLinkSurvivesSecondRejection` 通过 |
| 5 | 服务端成功、本地写回失败 | 重建状态后只剩待核实，无法直接打开真实编号 | [CourseTaskRepository](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt) 吞掉写回异常，编号只存在于内存且重启丢失 | 写库失败时登记“待持久化编号”，`restore()` 先重试确认写库，失败时仍按已知编号呈现为已确认；不再要求用户错误确认“未创建”。`confirmationWriteFailureSurvivesViewModelRecreation` 通过 |
| 6 | 强制更新状态随重建丢失 | 重建 ViewModel 后自动检查 0 次且不阻断，手动检查才恢复 | [UpdateViewModel](./app/src/main/kotlin/asia/iceleo/study/ui/update/UpdateViewModel.kt) 只持久化下载记录，未保存强制策略，重建后先被 24 小时节流拦截 | 强制策略按服务端周期持久化（含有效期），重建后先恢复强更阻断再执行普通节流；撤回、过期、版本已升级或策略失效时自动清除，普通检查失败不会误锁。`requiredOfferIsRestoredBeforeAutomaticThrottle` 通过 |
| 7 | Room v1 待核实行失去防重 | v1 中 `taskId` 为 NULL 的行迁到 v2 后可再次预留 | [StudyDatabase](./core/database/src/main/kotlin/asia/iceleo/study/database/StudyDatabase.kt) 迁移只加默认值为 0 的列 | 迁移按旧语义回填 `pending = 1 WHERE taskId IS NULL`，有编号的行保持已确认。`v1NullReceiptRemainsBlockedAfterMigration` 通过 |

第 8 项旧会话失效保护保持通过：`staleSessionExpiryDoesNotLogOutCurrentUser` 断言当前会话对象未被替换。

### 同时补齐的相邻缺口

- **日志去重**：[TaskLogLoader](./feature/task/src/main/kotlin/asia/iceleo/study/ui/TaskLogLoader.kt) 追加分页时按“尾部与来页前缀的重叠”去重，内容相同但确实发生多次的事件仍保留；分页游标不前进时停止补读，避免重复请求同一页。新增 5 项单测。
- **进度停滞提示**：[TaskDetailViewModel](./feature/task/src/main/kotlin/asia/iceleo/study/ui/TaskDetailViewModel.kt) 分开记录“最近查询时间”与“进度最后变化时间”，连续 2 分钟无变化时详情页提示停滞，并保留刷新、日志与结束确认入口。新增 4 项单测。当服务端持续返回 `running 2/129` 时，页面显示“进度已 N 分钟没有变化”，同时展示最近查询时间。
- **刷新不再清空列表**：课程目录与工作台任务刷新时保留已加载内容，只在首次加载显示骨架屏；工作台用独立 `dashboardRefreshing` 驱动下拉刷新指示，刷新失败仍显示旧数据与来源错误。
- **签到入口**：待核实活动在列表内直接提供解除入口，未确认结果不再只能通过提示条处理。
- **强更策略落盘**：冒烟测试发现更新核验类运行后应用仍显示模拟强制更新弹窗。原因是策略写入使用 `apply()`，异步落盘可能晚于测试清理；改为 `commit()` 先落盘、再公开状态。清理模拟器应用数据后重新验证：核验类通过且无残留，应用冷启动回到正常登录页。
- **强更策略判定抽成纯函数**：新增 `storedRequiredPolicy` / `readRequiredPolicy`，把“必填、未安装、未过期、元数据可解析”的判定从 ViewModel 移出并由 6 项单测覆盖（有效、到窗口边界失效、已安装或更新、可选不记忆、损坏数据、间隔上下限）。撤回（服务端返回无更新）沿用检查成功后清除策略的路径。
- **界面适配实机抽查**：在模拟器上以 `uiautomator` 取控件坐标操作，记录注册页、找回密码页、150% 字体、320dp 窄屏、横屏滚动与动画关闭共 12 张截图（`.android-toolchain/ui-20261214/`）。窄屏与横屏下表单逐项可滚动到提交按钮，150% 字体无截断，三项动画缩放关闭后应用正常渲染且进程存活。

### 复测证据（2026-12-14）

| 检查 | 命令 | 结果 |
| --- | --- | --- |
| 全量 JVM 单测 | `gradle --rerun-tasks testDebugUnitTest` | 12-14 白天 **158 项通过**（原 143 + 日志去重 5 + 停滞 4 + 强更策略 6），0 失败；晚代码审查后再增至 **165 项**，见第十一节 |
| 原有设备测试（不含两个核验类） | `adb -s emulator-5554 shell am instrument -w <runner>` | **OK (52 tests)**（原 51 + 迁移用例新增 1），`.android-toolchain/final-suite-20261214.txt` |
| 业务核验类（独立运行） | `-e class asia.iceleo.study.ui.IndependentReviewTest` | **OK (7 tests)**，`.android-toolchain/final-independent-review-20261214.txt` |
| 更新核验类（独立运行） | `-e class asia.iceleo.study.ui.IndependentUpdateReviewTest` | **OK (1 test)**，`.android-toolchain/final-independent-update-20261214.txt` |
| 测试环境 | Android 15（API 35）x86_64 模拟器 `emulator-5554` | 全部命令显式指定 `-s emulator-5554`；同期用户手机 `c3991423` 在线，未对其执行任何安装或测试 |

核验类首次运行结果为 `Tests run: 7, Failures: 1`（`blocksAAfterUnconfirmedAThenB` 超时）。排查发现成功提交被误留在待核实集合，导致提示条一直显示未确认状态；修正为仅“进行中或结果不明”的提交进入待核实集合后通过。该过程说明核验用例确实覆盖了本轮新增的状态模型。

### 核验类不进入默认套件

`IndependentReviewTest` 与 `IndependentUpdateReviewTest` 保留在 `verification/0.2.0/`，需要时复制到 `app/src/androidTest/kotlin/asia/iceleo/study/ui/` 重新构建设备测试包并单独运行，运行后移除。原因是更新核验类会安装进程级 HTTPS 处理器且不会移除：同一进程里后续的界面测试会启动 `MainActivity`，其回到前台的更新检查会被模拟响应命中，从而把测试用的强制更新策略写入应用偏好。

该现象在合并运行时复现过：全部 60 项一起运行后，模拟器上的应用残留 `requiredPolicy`，冷启动弹出“更新至 fixture”的强制更新弹窗。分离运行后默认套件不再残留，应用冷启动回到正常登录页。这也解释了为何核验报告要求这两个类“独立存放，不参与默认测试”。

## 十一、12 月 14 日晚全量代码审查

通读全部主源码（59 个文件、约 10,650 行）与测试源码，配合静态扫描、构建、单测、设备测试和模拟器操作复核。完整报告见[代码审查报告](./知学Android_0.2.0_代码审查报告_20261214.md)。

### 修复的 3 个缺陷

| # | 位置 | 问题 | 修复 |
| --- | --- | --- | --- |
| 1 | `LearningState.reconcileAttendance` / `LearningStore` | 学习通“课程/班级待签”与“群聊”两份列表的活动标识可能重号；群聊已签会误清课程活动的未确认提交 | 核对增加来源范围参数，只有同一列表的已签记录才生效。新增 6 项单测（`AttendanceReconcileTest`） |
| 2 | `CourseTaskRepository.start` | 服务端已返回任务编号但本地 `confirm` 写库失败时，再次创建同课程任务会被误报“任务未确认” | 创建前先重试未落盘的确认；仍失败时明确报 `RECEIPT_STORAGE` 且不发送创建请求。`CourseTaskRepositoryTest` 增至 7 项 |
| 3 | `AccountServicesApi.submitFeedback` | 附件校验用 `require` 抛 `IllegalArgumentException`，而视图模型只捕获 `StudyApiException`，异常会终止协程 | 改为 `StudyApiException`（拒绝/内容过大），界面按普通失败提示。更新 `AccountServicesApiTest` 断言 |

### 复核后保持的结论

- 会话身份比对、签到防重（发送后断网、跨活动、刷新竞争）、任务回执分离与写库恢复、强制更新策略恢复、Room v1 迁移均保持通过。
- 会话与课程缓存加密、禁止明文 HTTP、关闭备份、日志敏感信息替换、密码夹复制清理均确认存在且生效。
- 本轮记录为设计观察、未改代码的项目：原生 POST 的 401 分类依赖服务端错误码或英文旧提示；账户服务页刷新时旧内容短暂被 Loading 覆盖；找回密码冷却时间存的是运行时刻；进程内“待持久化编号”不跨进程且历史页仍缺“关联已有任务”入口；学习通活动标识在缺少 `activeId` 时回退到截止时间；日志游标不前进且返回非空时判为非法响应；Release 仍未签名、未安装运行。

### 复测证据

| 检查 | 结果 |
| --- | --- |
| JVM 单测（强制重跑） | **165 项通过**，0 失败 |
| 设备测试（默认套件，`emulator-5554`） | **OK (52 tests)**，`.android-toolchain/review-suite-20261214.txt` |
| 核验类（隔离运行） | **OK (7 tests)**、**OK (1 test)** |
| Lint | 0 错误，24 条警告 |
| Debug APK | `0.2.0 (15)`，12,190,138 字节，SHA-256 `142b38ddf41211ca0d78e499c79ffe907f067f444c5c4e07cd3c2ec8e06d16a6`；冷启动 1860 毫秒无崩溃 |

### 本轮新增或修改的测试文件

- 新增 `feature/learning/src/test/kotlin/asia/iceleo/study/ui/AttendanceReconcileTest.kt`（6 项）。
- `core/data` 的 `CourseTaskRepositoryTest` 增加 1 项写库失败场景。
- `core/data` 的 `AccountServicesApiTest` 更新附件校验断言。
