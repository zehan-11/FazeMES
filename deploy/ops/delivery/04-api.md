# 接口文档

以下 20 个接口使用统一前缀 `/admin-api/infra/ops`。浏览器经 5186 代理访问，独立后端在 48086。复用平台的登录会话、`Authorization` 和 `tenant-id` 请求头。当前租户、登录租户和运维租户必须一致。

除文件下载外，检查 HTTP 状态和外层业务码 `code`。成功为 0，响应数据在 `data` 内。400 表示参数错误，401 表示尚未登录，403 表示权限不足，助手限流返回 429。HTTP 200 仍可能携带业务失败。时间戳按毫秒传输，耗时按毫秒、内存按字节、比率按百分数表示。

权限统一加 `infra:ops:` 前缀。所有行都需要 `monitor`，表中仅列附加项。下文「助手权限」为 `agent`、`alert`、`log` 和 `performance` 四项。

## 监控、日志和性能

| 方法 | 路径 | 附加权限 | 输入与返回 |
|---|---|---|---|
| GET | `/bootstrap` | 无 | 实例、依赖、运维表和账号权限检查 |
| GET | `/monitor` | 无 | `instanceId`、`now`、`sample`、`services`。首次采样前 sample 可能缺失 |
| GET | `/history` | 无 | `metric=cpu&range=15m`，返回起止时间、步长和 `points`，缺样保留空值 |
| POST | `/logs/search` | log | JSON 条件，返回 rows、total、until、archives、partial、skipped |
| POST | `/logs/export` | log | 使用同样的筛选条件，至多导出最近 1000 条脱敏记录 |
| GET | `/performance` | performance | `range=30m`，可同时指定 `method=GET`、`route=/admin-api/mes/dashboard/production`。返回 summary、ranking、trend、resources |

监控可选 15m、30m、1h、6h、24h、7d，性能用前四档。监控指标包括 `cpu processCpu memory disk heap heapUsed nonHeapUsed threads blocked deadlocked gcDelta gcTimeDelta connections poolUsage waiting sqlCount sqlErrors redisMemory redisClients redisHitRate`。

日志支持 category、level、instance、traceId、route、keyword、source、archive、from、to、pageNo、pageSize。source 取 active、archive 或 all。traceId 需 32 位小写十六进制，archive 只能从返回的文件名选。页码从 1 起，每页最多 100 条，partial 为真时需缩小范围或按完整追踪号搜索。

```json
{"category":"error","level":"WARN","keyword":"ServiceException","source":"all","pageNo":1,"pageSize":20}
```

## 告警与助手

| 方法 | 路径 | 附加权限 | 输入与返回 |
|---|---|---|---|
| GET | `/alerts` | alert | `history=false&page=1` 返回活动事件，history=true 查看恢复历史，每页 20 条 |
| GET | `/alerts/detail` | alert | `id` 为事件编号，返回事件、观测、规则快照、步骤和关联诊断 |
| POST | `/alerts/acknowledge` | alert | 查询参数 id，空对象请求体。确认未恢复事件，重复提交保留第一次确认时间 |
| GET | `/alerts/rules` | alert、rule | 启用规则和参数 |
| POST | `/alerts/rules` | alert、rule | 查询参数为规则 id，JSON 含 threshold、seconds、failures、recoveries、minimum。活动事件关联的规则不能修改 |
| POST | `/agent/ask` | 助手权限 | question 最多 280 字符。可指定 alertId 或 followUpTo，返回 id、evidence、result |
| GET | `/agent/recent` | 助手权限 | 本人在当前租户和实例最近 20 条记录 |
| GET | `/agent/detail` | 助手权限 | id 为本人诊断编号，包含原始证据和模型状态 |

```json
{"question":"Redis 演练实例为什么连接失败？","alertId":33}
```

追问可使用 `{"question":"它现在恢复了吗？","followUpTo":138}`。示例编号来自本次演练。模型状态可能是 AI、MODEL_UNAVAILABLE、INVALID_OUTPUT 或 NO_EVIDENCE，界面应据实区分。

## 报告

| 方法 | 路径 | 附加权限 | 输入与返回 |
|---|---|---|---|
| GET | `/reports` | report 和对应类型权限 | `type=MONITOR&page=1`，仅本人当前实例的历史，每页 10 条 |
| GET | `/reports/sources` | report 和助手权限 | 最近 50 条关联告警的本人诊断或恢复核验 |
| POST | `/reports` | report 和对应类型权限 | 生成报告，返回 id 和 document |
| GET | `/reports/detail` | report 和对应类型权限 | 按 id 回读校验后返回详情 |
| GET | `/reports/file` | report 和对应类型权限 | 按 id 下载 UTF-8 JSON，响应为二进制附件 |
| POST | `/reports/verify` | report 和对应类型权限 | 请求头 Content-Type 设为 application/octet-stream，直接发送文件字节，最多 1 MiB。检查 data.valid 和 data.message |

创建监控快照传 `{"type":"MONITOR"}`。性能分析传 `{"type":"PERFORMANCE","range":"30m"}` 并需 performance 权限。诊断传 `{"type":"DIAGNOSIS","diagnosisId":138}` 并需助手权限。文件无效时不返回报告正文，读取不新增历史。详见[样例说明](08-json.md)。
