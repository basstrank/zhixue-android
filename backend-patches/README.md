# 知学主站补丁

`feedback-replies.patch` 应用到知学主站后端源码根目录。反馈列表会返回用户自己的回复正文，截图继续由详情接口提供。管理员写回复时在同一事务里锁定对应反馈行，确保并发回复不会互相覆盖。

Android 0.2.3 兼容当前仍只返回回复条数的列表接口，并按需读取反馈详情。服务端并发修复随主站部署生效。

## 刷课完成消息通知（2026-12-25 主站已部署）

`notifications-20261225.patch` 应用到主站后端源码根目录（`patch -p1 < notifications-20261225.patch`）。新增内容：

- `app/services/notifications.py`：通知存储（postgres / sqlite 双后端）、`user_notifications` 与 `user_push_tokens` 建表、刷课任务完成检测、客户端上报二次校验。
- `app/services/push.py`：推送 provider 注册表，未配置时 `dispatch()` 返回 0，不影响业务。
- `app/api/v1/notifications.py`：挂载于 `/api/v1/notifications`，含列表、上报、已读、全部已读、推送 token 注册与注销。
- `app/config.py`：新增 `PUSH_PROVIDER`（默认 `none`）与 FCM / 华为 / 小米 / OPPO / vivo 凭据字段。
- `app/main.py`：注册通知路由。
- `tests/unit/test_notifications.py`：pytest 单测。

唯一约束 `(user_id, kind, source, task_id)` 保证同一任务只生成一条通知。早期 SQLite 隔离验证覆盖服务层 38 项和接口层 24 项。发布前使用当前支付版镜像和临时 PostgreSQL 15 复验了历史已读、新任务提醒、未完成和签到排除、并发去重、跨账号隔离、已读同步和令牌接口。

**历史数据仅初始化一次。** 切换应用前，在同一事务内执行补丁的 PostgreSQL 建表语句和 `notifications-history-20261225.sql`。以 2026-12-25 22:35:41（北京时间）的数据库快照为界，将 319 条已完成的课程任务导入为已读，保留原完成时间。切换后复查未读、重复、遗漏均为 0。运行中和之后新完成的任务按正常同步流程处理。后续发版不重复执行初始化。

**0.2.4 复审修复。** 22:54 主站更新了通知服务。任务缺少课程名时先显示通用提醒，补齐名称仍使用原消息，保持已读和已提醒状态。隔离 PostgreSQL 验证了缺名场景、并发去重、分页和授权范围。复审版基于前一通知镜像构建，保留支付和积分修复，未重新初始化历史数据。回滚时先恢复上一通知镜像及对应源码。

Android 0.2.4 按登录会话隔离本地缓存。重新登录后，仅在主站返回相同的全局消息 ID 时继承已提醒标记。列表根据原始记录数翻页，补全课程名失败不阻塞收件箱。

**投递范围。** 当前 `PUSH_PROVIDER=none`。Android 在前台约每分钟同步一次，后台通过 WorkManager 按 15 分钟周期请求，系统可能延迟调度。远程推送还需实现发送服务、客户端令牌注册与接收、任务完成事件触发。仅填写配置无法保证应用关闭后及时到达。
