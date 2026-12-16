# 知学 Android 0.2.0 代码审查报告

2026 年 12 月 14 日晚，北京时间。对应[开发进度](./知学Android_0.2.0_开发进度.md) · [独立核验报告](./知学Android_0.2.0_独立核验报告_20261214.md) · [功能验收报告](./知学Android_0.2.0_功能验收报告.md)。

## 一、审查范围与结论

通读全部 59 个主源码文件（约 10,650 行）、30 个测试文件；以静态扫描（非空断言、`require/check`、吞异常、全局作用域、明文 HTTP、日志输出、`remember` 键、协程与同步块）辅助查找风险点，并用实际构建、单测、设备测试和模拟器操作复核。

**结论：代码可编译、可测试、可安装运行，未发现阻断性问题。** 本轮定位并修复 3 个真实缺陷（2 个中等、1 个低-中），其余为设计观察与外部依赖，记录在第四节。上一轮的 7 个核验问题修复仍然全部通过（隔离类 7 项、更新类 1 项）。

## 二、已修复的缺陷

### 1. 签到核对可能被另一份列表的已签记录误触发（中等）

| 项 | 内容 |
| --- | --- |
| 位置 | [LearningState.reconcileAttendance](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt)、[LearningStore](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningStore.kt) |
| 现象 | 学习通的“课程/班级待签到”与“群聊签到”是两份独立列表，都可能提供活动标识（`activityKey`）。核对只按活动标识匹配，未区分提交属于哪份列表；若群聊活动与课程活动标识相同，群聊刷新到已签会把课程活动的未确认提交误清掉，用户会以为可以重新提交。 |
| 修复 | `reconcileAttendance` 增加 `chat` 参数（`true` 群聊 / `false` 课程与班级 / `null` 不区分），调用点按列表来源传入；只有与提交来源一致的已签记录才能清除待核实状态。 |
| 验证 | 新增 [AttendanceReconcileTest](./feature/learning/src/test/kotlin/asia/iceleo/study/ui/AttendanceReconcileTest.kt) 6 项：群聊已签不清除课程提交、群聊已签清除群聊提交、另一列表同标识不生效、无关已签不影响、智慧职教按 `signId` 清除、未签记录不清除。 |

### 2. 回执写库失败后再次创建同一课程任务会误报“任务未确认”（中等）

| 项 | 内容 |
| --- | --- |
| 位置 | [CourseTaskRepository.start](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt) |
| 现象 | 服务端已返回任务编号、但本地 `confirm` 写库失败时，记录中保留的是待核实标记。用户再点“开始学习任务”时，`reserve` 发现待核实标记仍在而返回 false，界面弹出“暂未确认任务是否创建，请先查看任务记录”——但任务其实已经创建并在界面上显示过。 |
| 修复 | `start` 先重试尚未落盘的确认；重试成功后正常预留并创建新任务；重试仍失败时抛出 `RECEIPT_STORAGE`（明确是保存问题），且不发送创建请求，避免重复创建。 |
| 验证 | [CourseTaskRepositoryTest](./core/data/src/test/kotlin/asia/iceleo/study/data/CourseTaskRepositoryTest.kt) 新增用例：确认写库失败 → 编号仍可见 → 再次创建被拒绝且服务器只收到 1 次请求（错误为 `RECEIPT_STORAGE` 而非“未确认”）→ 写库恢复后可正常创建第二个任务。该测试共 7 项。 |

### 3. 反馈附件的校验异常可能让协程崩溃（低-中）

| 项 | 内容 |
| --- | --- |
| 位置 | [AccountServicesApi.submitFeedback](./core/data/src/main/kotlin/asia/iceleo/study/data/AccountServicesApi.kt) |
| 现象 | 附件数量、类型、大小或文本长度不合格时用 `require` 抛出 `IllegalArgumentException`；`FeedbackViewModel.submit` 只捕获 `StudyApiException`，该异常会终止视图模型协程并可能导致应用崩溃。界面正常路径不会触发，但属于“校验失败触发崩溃”的错误形态。 |
| 修复 | 改为抛出 `StudyApiException`：文本/类型问题用 `REJECTED`，数量或大小超限用 `REQUEST_TOO_LARGE`；界面按普通失败提示，不再崩溃。 |
| 验证 | 更新 `AccountServicesApiTest` 中“超限或被拒绝附件在发送前被拦截”的断言为 `StudyApiException`，并确认服务器收到 0 次请求。 |

## 三、复核后保持通过的既有行为

- 会话身份：过期回调只对发起请求的会话生效；切换账号后旧响应不会退出新账号（`staleSessionExpiryDoesNotLogOutCurrentUser`）。
- 签到防重：发送后断网进入“结果未确认”；跨活动提交互不影响；提交结果不被刷新清除（`IndependentReviewTest` 7 项）。
- 任务回执：上次成功编号与本次尝试分离；写库失败可找回；Room v1 迁移回填待核实。
- 强制更新：重建视图模型后恢复强更阻断；策略过期、已安装、可选更新、损坏数据均不会锁应用（6 项单测）。
- 数据安全：会话与课程缓存加密（Keystore AES-GCM + AAD 绑定令牌摘要）；明文 HTTP 被禁用；会话文件备份被关闭；日志中的令牌、Cookie、密码形态内容被替换为提示；密码夹复制 30 秒后清理并标记为敏感内容。

## 四、观察与建议（本轮未改代码）

| 级别 | 位置 | 观察 | 建议 |
| --- | --- | --- | --- |
| 低 | [StudyApi.request](./core/data/src/main/kotlin/asia/iceleo/study/data/StudyApi.kt) | 原生接口的 POST 返回 401 时，只有响应体带已知错误码或英文旧提示才判定为知学会话过期，否则按普通拒绝处理。若知学服务对该场景返回中文 401 且无错误码，界面会提示“请求未被接受”而不是回到登录页。 | 与后端确认所有受保护接口 401 的响应结构；如统一为 `AUTH_TOKEN_EXPIRED` 则无需改动。 |
| 低 | [AccountServicesScreen.serviceState](./feature/account/src/main/kotlin/asia/iceleo/study/ui/AccountServicesScreen.kt) | 账户服务页（商城、邀请、反馈历史）手动刷新时，新请求先把状态置为 Loading，旧内容会短暂消失。任务与课程列表已改为保留旧数据。 | 若要求一致体验，可改为保留旧值并显示刷新指示。 |
| 低 | [AccountAccessScreen](./feature/account/src/main/kotlin/asia/iceleo/study/ui/AccountAccessScreen.kt) | 找回密码的重发冷却时间用 `SystemClock.elapsedRealtime()` 存入 `rememberSaveable`。设备重启后恢复的界面可能显示异常长的冷却时间（正常使用极难触发）。 | 可将冷却截止时间改为“剩余秒数”并随保存状态递减。 |
| 观察 | [CourseTaskRepository](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt) | “待持久化编号”登记是进程内内存表，不跨进程。进程被杀后只能显示待核实，且历史页仍没有“在任务记录中找到任务并关联”的按钮（此前交接已记为后续项）。 | 需要产品确认关联入口后补充界面；服务端有任务列表可核对。 |
| 观察 | [LearningRecords.readChaoxingPendingAttendance](./core/data/src/main/kotlin/asia/iceleo/study/data/LearningRecords.kt) | 学习通活动标识在缺少 `activeId/activityId` 时退回到截止时间 `deadline`，仅作兜底。 | 若知学服务能提供稳定的活动 ID 字段，替换该兜底值可减少同课程同类型活动的标识冲突。 |
| 观察 | [DashboardTasks.readDashboardTaskLogs](./core/data/src/main/kotlin/asia/iceleo/study/data/DashboardTasks.kt) | 服务端返回非空日志但游标不前进时判为非法响应并提示“无法识别的数据”。 | 与后端确认游标语义（末条编号/序号）；若存在合法的“游标不变”场景需调整判定。 |
| 发布 | [app/build.gradle.kts](./app/build.gradle.kts) | Release 开启 R8 与资源压缩，构建通过；但没有签名输入，产物未签名、未安装运行。 | 发布前提供正式证书与 `ZHIXUE_UPDATE_SIGNER_SHA256`，并做一次 Release 安装冒烟。 |
| 外部 | 更新、支付、QQ、平台代签 | 更新接口匿名 401、缺少 App 支付参数、QQ 移动授权、学习通代签与后台签到等均依赖服务端。 | 见[开发进度](./知学Android_0.2.0_开发进度.md)第七节。 |

## 五、验证记录（2026-12-14 晚）

| 检查 | 命令 | 结果 |
| --- | --- | --- |
| 全量 JVM 单测（强制重跑） | `gradle --rerun-tasks testDebugUnitTest` | **165 项通过**（原 158 + 签到核对 6 + 回执写库 1），0 失败 |
| 编译与打包 | `gradle :app:assembleDebug :app:assembleDebugAndroidTest` | 通过 |
| Lint | `gradle lintDebug` | **0 错误**，24 条警告（依赖版本与规范建议） |
| 设备测试（默认套件，API 35 模拟器） | `adb -s emulator-5554 shell am instrument -w <runner>` | **OK (52 tests)** |
| 业务核验类（隔离） | `-e class asia.iceleo.study.ui.IndependentReviewTest` | **OK (7 tests)** |
| 更新核验类（隔离） | `-e class asia.iceleo.study.ui.IndependentUpdateReviewTest` | **OK (1 test)** |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` | `0.2.0 (15)`，12,190,138 字节，SHA-256 `142b38ddf41211ca0d78e499c79ffe907f067f444c5c4e07cd3c2ec8e06d16a6` |
| 启动 | `adb -s emulator-5554 shell am start -W` | 冷启动 1860 毫秒，登录页正常，无崩溃 |

设备测试与核验类均显式指定模拟器序列号；本轮没有向用户手机安装或测试。

## 六、剩余工作

- 真实账号、测试活动与测试环境的业务写入联调（注册、找回密码、任务创建、签到、兑换、反馈、邀请、账号修改、商城下单）。
- 更新接口匿名可读、正式签名与更新指纹、U01–U22 真实覆盖升级。
- 服务端确认智慧树完整日志字段、智慧职教完成邮件送达、学习通代签与后台自动签到接口。
- 真机验收与 Release 包安装冒烟。
