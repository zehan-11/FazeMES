# FazeMES 智能运维中心 · 第八阶段

**现场演示**　[打开独立运维中心](http://127.0.0.1:5186/infra/ops) · [答辩点击顺序和讲稿](delivery/11-defense.md) · [Redis 故障回放](delivery/07-incident.md) · [四份可直接回读的报告](delivery/08-json.md)

| 交付内容 | 入口 |
|---|---|
| 设计和启动 | [01 模块设计](delivery/01-design.md) · [02 部署启动](delivery/02-start.md) · [03 数据库初始化](delivery/03-database.md) · [04 接口文档](delivery/04-api.md) |
| 验收和证据 | [05 功能测试](delivery/05-tests.md) · [06 性能优化](delivery/06-performance.md) · [07 故障演练](delivery/07-incident.md) · [08 JSON 报告](delivery/08-json.md) |
| 交接与答辩 | [09 Java 组件](delivery/09-components.md) · [10 组员交接](delivery/10-handoff.md) · [11 答辩步骤](delivery/11-defense.md) |

在仓库根目录执行以下命令。第一行离线核对已提交的记录和原始性能样本。第二行使用项目已有的 Node 和前端 markdown-it 生成一个新目录及同名 ZIP。解压后打开 `index.html` 即可离线浏览，目录中保留可编辑的 Markdown、初始化 SQL、JMeter 计划、分组原始数据和报告附件。打包程序只取指定文件，不读取运行目录中的配置和账号。

```powershell
python -B -X utf8 .\deploy\ops\deliver.py
python -B -X utf8 .\deploy\ops\deliver.py --build (Join-Path '.runtime\ops' ('FazeMES-运维交付-' + (Get-Date -Format yyyyMMdd-HHmmss)))
```

第八阶段测试仅在独立环境完成。与 A、B、C 联调时先核对[待接入目标和数据约定](delivery/10-handoff.md)。下文保留各阶段的运行及复验方法。

用 `opsadmin` 打开[智能运维中心](http://127.0.0.1:5186/infra/ops)。运行概览可查看已接入服务、未恢复告警、近 15 分钟慢接口和 P95 趋势。进入「运维报告」可以生成监控快照、性能分析和故障诊断报告，导出 JSON 并重新读取。详见[第七阶段演示、接口和验收记录](reports.md)。

用 `opsadmin` 打开[运维助手](http://127.0.0.1:5186/infra/ops)，可查询系统状态、分析接口、从告警发起 AI 诊断、追问并重新验证恢复。[第六阶段演示与验收](agent.md)包含本地模型要求、逐步操作、故障演练和实测结果。模型仅使用本机 Ollama 中已有的 `qwen2.5:0.5b`。模型不可用时显示已采集的证据和规则建议。

登录 [智能运维中心](http://127.0.0.1:5186/infra/ops)，可查看主机、JVM、Druid、Redis 的最新数据和历史趋势，检查本机五个服务的可用性。「告警中心」显示未恢复和历史事件，支持确认、追踪日志与配置规则。可按[第五阶段演练与验收](alerts.md)完成一次独立 Redis 故障演示。

「性能分析」提供慢接口排行、响应时间分布、请求量、错误率、SQL 统计、同期资源曲线和生产大屏的[优化实测](results/README.md)。「日志管理」可以检索 Log4j2 当前文件和历史归档、追踪请求并导出脱敏记录。「环境与权限」用于复查基础依赖、运维表和当前账号权限。采集、独立探测与告警计算均不依赖浏览器。

## 启动和验收

在含有 `backend`、`frontend` 和 `deploy` 的 FazeMES 仓库根目录执行。使用 Windows、PowerShell 7.4+、Git、Python 3.12+、JDK 17 或 21、MySQL 8 的服务端与客户端工具。复用项目的 Maven 依赖缓存、Node 和前端依赖、本地 Redis 程序。需要可执行的 `.runtime/redis-bin/redis-server.exe` 和 `frontend/node_modules`。Maven 优先使用 `.runtime/tools/apache-maven-3.9.11`，否则使用 PATH 中的 `mvn.cmd`。脚本不负责安装依赖。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 start
pwsh -NoProfile -File .\deploy\ops\lab.ps1 status
python -B -X utf8 .\deploy\ops\verify.py
# 启动后至少等待一个完整的采样分钟
python -B -X utf8 .\deploy\ops\verify_monitor.py
python -B -X utf8 .\deploy\ops\verify_logs.py
python -B -X utf8 .\deploy\ops\verify_alerts.py
python -B -X utf8 .\deploy\ops\test_probe.py
python -B -X utf8 .\deploy\ops\verify_retention.py
python -B -X utf8 .\deploy\ops\performance_report.py
pwsh -NoProfile -File .\deploy\ops\lab.ps1 retention
```

首次启动会初始化独立数据目录，从仓库中的系统 SQL、MES 初始化脚本与现有迁移创建基础数据，再运行 [schema.sql](schema.sql)、[menu.sql](menu.sql)、[services.sql](services.sql) 和 [alerts.sql](alerts.sql)。使用已有 Maven 缓存离线打包，首次编译需要几分钟。短生命周期的启动终端可在 `start` 或重启命令后加 `-KeepAlive`，另开终端验收。脚本只绑定本机回环地址，发现其他进程占用端口时中止。

从第五或第六阶段升级，运行 `pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart` 即可复用原有诊断表、报告表、权限、规则和历史。从第四阶段升级时还需运行 `lab.ps1 restart-probe`，让独立探针载入演练目标。重启期间检测到的真实中断也会记录。

独立启动脚本自动选择 Maven 的 `ops-log4j2` 配置。运维 JAR 采用 `spring-boot-starter-log4j2`，打包时排除 Logback 及反向桥接，校验实际日志实现和布局插件。原有 SLF4J 调用、默认构建的 Logback 选择保持不变。若新机器的 Maven 缓存缺少依赖，可在允许联网的环境从仓库根目录执行以下命令准备构建副本，再运行上面的启动命令。

```powershell
$src = python -B -X utf8 -c "import sys; sys.path.insert(0,'deploy/ops'); from build import snapshot; print(snapshot('backend'))"
$maven = '.\.runtime\tools\apache-maven-3.9.11\bin\mvn.cmd'
if (!(Test-Path $maven)) { $maven = 'mvn.cmd' }
& $maven -B -ntp -s .\deploy\maven-local-settings.xml -f "$src\pom.xml" -Pops-log4j2 -pl yudao-server -am package '-DskipTests'
```

| 组件 | 位置 |
|---|---|
| 前端和菜单入口 | http://127.0.0.1:5186/infra/ops |
| 后端 | http://127.0.0.1:48086/admin-api |
| MySQL | 127.0.0.1 的 3326 端口，独立库 `fazemes_ops` |
| Redis | 127.0.0.1 的 6396 端口，DB 0，仅测试用 |
| Redis 演练实例 | 127.0.0.1 的 6397 端口，独立进程、目录及随机口令，不接业务或登录 |
| 运维模型 | 本机 11586 端口，独立 Ollama 进程，关闭云端功能。启动脚本不下载模型 |
| 独立探测器 | 本机 Python 进程，不开放端口。状态表中 probe 的 Listening 表示进程存在且最近 20 秒更新过心跳 |
| 本地配置、构建副本与运行日志 | `.runtime/ops/` 与 `.runtime/ops/logs/` |

租户为「运维测试工厂」。三个测试账号的随机口令保存在本机 `.runtime/ops/accounts.local.json`。该文件仅供本机验收，不要把内容放进截图、提交或交接包。

| 账号 | 预期结果 |
|---|---|
| `opsadmin` | 显示智能运维中心，检查 4 项基础依赖、10 张表和 7 项授权。可查看性能分析，检索、追踪、导出日志，处理告警、配置规则，使用运维助手，生成与读取报告，查询已有工单分页 |
| `opsviewer` | 可以进入运维中心，只获得 `infra:ops:monitor`，无日志、告警、性能、运维助手和报告页签，相应接口返回业务码 403，无权打开旧服务器监控接口 |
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

1. 在「运行概览」点击 CPU、物理内存、JVM 堆或连接池卡片，趋势随之切换。下拉框可选择其他指标。切换 15 分钟、30 分钟、1 小时、6 小时、24 小时和 7 天。首次启动只展示已有时段，空档不补零。暂停刷新或关闭页面一分钟后再打开，核对后台采样仍在推进。
2. 核对 JVM 运行时长、线程、GC 和各磁盘可用空间。Java 管理接口约每 5 秒采样，磁盘每 60 秒更新，连接池每 10 秒更新，期间复用最近值。GC 增量基于同一次 JVM 运行的相邻有效采样，首次采样或间隔达到 15 秒时缺省。磁盘趋势取各分区最高使用率。
3. 在「数据库与缓存」查看 Druid 的连接数、等待和 SQL 耗时。SQL 总计取当前实例统计，列表按累计耗时选取最多 50 项，可在表内按最长耗时等字段排序。只返回 SHA-256 指纹前 16 位、操作类型与统计量。Redis 使用 INFO 获取内存、连接数及累计命中率，未发生键查询时命中率为空。
4. 在「服务状态」查看每个已接入目标最近 60 次检查，按服务或「只看异常」筛选。色条从左至右由旧到新，表示实际检查次数。检查超时未更新时状态显示过期。Nginx、RabbitMQ、MySQL 从库预置为未接入。

独立进程 [probe.py](probe.py) 每 5 秒并发检查后端租户 HTTP 响应、前端 TCP 端口、MySQL 实例身份与查询、Redis 认证和 PING。前端端口连通不能证明页面能正常渲染，MySQL 延时包含本机客户端进程启动时间。探测失败记录原因码，无法写库时将待补写记录保存至 `.runtime/ops/probe.pending.json`，恢复后每轮最多补写 240 条。心跳文件 `probe.heartbeat` 中的数字是待补写条数。无需在前端输入目标地址或凭据。

### 可重复的后端中断与恢复演示

仅在本机独立环境运行。五个服务正常后，登录「服务状态」并保留页面。执行以下命令，相邻步骤在 15 分钟内完成。使用 `-KeepAlive` 时另开终端运行最后一步。

```powershell
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart before
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend
# 服务就绪后等待约 15 秒，让新 JVM 产生多次采样
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart after
```

重启期间页面会提示刷新失败，后端不可用时无法从它读取最新检查记录。独立探测器继续写库。恢复后核对「MES 后端」红色区段、最近异常时间和恢复后的绿色区段。在「运行概览」查看 15 分钟堆内存趋势，停机区间应留空。验收脚本会对比两次 JVM 启动时间、检查失败与恢复时间，并查回重启前同一时刻的堆内存字节数。后端恢复时会评估停机期间的服务记录，符合规则的中断可在告警中心查看。

恢复后约 5 分钟内执行 `node .\deploy\ops\browser-check.cjs --recovered`，可附加检查页面上的后端正常状态、最近失败色条和异常筛选结果。超出最近 60 次检查后，页面不再显示该次中断，检查历史仍保存在独立库中。

### 现场演示性能分析与大屏优化

1. 以 `opsadmin` 进入「性能分析」。选择 15 分钟、30 分钟、1 小时或 6 小时，在「慢接口排行」按 P95、最慢耗时、错误率、请求数或每请求 SQL 排序。点击接口路径查看该接口的分位数、QPS、错误分类和慢请求数量。左图可切换衡量指标，右图可切换 CPU、内存与堆、连接池使用率和 GC 耗时。
2. 筛选 `/mes/dashboard/production`。点击「追踪」按追踪 ID 打开日志，在访问记录中查看业务码、请求耗时、SQL 次数、执行时间和异常数。该按钮还需要日志权限。日志原件可能已过期，查不到时可重新发起请求。
3. 打开「优化实测」，切换 1、10、30、50 并发，查看同一组测试的前后结果。弹窗读取已验收的实验存档，实时曲线读取当前实例。即使日常日志已轮转，仍可展示实验数据。[测试条件、原始数据和对照图](results/README.md) 随仓库保存。
4. 借助下面两条命令在独立库产生可复查的请求，运行后在页面刷新。第一条只在首次执行时新增 `OPS4-` 测试样本，含 25 张开工工单、73 行物料需求、专用物料和相关库存、预留及领退料记录。仅适用于独立测试库自带的基础数据。脚本检查 MySQL 端口、数据目录、保留 ID 范围及来源，遇到冲突中止，已有记录不会被覆盖。

```powershell
python -B -X utf8 .\deploy\ops\performance_data.py
python -B -X utf8 .\deploy\ops\verify_performance.py
```

### 复现 JMeter 对照实验

只查看已提交数据时运行 `python -B -X utf8 deploy/ops/performance_report.py` 即可。这个检查无需登录、联网或启动数据库。完整重测需先准备上述样本和 JMeter 5.6.3。JMeter 路径可通过 `JMETER_HOME` 指定，默认 `D:\soft\apache-jmeter-5.6.3`。确认已启动独立前端、数据库和探测器，测试期间不要并行编译、改动业务样本或人工发起压测。重启仅影响独立后端。

```powershell
$run = 'dashboard-' + (Get-Date -Format yyyyMMdd-HHmmss)
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend -LegacyDashboard
try {
    python -B -X utf8 .\deploy\ops\benchmark.py before --run $run
    if ($LASTEXITCODE) { throw 'Baseline failed' }
} finally {
    pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend
}
python -B -X utf8 .\deploy\ops\benchmark.py after --run $run
if ($LASTEXITCODE) { throw 'Optimized run failed' }
python -B -X utf8 .\deploy\ops\performance_report.py --generate $run
```

两组都使用同一个运维 JAR。旧算法仅在运维开关和基准对照开关均打开时生效，普通启动默认使用批量计算。每档预热 30 秒，按完成时间划分三个连续的 60 秒窗口。并发负载集中于生产大屏，工单分页和详情用于业务一致性校验。参见 [测试计划](dashboard.jmx)、[运行器](benchmark.py) 和 [统计程序](performance_report.py)。本机临时会话由运行器传给 JMeter 子进程。原始 JTL 和日志仅保存在忽略目录 `.runtime/ops/benchmarks/<run>/`。统计程序输出到新的 `report/`，不会覆盖仓库中的验收数据。

### 现场演示一次请求的异常追踪

1. 用 `opsadmin` 打开「日志管理」。在仓库根目录运行 `python -B -X utf8 .\deploy\ops\verify_logs.py`。脚本会用正确指标、无效指标分别查询一次历史数据，不改业务数据。可随时重跑，最新一次验证摘要保存在 `.runtime/ops/logs-verified.json`。
2. 选「异常」，输入关键词 `ServiceException` 和接口路径 `/infra/ops/history`，点击「查询」。点击最新一条的「追踪」，核对相同追踪 ID 下的业务处理、异常、访问记录和调用栈。该例由未知指标触发，HTTP 状态为 200，业务码为 400。换回有效指标（如 CPU）即可正常查询。
3. 复制追踪 ID，重置筛选并在「更多筛选」填入该 ID，查询全部类别，点击「导出 JSON」。可在答辩前保存本次案例。仅需查看最新记录时可打开「跟踪最新」，页面可见时每 5 秒刷新。归档较多时选择「历史归档」并指定文件。
4. 切换到 `opsviewer`，确认可以看趋势且没有日志入口。脚本还会检查未登录、无权限请求的真实业务码、导出一致性，以及测试口令、会话令牌和请求标记是否出现在文件或导出中。

五类文件为 `application.log`（运行）、`access.log`（访问）、`error.log`（异常）、`performance.log`（默认耗时至少 1000 毫秒）、`alert.log`（采集异常和恢复变化）。未发生对应事件时文件可为空。运行日志使用异步写入，查询最新记录时可能有短暂延迟。每行一个 UTF-8 JSON 对象。写入和读取时都限制可见字段，记录路由模板、处理方法、异常类型和最多 24 个堆栈帧，舍弃原始参数、请求头、正文、异常消息与任意自由文本。

在独立环境验证慢请求和滚动时可临时降低阈值。重启会使本机测试后端短暂中断。每次重启等服务就绪后再执行下一行。结束时恢复默认配置。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend -LogRollKiB 16 -SlowMs 1
python -B -X utf8 .\deploy\ops\verify_logs.py --rollover
node .\deploy\ops\browser-check.cjs --archives
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend
```

### 清理范围与保留期限

独立探测器启动后及此后每小时，在没有待补写记录时执行清理。探测器停止时清理暂停。`lab.ps1 retention` 只预览当前符合清理条件的数量。

| 数据 | 清理规则 |
|---|---|
| 当前测试租户和实例的主机及连接池原始记录 | 超过 24 小时清理 |
| 对应的分钟汇总及接口性能分钟统计 | 超过 30 天清理 |
| 本机五项服务的检查结果 | 超过 7 天清理 |
| `.runtime/ops/logs/archive/` 下五类指定格式的归档 | 超过 7 天清理。合计超过 200 MiB 时从最旧的文件开始清到限额内，近期文件也可能提前清理 |

默认按天或单文件达到 10 MiB 滚动，原文件转存为 `类别-yyyy-MM-dd-序号.log`。200 MiB 是每次清理时检查的归档合计值，清理间隔内可以暂时超出。正在写入的文件、其他日志、业务数据、告警表和已导出的报告均不在清理范围内。需要保留某次演示原始记录时提前导出。独立探测器不连接组员的库或日志目录。

### 第四阶段本机验收记录

2026 年 12 月 16 日，Windows 独立实例。性能数据与代码一起交付，日常日志清理不影响离线复核。

| 检查 | 实测结果 |
|---|---|
| 构建与自动化 | Maven 运维包、Vite 本地构建、运维页面类型检查、ESLint 通过。Java 41 项、探测与清理 8 项、导航 23 项通过 |
| 性能统计 | 15 分钟、1 小时和 6 小时均可按接口查看趋势，P95 排序、错误分类、SQL 归属、匿名和越权拒绝、后台写库均通过。首次切换算法前的 39,100 次大屏请求（含预热与校验）重启后仍能查回 |
| 实际优化 | 共核对 157,496 次正式请求、280 条资源采样。4 档每请求 SQL 均由 207 降到 16，平均响应时间均下降。30 并发的 P95 由 403 升至 461 毫秒，分段数据和其他指标见[实验结果](results/README.md) |
| 归档追踪 | 压测后归档超过 100 MiB，旧扫描上限漏掉了早期请求的访问记录。使用完整 ID 查询同一条耗时 1,755 毫秒的请求，修复后查回运行、访问和慢请求三类记录。对照实验后只改动后端的日志检索路径，复查大屏算法和性能采集类的编译结果未变 |
| 清理 | 临时表中清理 6 条过期记录，保留 14 条近期或范围外记录。探测器载入新规则时，本机待清理记录与归档均为 0 |

### 第三阶段本机验收记录

2026 年 12 月 16 日，在 Windows 独立环境完成以下检查。

| 检查 | 实测结果 |
|---|---|
| 构建与回归 | Maven 离线打包、Vite 构建、运维页面类型检查和 ESLint 通过。Java 日志、脱敏与监控测试 13 项、Python 探测与清理测试 8 项、导航测试 23 项通过。复查前两阶段登录授权、工单分页和 20 项监控指标通过 |
| 请求追踪 | 默认配置下无效指标关联运行、访问和异常三类记录，根因为 `ServiceException`，9 个堆栈帧。提前被安全过滤器拒绝的请求也能按路由检索到业务码 401、403 |
| 滚动与导出 | 16 KiB、1 毫秒的临时配置下触发文件滚动并查回指定归档，同一请求还产生慢请求记录。恢复 10 MiB、1000 毫秒后再次核对五类文件、10 份归档和 JSON 下载，未发现测试凭据。未跨午夜实测按日滚动 |
| 浏览器 | 三种账号的入口和权限通过。桌面端和窄屏完成检索与追踪，归档筛选、堆栈和下载内容检查通过 |
| 保留策略 | 独立库本次过期数量为 0。临时表中清理 5 条、保留 11 条近期或范围外记录。临时目录只清理匹配的过期归档，重复执行不再清理。容量边界通过单元测试 |

### 第二阶段本机验收记录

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

`15m`、`30m`、`1h`、`6h` 使用原始观测，`24h` 读取每分钟均值，`7d` 按 15 分钟对分钟均值再平均。末尾未汇总的时段从原始样本读取。图表的均值和最高值按当前范围的有效点统计。后台按实例和租户保存原始记录与分钟均值，连接池另按池 ID 保存。

日志接口使用 `POST /admin-api/infra/ops/logs/search` 和 `POST /admin-api/infra/ops/logs/export`。两者均要求同时持有 `infra:ops:monitor` 和 `infra:ops:log` 并通过当前租户校验。请求为 JSON 对象，以下字段均可选。

| 字段 | 约定 |
|---|---|
| `category`、`level` | 五类文件名去掉扩展名，等级如 `WARN`、`ERROR` |
| `instance`、`traceId`、`route`、`keyword` | 实例和 32 位小写十六进制追踪 ID 精确匹配，路由和关键词按子串匹配 |
| `source`、`archive` | `active`、`archive`、`all`，默认查两者。文件名从返回的 `archives` 中选取，禁止传路径 |
| `from`、`to`、`pageNo`、`pageSize` | 起止时间为毫秒，含两端。页码从 1 开始，默认 20 条，每页最多 100 条。翻页可用上次响应的 `until` 固定截止时间 |

返回的 `data` 包含 `rows[{file,entry}]`、`total`、`archives`、`instance`、`until`、`limit`、`partial`、`skipped`。每次最多扫描 128 个文件，优先最近更新的文件。常规查询最多读取 64 MiB，指定完整追踪 ID 时最多读取 256 MiB，覆盖默认归档和当前文件的通常容量。精确追踪先跳过不含目标 ID 的标准日志行，再解析并校验候选记录的实例、字段和 ID。遇到截断、不可读或解析失败时 `partial` 为真，`total` 仅表示已扫描部分的匹配数量。分页最多浏览 5000 条，导出最多取最新 1000 条，页面将脱敏结果保存为 JSON。

接口由 `fazemes.ops.enabled` 显式启用，并要求配置 `fazemes.ops.instance-id`。原有配置默认未开启。登录账号所属租户和当前有效租户必须与 `fazemes.ops.tenant-id` 一致，独立环境为 1。数据库或 Redis 故障可能同时影响登录与鉴权，无法获取接口结果时页面会显示检查失败。

### 性能接口

`GET /admin-api/infra/ops/performance?range=15m` 要求同时持有 `infra:ops:monitor`、`infra:ops:performance` 并通过当前租户校验。范围支持 `15m`、`30m`、`1h`、`6h`，含当前未结束的分钟。精确选择一个接口时同时传 `method` 和 `route`，例如 `GET` 和 `/admin-api/mes/dashboard/production`。单接口过滤只作用于摘要和趋势，仍保留全部排行及同期主机资源，便于切换。

| 字段 | 计算口径 |
|---|---|
| `summary`、`ranking`、`trend` | 统计摘要、按 P95 降序的接口、每分钟趋势。请求过滤器记录当前租户管理端和应用端请求，排除性能页本身的轮询。仅用受信路由模板和固定方法，未知路由合并到 `/unmapped` |
| `qps`、`avgMs`、`p50`、`p95`、`p99`、`maxMs` | 请求量除以窗口实际秒数。以毫秒统计服务端延迟，合并各分钟频数后按最近秩求分位。没有请求的分钟不补虚构耗时 |
| `errorRate`、`systemErrors`、`businessErrors`、`denied` | HTTP 或业务码 5xx 优先计系统错误，401/403 单列为拒绝，其他 HTTP 4xx 或非零业务码计业务失败，未处理的异常计系统错误。三类互斥，总失败数除以请求量得到百分比 |
| `slowRequests`、`worstTrace` | 按请求发生时的慢请求阈值计数，记录最大耗时对应的追踪 ID。历史窗口可能包含不同启动配置下的请求 |
| `sqlCount`、`sqlMs`、`sqlErrors` | Druid StatFilter 回调统计请求线程的 JDBC 执行次数、执行耗时和失败次数，覆盖当前开启统计的连接池。SQL 时间不含连接池等待、对象映射或其他线程的异步任务。统计中不保存 SQL 文本及参数 |
| `resources` | 复用真实 5 秒采样。CPU、物理内存和堆为分钟均值，连接数与池占用率为峰值，GC 用时为有效增量之和。曲线用于时间对照，无法归因到单个请求 |
| `sinceStart`、`delayed`、`dropped` | Micrometer 统计本次启动的请求数。独立线程每 5 秒将分钟统计写入原有 `infra_ops_api_statistics`，查询合并待写入部分。写入失败时暂存重试，最多保留 8192 个待写入分组，超过后计入丢弃数。强制中断进程可能丢失尚未写库的末批数据 |

## 独立开发边界

- 业务模块仅优化生产大屏缺料计数的读取路径。原齐套详情、库存操作、业务接口返回结构、`/infra` 维护入口和账号授权保持原样。新入口只从后端授权路由中选取。独立脚本没有加入共享环境的自动迁移。
- 不读取现有数据库备份或账号，不启动定时设备任务，不接入外部模型。普通业务回归使用仓库内自带的样例数据。
- A 的多实例、Nginx、RabbitMQ，B 的读写路由、复制延迟，以及 C 的最终导航与样式均留待联调。本阶段只验证本机探测目标，新增服务时需同时实现受控探测逻辑与注册配置。
- 后续集中部署前，需核对 `/infra` 父菜单 ID 2 和预留 ID 981600–981606，按目标环境单独配置权限。禁止把实验室的本机配置、账号或数据库初始化流程复制到共享环境。
