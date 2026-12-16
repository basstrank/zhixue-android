# 知学 Android 应用内更新验收记录

- 记录日期：2026-12-16（Asia/Shanghai）
- 工程目录：`C:\Users\huanghao\Documents\ChatGPT\知学开发`
- 分支 / HEAD：`codex/android-0.1.13`；验收时基线 HEAD `ba30e1263b0ead853af2ec9bab1695952d988dff`，验收后已按用户要求提交并同步到 GitHub（见第 11 节）。
- 发布目标：`0.2.1 (16)`，Android `self` 渠道，全量、非强制
- 验收结论：**通过**。正式签名的 Release APK 已发布；公网 15→16 的应用内更新全链路（发现、下载、校验、系统安装、冷启动、数据保留）已实际验证；16 无更新；受保护接口匿名访问保持 401。未触发回滚。

## 1. 发布结果与下载验收

### 1.1 正式发布记录

`app_releases` 发布前为 0 行。公网下载、哈希、包名和签名验证通过后才写入该记录；插入时使用 `NOT EXISTS` 保护，执行后表内仅此 1 行：

| 字段 | 值 |
| --- | --- |
| `id` | `1` |
| `platform` / `channel` | `android` / `self` |
| `version_code` / `version_name` | `16` / `0.2.1` |
| `status` | `published` |
| `rollout_percent` | `100` |
| `min_supported_version_code` | `0`（发布前无旧记录；不提高最低支持版本，`force=false`） |
| `file_path` | `android/zhixue-0.2.1-16.apk` |
| `file_size` | `1910586` |
| `sha256` | `ab1d10974c6adb3a2a3bc9e5b5bed27a5a1454ee553385704c44ae8550b851ed` |
| `apk_signature_sha256` | `8856e9b0a607a7997c959a7b42d81244e71d493eb019a0732cbb1bde48442a41` |
| `changelog` | `修复应用内更新检查反馈与下载恢复问题，优化更新稳定性。` |
| `published_at` | `2026-12-16 14:29:02.829942+08` |

- 真实下载地址：<https://study.iceleo.asia/download/android/zhixue-0.2.1-16.apk>
- 服务端文件：`/www/wwwroot/zhixue-download/android/zhixue-0.2.1-16.apk`，`root:www`、`0644`，所在目录 `0755`。
- 对外只发布签名 Release APK；未构建或发布 AAB。

### 1.2 发布 APK

| 项目 | 值 |
| --- | --- |
| 本地正式包 | `C:\Users\huanghao\Documents\ChatGPT\知学开发\.android-toolchain\release-20261216\zhixue-release-0.2.1-16.apk` |
| 同内容构建产物 | `app\build\outputs\apk\release\app-release.apk` |
| 包名 | `asia.iceleo.study` |
| 版本 | `versionCode=16`、`versionName=0.2.1` |
| SDK | `minSdk=26`、`targetSdk=35` |
| 大小 / SHA-256 | `1910586` bytes / `ab1d10974c6adb3a2a3bc9e5b5bed27a5a1454ee553385704c44ae8550b851ed` |
| 签名 | APK Signature Scheme v2 有效；公钥证书 `CN=ZhixueAndroidRelease, O=Zhixue, C=CN`；RSA 4096 |
| 关键权限 | `android.permission.REQUEST_INSTALL_PACKAGES`（安装更新由系统安装器确认） |
| 下载文件复核 | 从公网 URL 重新下载后 SHA-256、包名、版本、证书指纹与正式包一致 |

### 1.3 同签名 15 测试基线（未发布）

| 项目 | 值 |
| --- | --- |
| 文件 | `.android-toolchain\release-20261216\zhixue-release-0.2.0-15-test.apk` |
| 包名 / 版本 | `asia.iceleo.study` / `versionCode=15`、`versionName=0.2.0` |
| 大小 / SHA-256 | `1910586` bytes / `dbe661d7d1def279ee3e529c86da93bd8d55b059b38bf14a5ad6dac0d2afb846` |
| 签名 | 与正式包相同证书（`8856…2a41`），v2 有效 |
| 说明 | 使用最终源码、仅将版本临时设为 15/0.2.0 构建的同签名测试基线；不写入 `app_releases`、不上传服务器、不对外发布。发布前无历史正式 15 包可复用。 |

### 1.4 公网下载与权限探针

在写入 `app_releases` 之前已验证：

- `GET` / `HEAD`：HTTP 200，`Content-Type: application/vnd.android.package-archive`，`Content-Length: 1910586`，`X-Content-Type-Options: nosniff`，`Accept-Ranges: bytes`。
- 匿名下载 SHA-256 与 `ab1d…51ed` 一致；`apksigner` 验证通过；`aapt` 显示包名 `asia.iceleo.study`、`versionCode=16`、`versionName=0.2.1`。
- `POST` → 403，`PUT` → 403；目录 `/download/android/` → 403；不存在的 APK → 404。
- Nginx 仅新增静态位置 `location ^~ /download/android/`（`alias /www/wwwroot/zhixue-download/android/`、关闭目录列举、仅允许 `GET`/`HEAD`、设置 APK MIME 与 `nosniff`）。
- Nginx 配置备份：`/www/server/panel/vhost/nginx/study.iceleo.asia.conf.bak-release-20261216`（修改前 SHA-256 `c4edde2ed2c694b82881b1bf71d703228a7369604d508ca8c18562696d867fe1`）；修改后 `nginx -t` 通过并已 reload。

## 2. 本轮变更清单

| 文件 | 变更 |
| --- | --- |
| `app/src/main/kotlin/asia/iceleo/study/ui/update/UpdateViewModel.kt` | 修复自动检查进行中手动点击反馈丢失；修复恢复下载状态查询悬挂期间的手动反馈丢失；`shouldShowRestoredDownload` 明确“下载中优先于旧稍后提醒、已完成/失败仍受稍后提醒约束、手动检查绕过稍后提醒”；开始下载写入下载记录时清除旧 `snoozeUntil`；为手动反馈和恢复下载查询增加内部测试注入点。 |
| `app/src/test/kotlin/asia/iceleo/study/ui/update/UpdateRetryTest.kt` | 新增 `aStaleSnoozeDoesNotHideAnInProgressDownloadButStillDefersReadyUnlessManual`，覆盖恢复下载与稍后提醒决策。 |
| `app/src/androidTest/kotlin/asia/iceleo/study/ui/update/UpdateViewModelRegressionTest.kt` | 新增 3 项设备回归：自动检查中手动点击无更新反馈、失败反馈、稍后提醒下载恢复查询期间的手动点击不被丢弃。 |
| `verification/0.2.0/IndependentUpdateReviewTest.kt` | 强更与节流独立测试的夹具改为基于实际安装版本 `installedCode + 1`，不再写死 16。 |
| `app/build.gradle.kts` | 版本升至 `16` / `0.2.1`；正式更新指纹仅写入 Release，Debug 保持空串；发布打包任务增加签名输入与受信任指纹完整性校验。 |
| `.github/workflows/android.yml` | 移除无密钥环境无法执行的 `assembleRelease`/`bundleRelease`；改为 `compileReleaseKotlin` + `lintRelease` 的无签名编译/Lint 检查；CI 不引入任何签名密钥。 |
| `local.properties` | 仅保存本地公开发布配置（keystore 路径、alias、公钥证书 SHA-256），不保存口令；该文件已被 `.gitignore` 忽略。 |
| 本验收记录 | 新增。 |

关键代码位置：

- `UpdateViewModel.kt:41-46`：恢复下载显示决策纯函数。
- `UpdateViewModel.kt:108`：检查进行中记录待处理手动反馈。
- `UpdateViewModel.kt:132-135`：`readDownloadStatus` 返回后再次消费手动反馈，再进入决策（协同复核问题①）。
- `UpdateViewModel.kt:228`：开始下载记录提交时移除旧 `snoozeUntil`。
- `app/build.gradle.kts:32-50`：正式发布签名/指纹校验及 `packageRelease`/`packageReleaseBundle` 挂接（协同复核问题②的另一半）。
- `.github/workflows/android.yml:26-29`：无密钥 CI 的 release 编译与 Lint（协同复核问题②）。

保留未改动的行为：原有匿名 `/api/v1/app/update` 401 修复、失败短退避（5/10/20/30 分钟上限）、强制更新策略、严格 200 响应校验、HTTPS 主机/路径限制、APK 大小/SHA-256/包名/版本/签名一致性校验；服务端鉴权代码未修改。

## 3. 正式发布配置核对

- Release：
  - `versionCode = 16`、`versionName = "0.2.1"`。
  - 正式受信任指纹：`8856e9b0a607a7997c959a7b42d81244e71d493eb019a0732cbb1bde48442a41`。
  - 实际生成的 Release `BuildConfig.UPDATE_SIGNER_SHA256` 为该指纹，`DEBUG=false`。
- Debug：
  - 实际生成的 Debug `BuildConfig.UPDATE_SIGNER_SHA256` 为空串，`DEBUG=true`；本地 Debug 更新仍以已安装 Debug 证书为锚点，不受正式指纹影响。
- 签名输入：
  - `local.properties` 仅含 `zhixue.release.storeFile`、`zhixue.release.keyAlias`、`zhixue.update.signerSha256` 三项公开配置。
  - 构建 Release 时从私有 `signing-credentials.json` 读取口令，仅注入进程环境变量（`ZHIXUE_RELEASE_STORE_FILE`、`ZHIXUE_RELEASE_STORE_PASSWORD`、`ZHIXUE_RELEASE_KEY_ALIAS`、`ZHIXUE_RELEASE_KEY_PASSWORD`、`ZHIXUE_UPDATE_SIGNER_SHA256`）后执行打包；口令未写入仓库、本记录或 CI。
  - 打包时 `validateZhixueReleaseSigning` 实际执行并通过；缺少任意签名输入或受信任指纹时 `packageRelease`/`packageReleaseBundle` 会失败。
- CI：
  - `.github/workflows/android.yml` 不含任何 `secrets.*` 或签名材料；无密钥环境执行 `testDebugUnitTest`、`lintDebug`、Debug/测试包构建，以及 `compileReleaseKotlin`、`lintRelease`，不执行正式打包。
  - 本地以“无签名口令环境 + 当前 `local.properties` 公开配置”执行 `:app:compileReleaseKotlin :app:lintRelease`，成功；正式打包仍只通过本地安全凭据执行。

## 4. 验证记录

### 4.1 自动化测试与静态检查

| 检查 | 结果 |
| --- | --- |
| JVM 单元测试（`build-android.ps1`，最终代码） | **182 / 0 failures / 0 errors / 0 skipped**；更新相关 `UpdateApiTest` 6、`UpdatePolicyTest` 6、`UpdateRetryTest` 15。 |
| Debug Lint | **0 Error / 0 Fatal / 22 Warning**（11 `GradleDependency`、8 `UseKtx`、2 `ApplySharedPref`、1 `DataExtractionRules`），均为非阻塞告警。 |
| Debug + AndroidTest 编译 | `:app:assembleDebug`、`:app:assembleDebugAndroidTest` 成功。 |
| 设备回归 `UpdateViewModelRegressionTest` | **3/3 通过**：自动检查中手动无更新反馈、自动检查中手动失败反馈、稍后提醒恢复下载查询期间手动点击不被丢弃。 |
| 设备测试 `UpdatePackageTest` | **1/1 通过**。 |
| 独立强更测试 `IndependentUpdateReviewTest` | **1/1 通过**（独立进程、进程内 URL handler；夹具按当前安装版本动态生成下一版本，非写死 16）。 |
| 无签名 CI 等价检查 | `:app:compileReleaseKotlin :app:lintRelease` 成功。 |
| Release 签名校验任务 | 实际签名打包时 `validateZhixueReleaseSigning` 执行并通过。 |
| Release 构建 | 正式 16 与测试 15 基线均构建成功；正式包 SHA-256、包名、版本、v2 签名、证书指纹经 `apksigner`/`aapt` 复核。 |

说明：GitHub Actions 本次未在线运行（本次为直接推送分支，未创建 PR，也未手动触发 `workflow_dispatch`）；已在本机执行与 workflow 等价的无密钥 release 编译与 Lint 命令。本地 AndroidTest 使用独立测试 APK 运行；未改动的既有历史设备测试未在本轮重复执行。

### 4.2 发布前同签名覆盖安装（普通隔离模拟器）

模拟器：独立 AVD `ZhixueApi35`（Android 15 / API 35，x86_64，userdebug）；验收阶段未操作物理手机，验收后的手机安装见第 10 节。

1. 安装正式签名 15 基线；冷启动进入登录页，更新检查成功（当时服务端尚无发布记录），应用写入 `installedCode=15`、`installId`、`lastSuccessAt`。
2. 在应用数据目录写入保留标记文件 `retention-marker.txt`（内容 `retain-15-to-16`），记录启动后的 `installId`。
3. 执行 `adb install -r` 覆盖安装正式签名 16 包（与 15 同包名、同证书）；安装成功，`versionCode=16`、`versionName=0.2.1`。
4. 在升级后、启动前读取：保留标记仍在，`installId`、`app_update` 偏好仍在。
5. 冷启动 16：启动成功，无崩溃；`installedCode` 更新为 16，`installId` 保持一致，无更新弹窗（发布前预期）。

证据：`.android-toolchain\release-20261216\evidence\`（`prerelease-v15-launch.png`、`prerelease-v16-coldstart.png`、`prerelease-after-upgrade-prefs.xml`、`prerelease-v16-after-launch-prefs.xml` 等）。

### 4.3 公网端到端更新（全新数据状态隔离模拟器）

模拟器：独立 AVD `ZhixueApi35` 执行 `-wipe-data` 冷启动后的全新数据状态（无既有应用、无既有更新偏好）。仅测试模拟器做了网络环境适配，详见第 5 节。

1. **安装同签名 15 并发现更新**：安装正式 15 基线并冷启动，出现更新对话框；界面文本为 `知学 0.2.1`、`下载大小约 1.8 MB`、更新日志及 `稍后` / `立即更新`；`app_update` 事件记录 `check`、`available`，`installedCode=15`。  
   截图：`.android-toolchain\release-20261216\evidence-public\01-v15-update-dialog.png`。
2. **数据保留标记**：创建 `files/retention-marker.txt`（`retain-15-public-16`），保存 `installId` 及升级前偏好。  
   截图/记录：`02-v15-before-download-prefs.xml`、`02-v15-marker.txt`。
3. **下载与校验**：点击 `立即更新`。在首次网络切换期间下载曾中断，`DownloadManager` 自动重试；最终状态成功（下载表 `status=200`，`current_bytes=total_bytes=1910586`），应用进入“安装包已校验”并显示 `安装更新`。  
   应用暂存文件：`/data/data/asia.iceleo.study/files/updates/16-ab1d10974c6adb3a2a3bc9e5b5bed27a5a1454ee553385704c44ae8550b851ed.apk`；抽出复核大小 `1910586`、SHA-256 `ab1d…51ed`、v2 签名与正式证书一致、包名/版本正确。事件记录 `download_start`、`download_ok`。  
   截图：`04-v15-ready.png`；证据 APK：`staged-release-16-from-app.apk`；偏好：`05-v15-ready-prefs.xml`。
4. **系统安装器**：点击 `安装更新`，应用按其文案引导打开系统“安装未知应用”授权页；允许 `Allow from this source` 后返回，再次点击 `安装更新`，系统安装器显示 `知学`、`Do you want to update this app?`，点击 `UPDATE` 后显示 `App installed.`。  
   截图/XML：`06-after-install-tap.*`、`07-allow-from-source.*`、`09-system-installer.*`、`10-after-update.*`。
5. **升级结果与数据保留**：安装后、启动前 `dumpsys package` 显示 `versionCode=16`、`versionName=0.2.1`；标记文件仍存在，`app_update` 仍保留 `installId`、`download`、事件列表（新增 `install_click`）；随后冷启动 16 后事件新增 `install_ok`（fromCode 15, toCode 16）和 `check`（fromCode 16）。  
   证据：`10-after-update.xml`、`11-v16-coldstart.xml`、`11-v16-prefs.xml`。
6. **16 冷启动与无更新**：`am force-stop` 后冷启动成功，界面仅显示登录页（`登录知学` 等），无任何更新弹窗；`installedCode=16`，`lastSuccessAt` 更新，`installId` 保持不变；崩溃缓冲区为空。  
   截图：`11-v16-coldstart.png`。
7. **服务端验收**：v15 返回更新、v16 返回无更新；受保护接口匿名 401；详见 4.4。公网下载、校验与覆盖安装的完整链路在发布后实际完成。

### 4.4 服务端接口、下载与鉴权

请求示例（以 UUID 作为 `installId`）：

```
GET https://study.iceleo.asia/api/v1/app/update?platform=android&channel=self&versionCode=15&installId=<uuid>
```

| 检查 | 结果 |
| --- | --- |
| `versionCode=15` | HTTP 200；`update_available=true`、`force=false`；`latest.versionCode=16`、`versionName=0.2.1`、`sizeBytes=1910586`、`sha256=ab1d…51ed`、`downloadUrl=https://study.iceleo.asia/download/android/zhixue-0.2.1-16.apk`、`minSupportedVersionCode=0`；`policy.checkIntervalHours=24`。 |
| `versionCode=16` | HTTP 200；`update_available=false`、`force=false`、`latest=null`。 |
| `versionCode=14`（补充） | HTTP 200；`update_available=true`、`force=false`。 |
| 匿名受保护接口 | `/api/v1/points/balance`、`/api/v1/user/profile`、`/api/v1/orders` 均 HTTP 401。 |
| 应用健康（服务器本机） | `http://127.0.0.1:8001/health` 返回 `{"status":"ok","db":"ok","cleanup_task":"alive","schema":"ok"}`。 |

### 4.5 公网端到端过程中观察到的异常（如实记录）

- 新数据 AVD 的虚拟 DNS `10.0.2.3` 初始不响应；首次自动检查失败并记录 `checkFailures=1`。为测试模拟器指定 `-dns-server 223.5.5.5,8.8.8.8`、关闭 Private DNS 模式并重启后，重新安装同签名 15，首次检查即成功。该失败是模拟器网络环境问题，不是应用逻辑错误。
- Android 15 的 DownloadManager 作业要求网络具备 `VALIDATED`；本机网络无法完成 Google HTTPS 探测，网络初始为 `PARTIAL_CONNECTIVITY`，下载作业显示 unsatisfied（下载一直为 pending）。仅在测试模拟器上将 captive portal 探测 URL 指向可访问的 `https://connectivitycheck.gstatic.com/generate_204` 并切换一次飞行模式触发重新校验后，网络变为 `VALIDATED`，下载开始。
- 触发网络校验的切换导致首轮下载在 `1,834,586 / 1,910,586` 字节时出现 TLS 中断；DownloadManager 随后自动重试成功（`numfailed=1`，最终 `status=200`），应用完成校验并进入 READY。生产 URL 的独立下载与哈希/签名复核均正常。
- 以上均为测试模拟器环境处理，未改动应用包、服务端鉴权、生产域名、生产 Nginx 的证书/信任设置；最终验证使用的是真实公网生产 URL。

## 5. 测试环境与未执行的本地 HTTPS 模拟

- 按用户 2026-12-16 补充验收策略：在隔离模拟器配置本地 HTTPS 遇到阻塞后，不再改写系统信任库或真实域名；使用既有/新增自动化测试验证代码，在普通隔离模拟器完成同签名 15→16 覆盖安装、冷启动和数据保留，发布后在全新数据状态模拟器上直接走公网更新完成全链路验证。
- 因上述策略，**未执行**一个完整“本地 HTTPS 假服务器 + 官方 Release 15 基线”的隔离 E2E 链路；自动化的“发现/手动反馈/稍后提醒与恢复下载/强制更新/节流/下载状态”通过注入的测试响应与可控下载状态完成，下载/校验/安装的真实网络链路通过正式公网发布完成。该偏差已如实记录，不伪造为本地网络 E2E 成功。
- 本轮未修改模拟器系统镜像或系统 CA 信任库；测试模拟器仅使用了公开 DNS 启动参数、关闭 Private DNS 模式及 captive portal 连通性探测 URL 调整来通过 Android 网络有效性校验。未在 CI 或知学服务器上放置任何签名私钥或口令材料。
- 验收阶段所有设备操作仅针对隔离 AVD `ZhixueApi35`；验收后应用户明确要求，将正式 0.2.1 安装到物理手机 `c3991423`，见第 10 节。

## 6. 正式密钥与证书保管（不含口令）

| 项目 | 位置 / 值 |
| --- | --- |
| 正式 keystore（PKCS12） | `C:\Users\huanghao\.zhixue-release\zhixue-release-20261216.p12` |
| 公钥证书（DER） | `C:\Users\huanghao\.zhixue-release\zhixue-release-20261216.cer` |
| 凭据文件（含口令，本文不记录内容） | `C:\Users\huanghao\.zhixue-release\signing-credentials.json` |
| 备份目录 | `C:\Users\huanghao\.zhixue-release-backup-20261216\`（含上述三文件） |
| keystore alias | `zhixue-release` |
| 证书主体 | `CN=ZhixueAndroidRelease, O=Zhixue, C=CN` |
| 公钥证书 SHA-256 指纹 | `8856e9b0a607a7997c959a7b42d81244e71d493eb019a0732cbb1bde48442a41` |

- 主目录与备份目录 ACL 均为 `NT AUTHORITY\SYSTEM` 与当前用户 `MACBOOK-PRO\huanghao` 完全控制。
- 主、备三文件 SHA-256 已核对一致；公钥 `.cer` 文件哈希与证书 SHA-256 指纹一致。
- 本轮未重新生成或覆盖正式密钥；仅使用该套密钥签名 Release 16 与本地测试 15 基线。
- 公开指纹仅用于发布包受信任锚点；口令未出现在项目源码、`local.properties`、CI、服务器、截图或本记录中。仓库内未发现 `.jks`/`.keystore`/`.p12`/`signing-credentials.json` 等私钥材料。

## 7. 回滚方法（本轮未触发）

本轮仅新增静态下载位置与 1 条 `app_releases` 记录，未改动应用容器、服务端鉴权或后端代码。若需回滚：

1. **撤销发布记录**（在 `shuake-easy-learning-db` 的 `main_db` 执行；该行是发布前空表唯一新增行）：
   ```sql
   DELETE FROM app_releases
   WHERE id = 1 AND platform = 'android' AND channel = 'self' AND version_code = 16;
   ```
   验证 `app_releases` 中不再存在该版本，`versionCode=15` 返回 `update_available=false`。
2. **下线 APK（彻底回滚时）**：
   ```bash
   rm -f /www/wwwroot/zhixue-download/android/zhixue-0.2.1-16.apk
   ```
   或保留文件用于审计，仅执行第 1 步即可停止新的更新发现。
3. **移除静态下载入口（彻底回滚 Nginx 改动时）**：
   ```bash
   cp -a /www/server/panel/vhost/nginx/study.iceleo.asia.conf.bak-release-20261216 \
     /www/server/panel/vhost/nginx/study.iceleo.asia.conf
   /www/server/nginx/sbin/nginx -t && /www/server/nginx/sbin/nginx -s reload
   ```
   备份文件为修改前原始配置（SHA-256 `c4edde2ed2c694b82881b1bf71d703228a7369604d508ca8c18562696d867fe1`），恢复后 `/download/android/` 静态位置消失。
4. **回滚后复核**：确认 `versionCode=15` 的更新查询为 `update_available=false`、`versionCode=16` 仍为 `false`、受保护接口仍为 401、Nginx `nginx -t` 通过。无需回滚镜像；本轮未修改镜像。

## 8. 未解决项与说明

- 无阻塞性未解决缺陷，正式发布保持在线。
- GitHub Actions 未在线执行：本次为直接推送分支，未创建 PR，也未手动触发 `workflow_dispatch`；本机等价的无密钥 release 编译与 Lint 已通过。下一次 PR 会按更新后的 `.github/workflows/android.yml` 运行。
- 未搭建本地 HTTPS 假服务器完成 Release 15→16 的本地网络 E2E（按补充策略停止）；以自动化测试验证代码、以公网生产端点完成同签名 15→16 的真实全链路验证。
- 同签名 15 基线是本轮本地构建的测试包，不是历史已发布 APK；发布前无旧正式记录，服务端当前只发布了 16。
- 清理/后续注意：`local.properties` 与 `.android-toolchain` 为本地忽略文件；正式密钥仅在私有目录及本地备份，需继续按密钥材料保护，切勿提交到 Git 或上传 CI。

## 9. 证据索引

- 发布包与测试基线：
  - `.android-toolchain/release-20261216/zhixue-release-0.2.1-16.apk`
  - `.android-toolchain/release-20261216/zhixue-release-0.2.0-15-test.apk`
- 主站发布与部署文档：`知学Android_主站发布与部署文档_20261216.md`
- 验收后手机安装证据：`.android-toolchain/release-20261216/evidence-phone/zhixue-release-0.2.1-16-installed-on-phone.apk`（从实体手机拉取，SHA-256 与正式包一致）
- 发布前覆盖安装证据：`.android-toolchain/release-20261216/evidence/`
- 公网端到端证据：`.android-toolchain/release-20261216/evidence-public/`
  - `01-v15-update-dialog.png`：同签名 15 发现 0.2.1 的更新对话框
  - `04-v15-ready.png`：下载完成、哈希/签名/包名/版本校验通过，显示“安装更新”
  - `09-system-installer.png`：系统安装器“Do you want to update this app?”
  - `10-after-update.png`：系统提示“App installed.”
  - `11-v16-coldstart.png`：16 冷启动仅登录页，无更新弹窗
  - `staged-release-16-from-app.apk`：应用从公网下载并校验后的暂存 APK（SHA-256 `ab1d…51ed`）
  - `v15-update-dialog.xml`、`v15-ready.xml`、`10-after-update.xml`、`11-v16-coldstart.xml`：对应 UI 文本快照
  - `02-v15-before-download-prefs.xml`、`05-v15-ready-prefs.xml`、`11-v16-prefs.xml`：升级前/校验后/升级后应用偏好
- 测试与检查结果：`app/build/test-results/testDebugUnitTest/`、`app/build/reports/lint-results-debug.html`。

## 10. 附记：验收后实体手机安装（2026-12-16 14:53）

验收完成后，用户明确要求把新 APK 安装到已连接的 Xiaomi `22127RK46C`（Android 15、arm64-v8a，ADB 序列号 `c3991423`）。

- 手机原本安装的是 debug 签名 `0.2.0 (15)`，证书为 Android Debug（SHA-256 `97207c3bf7ad6b35401cf773e0860b6803027074e559b16992f6178eba473422`），与正式包（`8856…2a41`）签名不同，Android 无法直接覆盖。
- 用户明确选择“卸载旧版，安装正式 0.2.1 (16)”，并确认接受旧版应用内本地数据被清除。
- 执行结果：卸载旧版成功；安装正式 APK 成功。手机 `dumpsys package` 显示 `versionCode=16`、`versionName=0.2.1`、`firstInstallTime`/`lastUpdateTime=2026-12-16 14:53:10`，flags 不含 `DEBUGGABLE`。
- 从手机拉取的 base APK SHA-256 为 `ab1d10974c6adb3a2a3bc9e5b5bed27a5a1454ee553385704c44ae8550b851ed`、大小 `1910586`，签名证书为 `CN=ZhixueAndroidRelease, O=Zhixue, C=CN`、指纹 `8856e9b0a607a7997c959a7b42d81244e71d493eb019a0732cbb1bde48442a41`，与正式发布包完全一致。
- 这是验收之后的用户另行授权操作，不属于发布验收时的设备操作；手机旧版 debug 数据按用户选择被清除，需要重新登录。

## 11. Git 同步与主站部署文档

- 验收完成后，按用户要求将本轮代码、测试与文档提交到 `codex/android-0.1.13`，并推送到 `origin`（`https://github.com/basstrank/zhixue-android.git`，私有仓库）。
- 主站发布与部署详细文档：`知学Android_主站发布与部署文档_20261216.md`。
- 本次推送不包含正式签名密钥、`signing-credentials.json`、`local.properties`、`.android-toolchain` 下的本地构建/证据产物或 APK 二进制；这些只保留在本机私有目录或已发布到主站。
- 推送目标为当前工作分支 `codex/android-0.1.13`；未合并或推送到 `main`。

---

**最终状态：正式发布完成且公网 15→16 验收通过；未执行回滚。验收后已按用户要求将正式 0.2.1 安装到其手机，并将本轮代码与文档同步到 GitHub 的 `codex/android-0.1.13` 分支。**
