# FazeMES 智能运维中心 · 第二阶段

登录 [智能运维中心](http://127.0.0.1:5186/infra/ops)，可查看主机、JVM、Druid、Redis 的最新数据和历史趋势，检查本机四个服务的可用性。在「环境与权限」中可以复查基础依赖、运维表和当前账号权限。后台采集和独立探测均不依赖浏览器。日志检索、阈值告警、AI 诊断和报告功能留给后续阶段。

## 启动和验收

在含有 `backend`、`frontend` 和 `deploy` 的 FazeMES 仓库根目录执行。使用 Windows、PowerShell 7.4+、Git、Python 3.12+、JDK 17 或 21、MySQL 8 的服务端与客户端工具。复用项目的 Maven 依赖缓存、Node 和前端依赖、本地 Redis 程序。需要可执行的 `.runtime/redis-bin/redis-server.exe` 和 `frontend/node_modules`。Maven 优先使用 `.runtime/tools/apache-maven-3.9.11`，否则使用 PATH 中的 `mvn.cmd`。脚本不负责安装依赖。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 start
pwsh -NoProfile -File .\deploy\ops\lab.ps1 status
python -B -X utf8 .\deploy\ops\verify.py
# 启动后至少等待一个完整的采样分钟
python -B -X utf8 .\deploy\ops\verify_monitor.py
python -B -X utf8 .\deploy\ops\test_probe.py
pwsh -NoProfile -File .\deploy\ops\lab.ps1 retention
```

首次启动会初始化独立数据目录，从仓库中的系统 SQL、MES 初始化脚本与现有迁移创建基础数据，再运行 [schema.sql](schema.sql)、[menu.sql](menu.sql) 和 [services.sql](services.sql)。使用已有 Maven 缓存离线打包，首次编译需要几分钟。短生命周期的启动终端可在 `start` 或重启命令后加 `-KeepAlive`，另开终端验收。脚本只绑定本机回环地址，发现其他进程占用端口时中止。

| 组件 | 位置 |
|---|---|
| 前端和菜单入口 | http://127.0.0.1:5186/infra/ops |
| 后端 | http://127.0.0.1:48086/admin-api |
| MySQL | 127.0.0.1 的 3326 端口，独立库 `fazemes_ops` |
| Redis | 127.0.0.1 的 6396 端口，DB 0，仅测试用 |
| 独立探测器 | 本机 Python 进程，不开放端口。状态表中 probe 的 Listening 表示进程存在且最近 20 秒更新过心跳 |
| 本地配置、构建副本与运行日志 | `.runtime/ops/` 与 `.runtime/ops/logs/` |

租户为「运维测试工厂」。三个测试账号的随机口令保存在本机 `.runtime/ops/accounts.local.json`。该文件仅供本机验收，不要把内容放进截图、提交或交接包。

| 账号 | 预期结果 |
|---|---|
| `opsadmin` | 显示智能运维中心，检查 4 项基础依赖、9 张表和 7 项授权。另可查询已有工单分页 |
| `opsviewer` | 可以进入运维中心，只获得 `infra:ops:monitor`，无权打开旧服务器监控接口 |
| `opsguest` | 登录后不显示运维菜单，直接请求基础检查接口返回业务码 403 |
| 未登录 | 基础检查接口返回业务码 401 |

管理员进入「环境与权限」，点击「重新检查」，确认检查时间更新。换账号可用新的隐私窗口，避免沿用会话。运行 [verify.py](verify.py) 会分别请求后端和前端代理、核对菜单和权限、查询工单分页并退出测试账号。[verify_monitor.py](verify_monitor.py) 复查实际样本、20 项趋势、分钟均值和权限。脱敏结果分别保存在 `.runtime/ops/verified.json` 和 `.runtime/ops/monitor-verified.json`。可选的 [browser-check.cjs](browser-check.cjs) 使用现有 Playwright，需确保 Node 可以解析 `playwright`，可用 `OPS_CHROMIUM` 指定已有的 Chromium 可执行文件。

```powershell
node --test .\frontend\tests\mes-navigation.test.cjs
node .\deploy\ops\browser-check.cjs
```

独立库已启动时，可以重复应用运维表和菜单脚本。脚本校验端口、库名、数据目录和监听地址，并检查进程归属。已有表的字段变更应通过后续独立迁移完成。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 migrate
pwsh -NoProfile -File .\deploy\ops\lab.ps1 stop
```

`stop` 只停止本模块启动的进程，保留数据目录。仅需数据服务时可用 `lab.ps1 data`。初始化意外中断时检查日志，不覆盖不完整的库。更新代码后，`restart` 重新构建和启动前后端，`restart-frontend`、`restart-backend`、`restart-probe` 分别重启单项服务。构建目录按源码内容区分。对正在运行的旧构建重复调用 `start` 会提示重启。

## 页面演示与采集口径

1. 在「运行概览」点击 CPU、物理内存、JVM 堆或连接池卡片，趋势随之切换。下拉框可选择其他指标。切换 15 分钟、1 小时、24 小时和 7 天。首次启动只展示已有时段，空档不补零。暂停刷新或关闭页面一分钟后再打开，核对后台采样仍在推进。
2. 核对 JVM 运行时长、线程、GC 和各磁盘可用空间。Java 管理接口约每 5 秒采样，磁盘每 60 秒更新，连接池每 10 秒更新，期间复用最近值。GC 增量基于同一次 JVM 运行的相邻有效采样，首次采样或间隔达到 15 秒时缺省。磁盘趋势取各分区最高使用率。
3. 在「数据库与缓存」查看 Druid 的连接数、等待和 SQL 耗时。SQL 总计取当前实例统计，列表按累计耗时选取最多 50 项，可在表内按最长耗时等字段排序。只返回 SHA-256 指纹前 16 位、操作类型与统计量。Redis 使用 INFO 获取内存、连接数及累计命中率，未发生键查询时命中率为空。
4. 在「服务状态」查看每个已接入目标最近 60 次检查，按服务或「只看异常」筛选。色条从左至右由旧到新，表示实际检查次数。检查超时未更新时状态显示过期。Nginx、RabbitMQ、MySQL 从库预置为未接入。

独立进程 [probe.py](probe.py) 每 5 秒并发检查后端租户 HTTP 响应、前端 TCP 端口、MySQL 实例身份与查询、Redis 认证和 PING。前端端口连通不能证明页面能正常渲染，MySQL 延时包含本机客户端进程启动时间。探测失败记录原因码，无法写库时将待补写记录保存至 `.runtime/ops/probe.pending.json`，恢复后每轮最多补写 240 条。心跳文件 `probe.heartbeat` 中的数字是待补写条数。无需在前端输入目标地址或凭据。

### 可重复的后端中断与恢复演示

仅在本机独立环境运行。四个服务正常后，登录「服务状态」并保留页面。执行以下命令，相邻步骤在 15 分钟内完成。使用 `-KeepAlive` 时另开终端运行最后一步。

```powershell
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart before
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend
# 服务就绪后等待约 15 秒，让新 JVM 产生多次采样
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart after
```

重启期间页面会提示刷新失败，后端不可用时无法从它读取最新检查记录。独立探测器继续写库。恢复后核对「MES 后端」红色区段、最近异常时间和恢复后的绿色区段。在「运行概览」查看 15 分钟堆内存趋势，停机区间应留空。验收脚本会对比两次 JVM 启动时间、检查失败与恢复时间，并查回重启前同一时刻的堆内存字节数。此演示只验证检测、留痕和恢复，暂未生成告警或 AI 诊断。

恢复后约 5 分钟内执行 `node .\deploy\ops\browser-check.cjs --recovered`，可附加检查页面上的后端正常状态、最近失败色条和异常筛选结果。超出最近 60 次检查后，页面不再显示该次中断，检查历史仍保存在独立库中。

### 本机验收记录

2026 年 12 月 16 日，Windows 独立环境，时间为北京时间。以下数字为本次实测，重新运行会随负载与启动时间变化。

| 检查 | 结果 |
|---|---|
| 构建与自动化 | Maven 离线打包、Vite 构建、运维页面类型检查和 ESLint 通过。Java 监控测试 4 项、探测及统计测试 5 项、导航测试 23 项通过 |
| 登录与浏览器 | 管理员 7 项授权、观察员 1 项、访客无入口。未登录和无权限请求经后端直连及前端代理分别返回业务码 401、403。深浅主题、390 像素宽视口、趋势切换、暂停恢复和异常筛选通过 |
| 数据与历史 | 20 项指标可查询。核对时主机原始样本 189 条、连接池样本 95 条，分别有 18 条分钟汇总。11 时 58 分的 6 个原始堆样本均值为 288,354,272 字节，与汇总表及接口一致。长时间范围只验证已积累的样本 |
| Java 服务重启 | 11:57:09.548 首次失败，16 次连接失败、1 次超时，11:58:34.559 首次恢复。同期前端、MySQL、Redis 各 18 次检查全部通过。旧 JVM 的 290,450,176 字节堆样本重启后仍能原值查回 |
| 过期统计 | 五类过期记录均为 0，未清理数据 |

## 接口约定

`GET /admin-api/infra/ops/bootstrap` 复用系统登录令牌、租户上下文和 `CommonResult`。权限为 `infra:ops:monitor`。客户端同时检查 HTTP 状态与外层 `code`，成功后读取 `data`。拒绝访问时不返回检查结果。

| 字段 | 含义 |
|---|---|
| `instanceId` | 配置中的逻辑实例标识 |
| `checkedAt` | 服务器检查完成的时间戳，毫秒 |
| `databaseAvailable` | 当前业务数据源能否读取本库表目录 |
| `redisAvailable` | 当前 Redis 连接的 PING 是否收到 PONG |
| `readyTables`、`expectedTables` | 已识别及预期的运维表数，仅核对表名 |
| `permissions` | 当前账号在七项运维权限中实际持有的标识 |

同一授权范围下的监控接口均使用 GET。时间为 Unix 毫秒。

| 接口 | 返回数据 |
|---|---|
| `/admin-api/infra/ops/monitor` | `instanceId`、`now`、最近一次后台 `sample` 和服务列表 `services`。采集失败项列入 `unavailable`，首次采样前可能没有 `sample` |
| `/admin-api/infra/ops/history?metric=cpu&range=15m` | `from`、`to`、`stepSeconds` 与 `points[{at,value}]`。缺失值可为空。未知指标或范围返回业务码 400 |

指标名包括 `cpu`、`processCpu`、`memory`、`disk`、`heap`、`heapUsed`、`nonHeapUsed`、`threads`、`blocked`、`deadlocked`、`gcDelta`、`gcTimeDelta`、`connections`、`poolUsage`、`waiting`、`sqlCount`、`sqlErrors`、`redisMemory`、`redisClients`、`redisHitRate`。占用率和命中率用百分数，内存容量用字节，耗时用毫秒。

`15m` 与 `1h` 使用原始观测，`24h` 读取每分钟均值，`7d` 按 15 分钟对分钟均值再平均。末尾未汇总的时段从原始样本读取。图表的均值和最高值按当前范围的有效点统计。后台按实例和租户保存原始记录与分钟均值，连接池另按池 ID 保存。统计窗口对主机和连接池原始记录设为 24 小时、分钟汇总 30 天、服务检查 7 天。`lab.ps1 retention` **只查询超过窗口的条数**，没有自动删除任务。长期运行时需留意磁盘增长。

接口由 `fazemes.ops.enabled` 显式启用，并要求配置 `fazemes.ops.instance-id`。原有配置默认未开启。登录账号所属租户和当前有效租户必须与 `fazemes.ops.tenant-id` 一致，独立环境为 1。数据库或 Redis 故障可能同时影响登录与鉴权，无法获取接口结果时页面会显示检查失败。

## 独立开发边界

- 现有业务模块、原 `/infra` 维护入口及其他账号的授权保持原样。新入口只从后端授权路由中选取。独立脚本没有加入共享环境的自动迁移。
- 不读取现有数据库备份或账号，不启动定时设备任务，不接入外部模型。普通业务回归使用仓库内自带的样例数据。
- A 的多实例、Nginx、RabbitMQ，B 的读写路由、复制延迟，以及 C 的最终导航与样式均留待联调。本阶段只验证本机探测目标，新增服务时需同时实现受控探测逻辑与注册配置。
- 后续集中部署前，需核对 `/infra` 父菜单 ID 2 和预留 ID 981600–981606，按目标环境单独配置权限。禁止把实验室的本机配置、账号或数据库初始化流程复制到共享环境。
