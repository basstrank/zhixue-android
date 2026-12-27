# 学习周报接口

Android 0.2.15（30）配套主站 FastAPI 接口。依赖已有 PostgreSQL 账本、课程任务表和完成消息表。无需数据库迁移，也不涉及学习节点。

## 接入

1. 复制本目录的 `weekly_report.py` 到主站后端的 `app/api/v1/weekly_report.py`。
2. 在 `app/api/v1/points.py` 末尾添加以下两行，仅注册一次。

```python
from app.api.v1.weekly_report import router as weekly_router
router.include_router(weekly_router)
```

3. 先在独立环境构建镜像并运行回归，再按主站发布流程更新应用。若要回退，恢复原应用镜像和对应源码。无需回写或清理账变。

## 数据与验收

`GET /api/v1/points/weekly?start=2026-12-28` 使用现有知学登录凭据。服务端只从会话读取用户标识。日期使用北京时间，必须为 2000 年 1 月 3 日及之后的周一，不接受未来日期。返回 `start`、`end`、连续七天的 `days`、去重的 `courses` 和无法可靠归类的任务数 `unidentified`。不返回任务原文、日志、账户标识或流水备注。响应禁止缓存。

周报使用同一只读事务。按北京时间将负数流水逐日汇总，金额以十进制字符串返回。以课程任务的起止、更新时间、扣款和完成消息为依据。无法逐门归属的批次和同名歧义单独计数。历史任务未保存范围时沿用任务完成状态，无法还原平台的整课证明。

`test_weekly.py` 面向一次性 PostgreSQL 测试库。将测试容器与独立数据库置于同一无外网网络命名空间，数据库主机设为 `127.0.0.1`，库名设为 `weekly_30_fixture`，仅使用临时测试配置。挂载测试脚本，在后端根目录以 `PYTHONPATH=.` 执行 `python /tmp/test_weekly.py`。覆盖匿名拒绝、跨年周界、501 笔小额扣款、正数入账、课程去重、跨周状态、批量和范围任务、跨账号隔离及空周。脚本会向测试库写入合成数据。
