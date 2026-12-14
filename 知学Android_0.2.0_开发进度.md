# 知学 Android 0.2.0 开发进度

更新于 2026 年 12 月 13 日 22:10，时间按北京时间记录。对应[方案 C 与首版验收矩阵](./知学Android_0.2.0_架构与界面升级方案.md) · [功能验收报告](./知学Android_0.2.0_功能验收报告.md) · [安卓开发文档](./安卓开发文档.md)。

**当前状态：0.2.0 主应用与设备测试源码已恢复编译，Debug 包 `0.2.0 (15)` 已生成并在 Android 15 模拟器完成安装、冷启动、深浅色、大字体与横屏抽查，并以 0.1.13 为样本完成同证书覆盖安装。JVM 单测 143 项、设备测试 51 项全部通过，Lint 无错误；Release APK 与 AAB 在未配置签名的情况下通过 R8 构建。**

剩余工作集中在真实账号与测试环境联调、服务端更新接口、正式签名与真机验收。本文档记录本轮全部改动、实测证据与遗留项，接手时按第六、七节执行。

## 一、版本与工作区

| 项目 | 2026-12-13 22:10 核对结果 |
| --- | --- |
| Git 基线 | 分支 `codex/android-0.1.13`，跟踪 `origin/codex/android-0.1.13`，HEAD 仍为 `e84cf61`。全部迁移工作与用户原有改动留在工作区，本轮未提交、未推送 |
| 开发版本 | [app 构建配置](./app/build.gradle.kts)：`asia.iceleo.study`，`0.2.0`，versionCode 15，minSdk 26，compileSdk/targetSdk 35 |
| 变更保护 | 未执行 `git reset --hard`、`git clean`，未从旧提交覆盖代码，未提交密钥或本地配置。原应用内更新、构建、签名与 CI 配置均保留 |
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
| Lint（全模块） | `gradle lintDebug` | **0 错误，21 条警告**（均为依赖版本建议、`toUri` KTX 建议、备份规则与 ExifInterface 提示） |
| Debug 包 | `gradle :app:assembleDebug` | `app-debug.apk`，`0.2.0 (15)`，12,173,754 字节，SHA-256 `11d5465370673e11915728289d3adea9e11604963409744fecab955d319b5c16` |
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
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` | `0.2.0 (15)` | 已在模拟器安装并启动；可直接分发体验 |
| 设备测试 APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | — | 配合 `connectedDebugAndroidTest` 使用 |
| Release APK | `app/build/outputs/apk/release/app-release-unsigned.apk` | `0.2.0 (15)` | 未签名，未安装验证 |
| Release AAB | `app/build/outputs/bundle/release/app-release.aab` | `0.2.0 (15)` | 未签名，待正式签名后上传 |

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
