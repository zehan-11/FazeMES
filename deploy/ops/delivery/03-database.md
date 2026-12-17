# 数据库初始化脚本

独立环境通过 `deploy/ops/prepare.py` 校验本机数据库身份，先准备 FazeMES 系统表和业务基础数据，再按下列顺序初始化。首次使用按[启动说明](02-start.md)运行即可。四份 SQL 均附在交付包里，单独执行它们无法建立完整业务库。

| 顺序 | 文件 | 实际用途 |
|---|---|---|
| 1 | [schema.sql](../schema.sql) | 创建以下 10 张运维表 |
| 2 | [menu.sql](../menu.sql) | 在已存在的 /infra 下注册运维菜单与操作权限，预留 981600–981606 |
| 3 | [services.sql](../services.sql) | 登记 5 个启用目标及 3 个未接入目标。只保存目标引用 |
| 4 | [alerts.sql](../alerts.sql) | 缺失时添加 10 项规则，保留已配置阈值与事件历史 |

## 表与证据的对应关系

所有表都带有 `infra_ops_` 前缀。

| 表名后缀 | 保存内容 | 复核方式 |
|---|---|---|
| metric_snapshot、database_snapshot | 主机、JVM 和连接池的原始及分钟观测 | 用样本时间对照实时卡片与趋势点 |
| service、service_check | 目标注册和每次探测 | 查询故障期间的状态与原因 |
| api_statistics | 方法、路由及分钟统计 | 按窗口求和，核对慢请求和错误分类 |
| alert_rule、alert_checkpoint、alert_event | 规则、消费进度、事件状态与恢复时间线 | 对照连续正常次数和规则快照 |
| diagnosis、report | 诊断事实及结果、带摘要的历史报告 | 由本人账号回看，导出文件再次验证 |

已有独立库升级前先确认实例、角色及菜单编号。仓库的 `lab.ps1 migrate` 会补齐初始化数据和独立观察员授权，不适用于共享数据库。云端联调由 A、B 核对既有表、租户和权限后另行迁移。

## 只读核对

在已连接独立库的 MySQL 客户端中执行。以下查询只读取表名及分组数量。

```sql
SELECT table_name FROM information_schema.tables
WHERE table_schema = DATABASE() AND LEFT(table_name, 10) = 'infra_ops_'
ORDER BY table_name;
SELECT state, COUNT(*) AS events FROM infra_ops_alert_event
WHERE tenant_id = 1 AND instance_id = 'ops-local-01' GROUP BY state;
```
