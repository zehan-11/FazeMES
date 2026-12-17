# 部署与启动说明

使用远端 `xxy` 的完整 FazeMES 仓库。交付包可离线查看，运行系统需要仓库源码及本机依赖。打开 Windows Terminal 或 IDE 下方的 Terminal，选择 PowerShell 7，切换到同时包含 `backend`、`frontend`、`deploy` 的仓库根目录。所有命令都在这里执行。

## 启动前

- 准备 PowerShell 7.4+、Git、Python 3.12+、JDK 17 或 21、MySQL 8 服务端及客户端、Node 和前端依赖 `frontend/node_modules`。复用仓库 Maven 缓存，脚本优先使用 `.runtime/tools/apache-maven-3.9.11`，其次使用 PATH 中的 `mvn.cmd`。
- 需要本地 `.runtime/redis-bin/redis-server.exe`。真实 AI 需要 `ollama.exe` 和本地已有的 `qwen2.5:0.5b`。脚本启动专用推理进程并关闭云端功能，不下载模型。
- 首次运行会创建独立数据目录和测试租户。已有业务环境、其他组员端口和原始数据沿用原配置。

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 status
pwsh -NoProfile -File .\deploy\ops\lab.ps1 start
python -B -X utf8 .\deploy\ops\verify.py
```

若服务已运行并使用当前构建，直接进入页面。更新前后端源码后用 `restart` 代替 `start`。使用短生命周期终端时可给启动命令加 `-KeepAlive`，保持该窗口打开，另开一个终端执行后续命令。等待至少一个完整采样分钟。

## 入口与端口

| 服务 | 独立环境 | 检查方式 |
|---|---|---|
| Web 前端 | [127.0.0.1:5186/infra/ops](http://127.0.0.1:5186/infra/ops) | 登录并进入「环境与权限」重新检查 |
| Java 后端 | 48086 | 检查趋势图采样时间推进及后端 HTTP 探测 |
| MySQL | 3326，独立库 `fazemes_ops` | 检查 SQL 探测与「数据库与缓存」 |
| 登录 Redis | 6396 | 保持在线，供登录和缓存使用 |
| 演练 Redis | 6397 | 只在此实例执行故障演示 |
| Ollama | 11586 | 问「目前系统运行情况怎么样？」并核对本地模型名和输出 token 数 |
| 独立探测器 | 无对外端口 | `status` 中 probe 的 Listening 同时反映进程和心跳 |

租户选「运维测试工厂」，管理员用 `opsadmin`。观察员 `opsviewer` 只有监控权限，访客 `opsguest` 没有入口。随机口令只在本机 `.runtime/ops/accounts.local.json` 中查看，不投屏、不进入材料。换角色使用隐私窗口。

## 常见问题

| 现象 | 操作 |
|---|---|
| 端口被其他进程占用 | 先用 `status` 核实归属。脚本拒绝接管未知进程。不要停止共享服务 |
| 刚启动时 502 或图表缺样 | 等 Java 启动完成，再核对 `.runtime/ops/logs` 下对应组件日志及探测器心跳 |
| 演练中途退出 | 用 `lab.ps1 demo-start` 恢复 6397。模型测试中断用 `lab.ps1 model-start` 恢复 11586 |
| 结束独立演示 | 执行下方命令，保留本地数据目录。答辩期间保持服务运行 |

```powershell
pwsh -NoProfile -File .\deploy\ops\lab.ps1 stop
```

只在隔离环境使用本启动流程。云端所需的实例身份、凭据来源、网络边界和探测目标需与负责人逐项核实。
