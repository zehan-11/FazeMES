# FazeMES 数据库优化与安全管理（本地集群）

本目录对应课程图片中的要求：**缓存机制、MySQL 数据库读写分离、Nginx 多实例负载均衡**，以及项目管理要求中的**安全管理**。原有 Neo4j 知识图谱、RMI、RabbitMQ 和 Web Service 能力保留，不在本次改动范围内；知识图谱部署见 [KNOWLEDGE-GRAPH.md](../KNOWLEDGE-GRAPH.md)。

本地单机开发入口仍是 `普通启动.cmd` / `deploy/start-local.ps1`。本文的集群模式是在其基础上增加「一个 MySQL 从库 + 第二个后端实例 + Nginx」，所有脚本都只操作项目 `.runtime/` 下的数据，不会接管系统 MySQL 服务。

## 1. 要求与实现对照

| 要求 | 本次实现 | 主要位置 |
| --- | --- | --- |
| 缓存机制 | Redis 缓存 MES 基础数据；计量单位、物料分类按主键缓存 30 分钟，创建/修改/删除时主动失效；沿用框架的租户隔离缓存管理器 | `MesMdUnitMeasureServiceImpl`、`MesMdItemTypeServiceImpl`、`RedisKeyConstants` |
| 数据库读写分离 | 主库处理写入和强一致单条读取；工单/任务/报工/物料/计量单位/物料分类的分页或聚合查询通过 `@DS(SLAVE)` 走从库；MySQL 使用 GTID 自动定位主从 | 相关 MES Service、`setup-mysql-replication.ps1` |
| 实时同步 | MySQL 主从复制（ROW 格式、GTID、只读从库），脚本自动克隆 `yudao_mes` 并启动复制 | `.runtime/cluster/` 运行文件 |
| 读写权限 | 主库写账号、从库只读账号 `yudao_mes_ro`（仅 SELECT）、复制账号 `yudao_repl`（仅复制权限） | `init-local.ps1`、`setup-mysql-replication.ps1` |
| 负载均衡 | Nginx 8088 在 48080、48180 两个后端之间分发；支持轮询、最少连接、IP 哈希；带故障转移和访问日志 | `start-load-balancer.ps1`、`nginx/nginx.conf.template` |
| 管理安全 | 补齐 16 个缺少权限校验的 MES 接口；登录/短信限流；关闭模拟登录和 Druid 未鉴权页面；生产配置覆盖；Nginx 限流与安全响应头；数据库/Redis 基线模板 | 见下文第 7 节 |
| 可选项 Neo4j | 项目已有独立 Neo4j 图谱服务和隔离查询，本次未改动 | `deploy/KNOWLEDGE-GRAPH.md`、`MesGraphStore` |
| 已有能力 | RMI 远程查询、RabbitMQ 通知、Web Service 服务化、原缓存/附件会话保护保留 | 原项目文档 |

### 运行拓扑

```text
浏览器
  │  http://127.0.0.1:5188  (Vite 前端，API 代理到 Nginx)
  │  或 http://127.0.0.1:8088 (Nginx 直出 dist-prod)
  ▼
Nginx 8088  ── 轮询 / least_conn / ip_hash ──┐
  │                                         │
  ├── Spring Boot 实例 1 :48080 (Quartz 主节点) ──写──> MySQL 主库 :3308
  └── Spring Boot 实例 2 :48180 (Quartz 关闭)   ──读──> MySQL 只读从库 :3309
                                                 │
                                      GTID 主从复制（ROW）
                                                 │
                                      Redis :6381（缓存/令牌/限流）
```

## 2. 应用代码改动

- **缓存**：`MesMdUnitMeasureServiceImpl.getUnitMeasure` 与 `MesMdItemTypeServiceImpl.getItemType` 使用 `@Cacheable`，缓存名带 `#30m` 过期时间；两个服务的创建、修改、删除方法使用 `@CacheEvict(allEntries = true)`。Redis 键仍通过框架的 `TenantRedisCacheManager` 自动追加租户后缀，避免跨租户命中。
- **读写分离**：以下 MES 服务方法增加 `@DS(DataSourceEnum.SLAVE)`，其余写方法和单条 `get` 保持主库：
  - `MesProWorkOrderServiceImpl.getWorkOrderPage`
  - `MesProTaskServiceImpl.getTaskPage`
  - `MesProFeedbackServiceImpl.getFeedbackPage`
  - `MesMdItemServiceImpl.getItemPage`
  - `MesMdUnitMeasureServiceImpl.getUnitMeasurePage`、`getUnitMeasureListByStatus`
  - `MesMdItemTypeServiceImpl.getItemTypeList`
  - `MesHomeStatisticsServiceImpl.getHomeSummary`、`getWorkOrderStatusDistribution`、`getProductionTrend`
- **一致性策略**：写后立刻查看的单条详情、审批、库存扣减、成本计算等仍走主库；允许短暂延迟的分页、列表、首页聚合走从库。`@DS` 位于 Spring 事务外层时才会切换；若外层已有事务，连接仍使用事务开始时绑定的主库，不会写从库。
- **索引**：新增迁移 [20261217_read_write_security_indexes.sql](../../database/migrations/20261217_read_write_security_indexes.sql)，为工单、任务、报工列表增加租户/逻辑删除/状态/时间复合索引。该迁移只增加索引，不改业务数据；迁移记录仍由 `fazemes_schema_migration` 表管理。
- **安全相关**：登录、短信接口限流；16 个 MES 接口权限补齐；删除前端登录组件的默认账号密码；增加 `application-prod.yaml` 安全覆盖；本地/开发配置中的 Druid 监控页默认关闭；模拟登录默认关闭；数据库和中间件密钥支持环境变量覆盖。详见第 7 节。

## 3. 前置条件与构建

需要：Windows、PowerShell 7、MySQL 8.0.23+（脚本使用 `SHOW REPLICA STATUS`、`CHANGE REPLICATION SOURCE`）、项目可正常启动。Nginx for Windows 需另行下载；脚本不负责下载 Nginx。

```powershell
# 仓库根目录执行。已有本地运行数据：重新构建并重启后端，应用新迁移
pwsh -NoProfile -File .\deploy\resume-local.ps1 -Build

# 全新环境首次启动
pwsh -NoProfile -File .\deploy\start-local.ps1 -Build
```

首次启动会创建 `.runtime/`、数据库与随机密钥；已有安装启动只复用原数据并通过已有迁移表执行新增迁移。完成后再配置主从。

> 新代码只有重新构建 JAR 后才会生效。主从脚本会停止应用服务，但不会替你构建代码。

## 4. MySQL 主从复制

### 4.1 一键配置

```powershell
pwsh -NoProfile -File .\deploy\cluster\setup-mysql-replication.ps1
```

脚本执行以下动作：

1. 停止受管理的本地 FazeMES 服务，避免在复制配置期间写入业务数据。
2. 以 `server-id=1`、`log-bin`、`gtid-mode=ON`、`enforce-gtid-consistency=ON` 重启现有主库 `.runtime/mysql/data`（默认 3308）。
3. 在 `.runtime/cluster/mysql-slave/data` 初始化独立从库（默认 3309），开启只读模式。
4. 使用 `mysqldump --single-transaction --set-gtid-purged=ON` 克隆 `yudao_mes`，导入从库。
5. 创建/确保三个最小权限账号：写账号沿用现有本地账号，只读账号 `yudao_mes_ro`，复制账号 `yudao_repl`。
6. 在从库执行 `CHANGE REPLICATION SOURCE ... SOURCE_AUTO_POSITION=1` 并启动复制。
7. 生成 `.runtime/cluster/application-cluster.local.yaml`（只覆盖从库数据源，并开启路由调试日志）和 `.runtime/cluster/slave.local.json`。
8. 成功时保留主从两个 MySQL 进程运行，释放维护锁。随后运行 `普通启动.cmd` 或 `deploy/resume-local.ps1`，正常启动脚本会自动拉起从库并使用新的数据源覆盖。

脚本不会修改 `.runtime/application-meslocal.yaml`，而是通过 Spring 的第二个 `spring.config.additional-location` 文件覆盖 `slave` 数据源；后续启动脚本会自动识别这个覆盖文件。主库、从库账号和复制密码都保存在 `.runtime/` 下（已被 Git 忽略），不要复制到文档或提交。

### 4.2 启动与停止

```powershell
# 启动主库、从库、Redis、后端、前端。已有安装走恢复路径，也会自动启动已配置的从库
.\普通启动.cmd

# 或
pwsh -NoProfile -File .\deploy\resume-local.ps1

# 停止全部本地服务（含从库）
pwsh -NoProfile -File .\deploy\stop-local.ps1
```

启动日志路径：主库 `.runtime/logs/mysql-error.log`、从库 `.runtime/logs/mysql-slave-error.log`、应用 `.runtime/logs/yudao-mes.log`。

### 4.3 验证复制

```powershell
$mysql = (Get-Command mysql.exe).Source   # 如果不在 PATH，使用本机 MySQL 8.0 的 mysql.exe 完整路径
& $mysql --defaults-extra-file=.runtime\cluster\mysql-slave-admin.local.ini -e "SHOW REPLICA STATUS\G" |
  Select-String -Pattern "Replica_IO_Running|Replica_SQL_Running|Seconds_Behind_Source|Last_IO_Error|Last_SQL_Error"
```

期望 `Replica_IO_Running: Yes`、`Replica_SQL_Running: Yes`、`Seconds_Behind_Source: 0`。

只读与主库 GTID 验证：

```powershell
& $mysql --defaults-extra-file=.runtime\mysql-admin.local.ini -e "SELECT @@server_id,@@log_bin,@@gtid_mode;"
& $mysql --defaults-extra-file=.runtime\cluster\mysql-slave-admin.local.ini -e "SELECT @@server_id,@@read_only,@@super_read_only;"
```

期望主库 `1 1 ON`，从库 `2 1 1`。写入主库后从库能读到同一条记录，即完成实时同步验证。

### 4.4 路由验证

使用 `.runtime/cluster/application-cluster.local.yaml` 时，`com.baomidou.dynamic.datasource` 日志级别为 `debug`。打开工单列表、任务列表、报工列表或首页等页面后检查：

```powershell
Select-String -Path .runtime\logs\yudao-mes.log,.runtime\cluster\logs\yudao-mes-node2.log `
  -SimpleMatch 'switch to the datasource named [slave]' | Select-Object -Last 10
```

预期页面列表/聚合查询出现 `[slave]` 切换日志；写操作和单条 `get` 不走从库。也可以直接调用一个无鉴权只读端点观察日志是否增长。

### 4.5 数据重置与重新克隆

`重置业务数据并保留配置.cmd` 会重建主库业务数据，导致原复制位置失效。需要：

```powershell
pwsh -NoProfile -File .\deploy\cluster\setup-mysql-replication.ps1 -ReinitializeReplica
```

`-ReinitializeReplica` 会先停止服务，再删除并重新克隆 `.runtime/cluster/mysql-slave/data`；不会改主库业务数据。修改主库业务数据后如只想恢复复制状态，先检查 `SHOW REPLICA STATUS` 的 `Last_*_Error`；数据已不一致时使用该参数重新克隆。

## 5. Nginx 多实例负载均衡

### 5.1 启动

先保证主栈已经运行（48080 后端、5173 前端、Redis 和 MySQL）。下载 Nginx for Windows 后执行：

```powershell
pwsh -NoProfile -File .\deploy\cluster\start-load-balancer.ps1 `
  -Algorithm least-conn `
  -NginxExe 'C:\nginx\nginx.exe'
```

脚本会：

- 在 48180 启动第二个 Spring Boot 实例（`--spring.quartz.auto-startup=false`，避免两个实例重复执行 Quartz 任务）；
- 在 5188 启动一个 `--mode cluster` 的 Vite 前端，其代理目标改为 Nginx 8088；
- 在 `.runtime/cluster/nginx/` 生成配置并启动 Nginx 8088：
  - `upstream mes_backend` 指向 48080、48180；
  - 代理 `/admin-api/`、`/app-api/`、`/infra/ws`；
  - 认证接口单独限流；设置基础安全响应头、关闭 server token、限制请求体 32 MB；
  - 如果存在 `frontend/dist-prod/index.html`，直接作为静态站点提供；否则提供提示页，前端请用 5188。
- 同一算法重复运行时复用已启动的后端和前端，只重载 Nginx 配置。

入口：

| 入口 | 地址 |
| --- | --- |
| 集群前端（API 经 Nginx） | <http://127.0.0.1:5188> |
| Nginx API 网关 | <http://127.0.0.1:8088/admin-api> |
| 后端实例 1 / 2 | 48080 / 48180 |
| Nginx 访问日志 | `.runtime/cluster/nginx/logs/fazemes-access.log` |

如需修改端口，可在脚本或模板中调整；当前固定为 48080、48180、8088、5188。`-SkipFrontend` 可只启动第二个后端和 Nginx（例如已构建好 `frontend/dist-prod`）。

> 通过 5188 的 Vite 前端访问时，API 请求由 Vite 服务端代发，Nginx 看到的来源地址都是 `127.0.0.1`。这会同时影响 IP 哈希和基于 IP 的限流/审计日志；需要按真实客户端 IP 验证或让多个用户访问时，请使用 Nginx 直出的 `dist-prod` 入口（8088）或让客户端直连 8088，并在受控网络中把监听地址调整为内网地址。

静态前端构建可选：

```powershell
pnpm --dir frontend build:prod
# 若 Nginx 已启动，重新执行 start-load-balancer.ps1 让 Nginx 使用 dist-prod
```

### 5.2 三种算法

```powershell
pwsh -NoProfile -File .\deploy\cluster\start-load-balancer.ps1 -Algorithm round-robin -NginxExe 'C:\nginx\nginx.exe'
pwsh -NoProfile -File .\deploy\cluster\start-load-balancer.ps1 -Algorithm least-conn  -NginxExe 'C:\nginx\nginx.exe'
pwsh -NoProfile -File .\deploy\cluster\start-load-balancer.ps1 -Algorithm ip-hash    -NginxExe 'C:\nginx\nginx.exe'
```

- **轮询**：`round-robin` 对应 Nginx 默认轮询；
- **最少连接**：`least-conn` 对应 `least_conn;`；
- **IP 哈希**：`ip-hash` 对应 `ip_hash;`，同一客户端 IP 的请求落到固定节点。

Nginx 已在运行时脚本会校验配置并执行 `reload`，不需要重启后端。

### 5.3 验证分发

`verify-cluster.ps1` 会向 Nginx 发送一组无鉴权只读请求，并按访问日志中的 `upstream=` 字段汇总实际命中：

```powershell
pwsh -NoProfile -File .\deploy\cluster\verify-cluster.ps1
```

也可以直接查看访问日志：

```powershell
Get-Content .runtime\cluster\nginx\logs\fazemes-access.log -Tail 30 |
  Select-String -Pattern 'get-by-website|upstream='
```

轮询/最少连接下连续请求应在 `127.0.0.1:48080` 与 `127.0.0.1:48180` 间分布；IP 哈希下本机请求应固定命中同一个后端。直接经 5188 的 Vite 代理发送时来源都是 `127.0.0.1`，IP 哈希不会区分浏览器用户；请使用 8088 的 Nginx 直出入口或直连 8088 来验证不同来源 IP。多用户访问时，可把脚本中的 Nginx 监听地址改为内网地址，并确保两个后端端口和 Nginx 端口在防火墙中受控开放。

### 5.4 停止

```powershell
pwsh -NoProfile -File .\deploy\cluster\stop-load-balancer.ps1
```

只停止 Nginx、第二个后端和集群前端；主栈（MySQL、Redis、48080 后端、5173 前端）保持运行。全部停止仍用 `deploy/stop-local.ps1`。

### 5.5 已说明的集群限制

- 第二个实例关闭 Quartz，只由 48080 实例执行 Quartz 任务；设备保养任务扫描在两个实例都可能触发，但业务代码通过 `SELECT ... FOR UPDATE` 和到期记录查重保证同一计划/设备/到期时间只生成一条。需要定时任务高可用时，应让两个实例使用 Quartz JDBC 集群模式并同时在同一个 `scheduler-name` 下启动（本地脚本为便于演示没有这样做）。
- 本地两节点是 Spring Boot 内嵌 Tomcat 的两个进程，不是外部 Tomcat 集群；这满足 Nginx 多实例分发演示，部署到服务器时应按实际 JDBC 配置和进程管理方式调整。
- Nginx 本地配置监听 `127.0.0.1:8088`。局域网/生产演示时请改为内网/公网受控地址，并按 `nginx/https.conf.example` 启用 HTTPS 和 HSTS。

## 6. 缓存验证

缓存键通过 `TenantRedisCacheManager` 自动带租户信息，缓存名为 `mes:md:unit_measure`、`mes:md:item_type`，TTL 30 分钟。写入基础资料会使对应缓存全部失效。

```powershell
$s = Get-Content .runtime\secrets.local.json -Raw | ConvertFrom-Json
$env:REDISCLI_AUTH = $s.RedisPassword
& .\.runtime\redis-bin\redis-cli.exe -p $s.RedisPort --scan --pattern 'mes:md:*'
Remove-Item Env:REDISCLI_AUTH
```

先在页面打开一次计量单位/物料分类（或调用它们的 get 接口），再执行上述扫描，应能看到对应缓存键。`mes:md:unit_measure:*` 的值会在更新计量单位、删除计量单位后失效并重新加载。

## 7. 安全管理

### 7.1 本次落地的安全项

- **接口授权补齐**：仓库原有 16 个 MES 管理端接口只有登录校验、缺少 `@PreAuthorize`，本次补齐为与同控制器列表/导入接口一致的权限：
  - 12 个 `simple-list` 下拉接口（设备类型、自动编码规则、物料分类、计量单位、车间、工序、工艺路线、缺陷、工装类型、仓库、库区、库位）；
  - 4 个导入模板接口（设备、客户、物料、供应商）。
  - 复核后 MES 控制器中所有映射接口都有 `@PreAuthorize` 或明确的 `@PermitAll` 自认证处理。
- **登录保护**：`/system/auth/login` 按用户名（忽略大小写）每 60 秒最多 20 次；`/system/auth/send-sms-code` 按手机号每 60 秒最多 5 次，限制数据在 Redis 共享，适合多实例。Nginx 另外对登录/人脸登录按 IP 限速 30 次/分钟（突发 10）。
- **模拟登录关闭**：本地、开发配置的 `yudao.security.mock-enable` 默认改为 `false`，并允许用 `MES_MOCK_LOGIN_ENABLED` / `MES_MOCK_SECRET` 显式覆盖。生产配置强制关闭。
- **默认凭据清理**：`frontend/src/views/Login/SocialLogin.vue` 不再把 `admin` / `admin123` 写死在组件中，改为读取 `VITE_APP_DEFAULT_LOGIN_*`。本地示例密码只保存在 `.runtime/` 或部署环境。
- **配置加固**：本地/开发配置默认关闭 Druid 未鉴权监控页；数据库、RabbitMQ 密码支持环境变量；新增 `application-prod.yaml`：
  - 关闭 springdoc / Knife4j；关闭 Spring Boot Admin Client（除非显式开启）；
  - `management` 只暴露 health、info；
  - 关闭模拟登录，启用验证码和访问日志；
  - 将 BCrypt 新密码成本提高到 10（旧密码仍可校验）；
  - 数据库主从、Redis、RabbitMQ 连接和 `MYBATIS_ENCRYPTOR_PASSWORD` 必须来自环境变量；
  - 数据源 `strict: true`，避免配置错误的从库路由静默落回主库；
  - 跨域允许来源从框架默认的 `*` 收紧为 `yudao.web.cors-allowed-origin-patterns`，生产默认占位 `https://mes.example.com`，通过 `MES_WEB_ALLOWED_ORIGIN` 设为真实前端源；同源部署不参与 CORS。本地开发仍默认允许 `*` 以兼容 Vite 多端口。
- **数据库账号**：本地初始化即创建只读账号；主从脚本再创建复制账号。生产最小权限模板见 `security/mysql-least-privilege.sql.example`，包含写、只读、复制三个账号和仅库级权限。主库/从库基线配置见 `security/mysql-master.cnf.example`、`security/mysql-slave.cnf.example`。
- **Redis**：本地运行时已使用随机 `requirepass`、`protected-mode`、只绑定回环地址且不持久化；生产基线见 `security/redis-hardening.conf.example`（绑定私网、ACL/TLS 建议、禁用危险管理命令）。
- **Nginx**：默认关闭版本号、设置基础安全头、认证接口限流、限制请求体大小、不代理 Swagger/Druid/Actuator 等内部路径；HTTPS/HSTS 与可选 CSP 示例见 `nginx/https.conf.example`。
- **现有能力保留**：操作日志、登录日志、接口访问日志、登出/强退令牌撤销、附件 HttpOnly 会话、人脸登录密钥文件、数据权限和租户隔离仍生效。生产配置开启 API 访问日志，便于安全审计。
- **备份**：沿用项目已有每日逻辑备份与校验流程；主从环境需同时备份主库和 `.runtime/cluster` 下的配置/复制描述，建议定期对从库做恢复演练。

### 7.2 启用生产安全配置

`application-prod.yaml` 是安全覆盖层，不是完整的生产基础配置；生产部署时不要加载本机 `meslocal` 生成的开发配置。至少需要在外部配置或环境中提供：

| 环境变量 | 说明 |
| --- | --- |
| `MYBATIS_ENCRYPTOR_PASSWORD` | MyBatis 加解密密钥，必须非默认 |
| `MES_DB_MASTER_URL` / `MES_DB_MASTER_USERNAME` / `MES_DB_MASTER_PASSWORD` | 写主库 |
| `MES_DB_SLAVE_URL` / `MES_DB_SLAVE_USERNAME` / `MES_DB_SLAVE_PASSWORD` | 只读从库 |
| `MES_REDIS_HOST` / `MES_REDIS_PORT` / `MES_REDIS_PASSWORD` / `MES_REDIS_DATABASE` | Redis |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD` | RabbitMQ |
| `SPRING_BOOT_ADMIN_CLIENT_ENABLED` | 可选，默认关闭 |
| `MES_WEB_ALLOWED_ORIGIN` | 生产可信前端来源；同源部署可保持默认占位 |

SQL 注入方面，本次检查未发现 MES 业务 Mapper 使用 `${}` 拼接 SQL；持久层继续使用参数化查询。仍需在新增自定义 SQL 时保持这一约束。

### 7.3 已知遗留风险与后续建议

- 生产数据初始化 SQL 中保留了上游 OAuth2 演示客户端（含默认 `default` 客户端和若干测试客户端）。本机演示可保留；上线前应禁用未使用的客户端、轮换客户端密钥，并确保外部 OAuth2 端点不暴露在不可信网络。
- 容器/服务器层面还应部署 HTTPS、WAF/防火墙、Redis/MySQL 私网隔离、最小权限操作系统账号、日志集中收集和异常告警；这些无法只靠应用代码保证。
- 人脸登录是应用层核验，不包含硬件活体检测；应按现有部署说明只监听本机/受控网络，并独立保管主密钥文件。
- 只读从库存在毫秒级复制延迟；本方案只把明确允许延迟的列表/聚合查询路由到从库。强一致读仍走主库。

## 8. 回退

1. 运行 `deploy/cluster/stop-load-balancer.ps1`；必要时运行 `deploy/stop-local.ps1`。
2. 删除 `.runtime/cluster/` 即可取消从库数据源覆盖和自动启动从库（该目录被 Git 忽略；删除前确认路径是项目 `.runtime/cluster`）。
3. 如果不需要保留复制关系，主库可继续使用；再次运行普通启动脚本即可单机运行。旧的应用 jar 回退用项目现有备份机制。
4. 代码回退时注意：新增迁移记录在 `fazemes_schema_migration`；索引迁移只增加索引，可保留不影响旧代码。回退后不要删除已应用的迁移记录，若需移除索引请另写回退 SQL。

## 9. 文件清单

| 文件 | 用途 |
| --- | --- |
| `setup-mysql-replication.ps1` | 初始化/重新克隆 GTID 主从，写数据源覆盖与运行描述 |
| `start-load-balancer.ps1` | 启动第二后端、集群前端、Nginx 并切换算法 |
| `stop-load-balancer.ps1` | 只停集群附加进程 |
| `verify-cluster.ps1` | 主从、只读账号、路由日志、Nginx 分发、安全头验收 |
| `nginx/nginx.conf.template` | 本地网关配置模板 |
| `nginx/https.conf.example` | 生产 HTTPS/HSTS/CSP 示例 |
| `security/*` | MySQL/Redis 生产安全基线示例 |
| `deploy/local-tools.ps1` | 共享 MySQL/复制启动参数和从库配置读取 |
| `deploy/init-local.ps1` | 新建本机库时增加只读账号和从库数据源 |
| `deploy/resume-local.ps1` | 已有运行环境启动时恢复主从并自动拉起从库 |
| `deploy/stop-local.ps1` | 停止服务时同时停止从库 |
| `deploy/restart-backend.ps1` | 识别追加的集群配置覆盖文件 |

> 本地演示环境账号、数据库口令、复制口令和 TLS/生产环境变量都不应出现在提交、截图或答辩材料中。
