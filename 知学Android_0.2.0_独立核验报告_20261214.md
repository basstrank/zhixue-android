# 知学 Android 0.2.0 独立核验报告

2026 年 12 月 14 日 · 北京时间 · `codex/android-0.1.13` · HEAD `e84cf61` 加本地未提交工作区

**建议保留为内部体验版，暂缓首版验收和正式分发。** 当前源码可以完整构建，原有 194 项自动化测试全部复现通过。另选 8 个有针对性的异常场景，各运行两次，均为 1 项通过、7 项未满足预期。优先处理签到防重、任务回执恢复与强制更新。补充场景专门针对高风险分支，不能用它们的失败率估算产品完成度。

核验依据包括[交接提示词](./知学Android_0.2.0_Agent接手提示词.md)、[方案 C](./知学Android_0.2.0_架构与界面升级方案.md)、[首版功能验收清单](./知学%20Android%20首版功能验收清单.docx)、[原开发进度](./知学Android_0.2.0_开发进度.md)与[原功能验收报告](./知学Android_0.2.0_功能验收报告.md)。工作区有多批未提交改动，以下评估针对当前交付物，无法仅凭 Git 区分每位 Agent 的个人贡献。

## 1. 哪些交付已复现

| 交付 | 本次独立核验结果 |
| --- | --- |
| 架构与编译 | 核对 [10 个 Gradle 模块](./settings.gradle.kts)，复制并逐字节校验 111 个构建输入文件。空构建目录、离线、禁用构建缓存，840 个任务实际执行，耗时 3 分 47 秒。主应用、设备测试包、Debug APK、R8 Release APK 和 AAB 均构建成功 |
| 入口与状态管理 | Hilt 宿主已接入，登录入口已移除旧 Factory，学习通签到参数已更新。工作台调用[新的任务详情路由](./app/src/main/kotlin/asia/iceleo/study/ui/StudyApp.kt#L383)，会话失效已按原会话对象比对，Room v2 与外观 DataStore 已接入 |
| JVM 单测 | 数据层 130、任务详情 6、应用 7，共 143 项通过。14 个套件，0 失败、0 错误、0 跳过 |
| 原设备测试 | 全新 Android 15、API 35、x86_64 模拟器运行重建的测试 APK，51 项全部通过，用时 82.153 秒。本地记录 `.android-toolchain/review-20261214/device-suite.txt` |
| Lint | 10 个模块离线复测 0 错误、13 条警告、7 条信息。本地旧 XML 合计 22 条警告，含 9 条依赖版本建议。旧报告写作 21 条，建议按实际 XML 统计并注明联网条件 |
| Debug APK | 本地 `app/build/outputs/apk/debug/app-debug.apk` 为 `asia.iceleo.study`、`0.2.0 (15)`，12,173,754 字节。Android Debug 证书验签通过。本次重建文件与原包逐字节一致，SHA-256 为 `11d5465370673e11915728289d3adea9e11604963409744fecab955d319b5c16` |
| 启动与覆盖安装 | 新装冷启动 2522 毫秒，界面树可见邮箱、密码、登录、注册与找回密码。用桌面同签名 0.1.13（14）和模拟的旧偏好 `settings/appearance=DARK` 覆盖升级，0.2.0 冷启动 1771 毫秒，确认 DataStore 保存 `DARK`。未验证真实登录态、课程快照和线上任务迁移 |
| 更新与发布 | 匿名 GET 使用 Android、自建渠道、版本码 15 和随机安装 ID，仍返回 HTTP 401，没有版本数据。无法据此定位拦截层。Debug 可使用已安装证书检查更新，Release 指纹为空。Release APK 验签失败，AAB 无签名条目 |

## 2. 新增核验用例

原项目测试先完整运行，随后只向独立副本加入两个设备测试类。业务写入全部由本地模拟连接接收。表内请求次数仅代表客户端发出的模拟请求，不代表生产平台已重复签到或扣费。

| 优先级 | 场景与实测结果 | 定位及修复验收条件 |
| --- | --- | --- |
| P0 | **签到请求已发出后断网**。请求体已写完，读取响应时断网，返回 `OFFLINE`。同一活动可立即再发，记录到 2 次写请求 | [StudyApi.kt](./core/data/src/main/kotlin/asia/iceleo/study/data/StudyApi.kt#L512) 和 [LearningState.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt#L45)。区分发送前失败与发出后结果不明。后者应先核实，同一活动不得再次发出 |
| P0 | **跨活动签到防重**。A 返回 503，立刻再点 A 能被拦住。B 成功后再点 A，却发出了第 3 次请求 | [LearningStore.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningStore.kt#L180) 只保留最近一次提交。按会话、平台、课程和活动保存待核实结果，操作 B 后 A 仍应受保护 |
| P1 | **智慧职教已签状态冲突**。提交结果不明，刷新同一 `signId` 得到 `myStatus=1`，仍保留待核实提示 | [LearningRecords.kt](./core/data/src/main/kotlin/asia/iceleo/study/data/LearningRecords.kt#L232) 令已签条目的操作目标为空，[核对逻辑](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/LearningState.kt#L64) 又依赖这个目标。保留只读活动标识，确认已签后移除矛盾提示，继续禁用提交 |
| P1 | **同课再次创建失败后旧任务入口消失**。首次成功保存 `old-id`，第二次返回 402。处理余额不足后 Room 仍存旧编号，但课程页对应状态为 null | [StudyViewModel.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyViewModel.kt#L267) 与 [CourseTaskControls.kt](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/CourseTaskControls.kt#L140)。将上次成功编号与本次操作状态分开，失败、跳转钱包及返回后仍能直接打开旧任务 |
| P1 | **服务端成功、本地写回失败**。模拟确认写库异常，内存显示成功。重建 ViewModel 后只恢复为待核实，无法直接恢复真实编号 | [CourseTaskRepository.kt](./core/data/src/main/kotlin/asia/iceleo/study/data/CourseTaskRepository.kt#L65) 捕获写回失败，[历史入口](./app/src/main/kotlin/asia/iceleo/study/ui/StudyApp.kt#L363) 仅能打开任务或确认未创建。保留防重，增加保存失败提示、重试与核对后关联已创建任务的入口。不得要求用户错误确认“未创建” |
| P1 · 更新发布前 | **强制更新状态随 ViewModel 重建丢失**。模拟服务端要求升级至版本码 16、周期 24 小时。首次有强制弹窗，重建后自动请求 0 次且没有阻断，手动检查才重新出现 | [UpdateViewModel.kt](./app/src/main/kotlin/asia/iceleo/study/ui/update/UpdateViewModel.kt#L71) 在检查时保存时间，仅恢复已有下载。下次启动应先恢复有效强制策略或重新核实，再执行普通检查节流。实测范围为同进程内重建 ViewModel，完整杀进程与真实服务端联调仍待测 |
| P2 · 开发版迁移 | **Room v1 待核实行失去防重**。`taskId=NULL` 迁至 v2 后可再次预留相同课程 | [StudyDatabase.kt](./core/database/src/main/kotlin/asia/iceleo/study/database/StudyDatabase.kt#L85) 只加默认值为 0 的列。按旧行含义回填并分别测空编号与有编号。Git 基线 0.1.13 未使用 Room，此项只影响已有 v1 数据的开发安装 |
| 通过 | **旧会话过期**。当前会话已激活，传入旧会话对象触发过期回调，当前账号仍处于登录状态 | [StudyViewModel.kt](./app/src/main/kotlin/asia/iceleo/study/ui/StudyViewModel.kt#L163) 的身份保护在该用例有效。测试没有覆盖所有页面的并发切换 |

原有[签到并发测试](./app/src/androidTest/kotlin/asia/iceleo/study/ui/StudyViewModelRegressionTest.kt#L185)在断言后才放行延迟刷新，建议等刷新结束后再次断言。原有[数据库迁移测试](./app/src/androidTest/kotlin/asia/iceleo/study/ui/DatabaseMigrationTest.kt#L48)只写入非空任务编号。

## 3. 仍需补验的范围

以下为代码检查或缺少证据的项目，未计入上面 7 个失败用例。

- **学习任务**　[状态查询](./feature/task/src/main/kotlin/asia/iceleo/study/ui/TaskDetailViewModel.kt#L69)已支持前台轮询、错误提示和手动刷新。连续收到 `running 2/129` 时没有按最后一次进度变化时间提醒用户。[日志加载器](./feature/task/src/main/kotlin/asia/iceleo/study/ui/TaskLogLoader.kt#L63)直接拼接增量页，需用重叠游标数据验证去重。智慧树完整日志、智慧职教完成邮件实际送达和三平台授权需测试环境联调。
- **界面与架构**　登录页大字体和横屏截图能支持局部走查。横屏首屏只显示部分登录按钮，需实际滚动核验。任务与课程刷新时仍会切回 Loading，账户设置页仍有直接创建 API 的路径。现有证据不足以判定全部界面、无障碍与分层迁移均完成。
- **首版验收**　原报告将 13 项归为已有实现，部分仍有差距。需补验 QQ 登录回调与首次绑定、网页版教程原文、学习通单账户代签及后台自动签到、在线支付、商城开放时下单。学习通[现有页签](./feature/learning/src/main/kotlin/asia/iceleo/study/ui/ChaoxingAttendanceWorkspace.kt#L29)包含群聊与前台活动监控。未从生产服务端核对缺失能力的接口可用性。
- **更新**　[待安装状态下手动检查](./app/src/main/kotlin/asia/iceleo/study/ui/update/UpdateViewModel.kt#L51)会直接展示旧包，需补测服务器撤回版本和新修复包的情况。待安装状态点“稍后”也未写入 24 小时提醒时间。现有 4 项元数据单测和 1 项 APK 设备测试未覆盖完整 U01–U22。建议先修复强制更新重开场景，解决匿名查询及正式签名，再测试同签名下载、校验、安装和撤回。
- **交接与发布**　新模块、测试及文档仍有未跟踪文件。仅检出 Git HEAD 无法获得新版。当前 [CI](./.github/workflows/android.yml#L24)构建设备测试包，尚未执行模拟器测试或核验正式签名。Debug 覆盖成功只证明现有调试证书兼容。

## 4. 复现与交接

仓库保留了[业务核验测试](./verification/0.2.0/IndependentReviewTest.kt)与[更新核验测试](./verification/0.2.0/IndependentUpdateReviewTest.kt)。这两个类独立存放，不参与默认测试。原始核验证据包和日志保留在本机 `.android-toolchain/review-20261214/`。

1. 在独立测试副本中先运行原有 `testDebugUnitTest`、`lintDebug`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest`、`:app:assembleRelease` 和 `:app:bundleRelease`。启动隔离模拟器，运行原 51 项设备测试。
2. 将 `verification/0.2.0/` 中的两个 Kotlin 文件复制到测试副本的 `app/src/androidTest/kotlin/asia/iceleo/study/ui/`，重建设备测试 APK 并安装。下列两个类分开启动。更新用例使用进程内模拟 HTTPS 响应，只能在隔离测试进程运行。将 `$serial` 设为测试模拟器的序列号。
3. 查看测试输出末尾的失败数和断言。即使仪器测试报告失败，ADB 命令也可能返回零。若实现改用新的状态结构，请按表中行为调整断言，并保留对发送次数和页面可达性的验证。

```powershell
adb -s $serial shell am instrument -w -e class asia.iceleo.study.ui.IndependentReviewTest asia.iceleo.study.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell am instrument -w -e class asia.iceleo.study.ui.IndependentUpdateReviewTest asia.iceleo.study.test/androidx.test.runner.AndroidJUnitRunner
```

本次未使用真实账号写入业务、未安装到用户手机、未修改服务器、未提交或推送 Git。建议先复跑签到和任务回执反例，再做真机联调与正式发布验收。
