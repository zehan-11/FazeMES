# FazeMES 智能运维中心 · 第一阶段

本阶段交付独立环境、初始化与权限、菜单和基础检查接口。浏览器进入 [智能运维中心](http://127.0.0.1:5186/infra/ops)，登录后可以手动复查服务连接、运维数据表和自己的授权范围。页面不会自动采样。权限条目只代表访问范围。

## 启动和验收

在含有 `backend`、`frontend` 和 `deploy` 的 FazeMES 仓库根目录执行。使用 Windows、PowerShell 7.4+、Git、Python 3.12+、JDK 17 或 21、MySQL 8 的服务端与客户端工具。复用项目的 Maven 依赖缓存、Node 和前端依赖、本地 Redis 程序。需要可执行的 `.runtime/redis-bin/redis-server.exe` 和 `frontend/node_modules`。Maven 优先使用 `.runtime/tools/apache-maven-3.9.11`，否则使用 PATH 中的 `mvn.cmd`。脚本不负责安装依赖。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 start
pwsh -NoProfile -File .\deploy\ops\lab.ps1 status
python -B -X utf8 .\deploy\ops\verify.py
```

首次启动会初始化独立数据目录，从仓库中的系统 SQL、MES 初始化脚本与现有迁移创建基础数据，再运行 [schema.sql](schema.sql) 和 [menu.sql](menu.sql)。使用已有 Maven 缓存离线打包，首次编译需要几分钟。短生命周期的启动终端可在 `start` 后加 `-KeepAlive`，另开终端验收。脚本只绑定本机回环地址，发现其他进程占用端口时中止。

| 组件 | 位置 |
|---|---|
| 前端和菜单入口 | http://127.0.0.1:5186/infra/ops |
| 后端 | http://127.0.0.1:48086/admin-api |
| MySQL | 127.0.0.1 的 3326 端口，独立库 `fazemes_ops` |
| Redis | 127.0.0.1 的 6396 端口，DB 0，仅测试用 |
| 本地配置、构建副本与运行日志 | `.runtime/ops/` 与 `.runtime/ops/logs/` |

租户为「运维测试工厂」。三个测试账号的随机口令保存在本机 `.runtime/ops/accounts.local.json`。该文件仅供本机验收，不要把内容放进截图、提交或交接包。

| 账号 | 预期结果 |
|---|---|
| `opsadmin` | 显示智能运维中心，检查 4 项基础依赖、9 张表和 7 项授权。另可查询已有工单分页 |
| `opsviewer` | 可以进入运维中心，只获得 `infra:ops:monitor`，无权打开旧服务器监控接口 |
| `opsguest` | 登录后不显示运维菜单，直接请求基础检查接口返回业务码 403 |
| 未登录 | 基础检查接口返回业务码 401 |

用管理员打开页面，点击「重新检查」，确认检查时间更新。换账号可用新的隐私窗口，避免沿用会话。运行 [verify.py](verify.py) 会分别请求后端和前端代理、核对菜单和权限、查询工单分页并退出测试账号。脱敏结果保存在 `.runtime/ops/verified.json`。可选的 [browser-check.cjs](browser-check.cjs) 使用现有 Playwright，需确保 Node 可以解析 `playwright`，可用 `OPS_CHROMIUM` 指定已有的 Chromium 可执行文件。

```powershell
node --test .\frontend\tests\mes-navigation.test.cjs
node .\deploy\ops\browser-check.cjs
```

独立库已启动时，可以重复应用运维表和菜单脚本。脚本校验端口、库名、数据目录和监听地址，并检查进程归属。已有表的字段变更应通过后续独立迁移完成。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 migrate
pwsh -NoProfile -File .\deploy\ops\lab.ps1 stop
```

`stop` 只停止本模块启动的进程，保留数据目录。更新代码后先停止再启动，构建脚本会按源码版本生成独立副本。仅需数据服务时可用 `lab.ps1 data`。初始化意外中断时检查日志，不覆盖不完整的库。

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

接口由 `fazemes.ops.enabled` 显式启用，并要求配置 `fazemes.ops.instance-id`。原有配置默认未开启。数据库或 Redis 故障可能同时影响登录与鉴权，无法获取接口结果时页面会显示检查失败。

## 独立开发边界

- 现有业务模块、原 `/infra` 维护入口及其他账号的授权保持原样。新入口只从后端授权路由中选取。独立脚本没有加入共享环境的自动迁移。
- 不读取现有数据库备份或账号，不启动定时设备任务，不接入外部模型。普通业务回归使用仓库内自带的样例数据。
- A 的多实例、Nginx、RabbitMQ，B 的读写路由、复制延迟，以及 C 的最终导航与样式均留待联调。当前只验证本机依赖连通和访问控制。
- 后续集中部署前，需核对 `/infra` 父菜单 ID 2 和预留 ID 981600–981606，按目标环境单独配置权限。禁止把实验室的本机配置、账号或数据库初始化流程复制到共享环境。
