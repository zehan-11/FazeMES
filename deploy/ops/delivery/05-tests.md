# 功能测试报告

**2026 年 12 月 17 日，Windows 独立实例 ops-local-01，时间为北京时间。** 本轮使用第七阶段发布的 Java、Vue 源码，独立库为 fazemes_ops。Maven 选定的 71 项测试和 Python 探测、清理的 8 项测试全部通过。下表记录本轮实测，编号只对应当前实验库。

## 主流程和边界测试

| 验收项 | 实测结果 | 复验入口 |
|---|---|---|
| Redis 故障与重复探测 | #33 记录 9 次异常，1 条事件，4 条关联日志，恢复判定 3/3。登录服务持续正常 | [演练截图与时间线](07-incident.md) |
| CPU 与资源告警 | 14 个线程做约 22 秒内存压缩。CPU 从 11.93% 升至 52.17%，#34 在第二个超限点 51.22% 触发，09:42:12 自动恢复 | [CPU 样本及规则](evidence/cpu.json) |
| 接口并发 | 第二轮 40 客户端在 24.56 秒内完成 1,120 次读取，缺料工单数均为 11，业务错误 0，客户端 P95 为 1,031.19 ms | [本轮样本](evidence/load.json) |
| 慢请求与追踪 | 09:42 这一分钟含 1 次预热和 1,120 次读取。84 次服务端耗时达到慢请求判定条件，最慢 1,208 ms。相同追踪号查回运行、访问和慢请求日志，后两类均记载 16 次 SQL | [分钟统计和日志摘要](evidence/dashboard.json) |
| 连接池压力 | 首轮采到 8/8 个活跃连接、1 个等待线程。第二轮峰值仍为 8，累计等待从 1,096 升至 3,155，两个瞬时采样等待均为 0，SQL 错误未增加 | [首轮记录](evidence/load-pilot.json) |
| 接口业务失败 | 无效的历史指标请求得到 HTTP 200、业务码 400，根因为 ServiceException，9 条堆栈帧。错误率事件 #32 在两个分钟内各完成 20 次正常读取后于 09:39 自动恢复 | [日志与事件摘要](evidence/acceptance.json) |
| 模型不可用 | 只暂停 11586。助手保留 9 条证据和规则建议，明确提示未完成 AI 分析，输出 token 为 0。重启后 #137 完成真实推理 | [降级画面](evidence/fallback.png) |
| 权限隔离 | 管理员 7 项、观察员 1 项、访客 0 项。六个报告接口均通过直连和代理的未登录 401、越权 403 检查 | verify.py、verify_reports.py |
| 敏感信息 | 检查 5 类当前日志和 26 份归档，未发现所测凭据及禁止记录的字段，脱敏导出结果与查询一致 | verify_logs.py |
| JSON 损坏 | 非法语法、尾随对象、超限、超深、重复键、版本、实例、类型、时间、额外字段、指标改值共 11 例均被拒绝，未新增历史记录 | [样例与验证](08-json.md) |
| Java 后端重启 | #31 首次失败 09:33:13，16 次检测不可用，09:34:33 首次恢复，09:34:43 自动关闭。旧堆样本 292,464,952 字节完全一致，告警 #30 及报告 #17、#18 原值可查 | [独立探测记录](evidence/acceptance.json) |
| 浏览器与趋势 | 20 项指标、分钟汇总及 15 分钟到 7 天的分档查询通过。浏览器验证 3 个账号、桌面与 390 像素窄屏、日志筛选、告警、图表、AI、文件下载和回读 | browser-check.cjs |

**解释数据时注意范围。** 首轮接口压力下 CPU 最高为 29.20%，未越过 35%。随后用独立压缩任务验证资源告警，演练规则为超过 35% 连续 2 次，恢复需连续 3 次正常。已核验恢复原配置 85% 持续 60 秒。本轮未触发默认 CPU 阈值或连接池持续超限告警。趋势长窗口只核验已积累的有效样本。

## 复验命令

在仓库根目录分项执行。需要现成的实验业务样本、默认规则和空闲的独立环境。完整浏览器检查需 Node 可解析 Playwright，已有 Chromium 可通过 `OPS_CHROMIUM` 指定。一次运行一项，避免干扰统计窗口。

```powershell
python -B -X utf8 .\deploy\ops\verify.py
python -B -X utf8 .\deploy\ops\verify_monitor.py
python -B -X utf8 .\deploy\ops\verify_logs.py
python -B -X utf8 .\deploy\ops\verify_performance.py
python -B -X utf8 .\deploy\ops\verify_alerts.py
python -B -X utf8 .\deploy\ops\verify_reports.py
python -B -X utf8 .\deploy\ops\test_probe.py
python -B -X utf8 .\deploy\ops\verify_retention.py
node .\deploy\ops\browser-check.cjs --archives --alerts
```

负向测试会计入真实错误率。若出现历史查询、日志检索或告警详情的错误率告警，使用 `verify_alerts.py --check-recovery` 按两个正常窗口复核。保留策略测试在临时表中核对了 6 条超期和 14 条受保护样本。

### 可选的负载与中断测试

```powershell
python -B -X utf8 .\deploy\ops\verify_load.py --cpu
python -B -X utf8 .\deploy\ops\verify_load.py --dashboard
python -B -X utf8 .\deploy\ops\verify_agent.py --offline-browser
```

CPU 测试仅在默认规则、无活跃 CPU 事件且主机空闲时进行，期间临时切换阈值。若终端意外退出，负载结束后执行 `python -B -X utf8 .\deploy\ops\verify_load.py --restore`，脚本仅识别本次演练规则，等待真实恢复后还原。接口测试固定本机目标和时长，保存观测到 `.runtime/ops/stage8`。

重启复测时先保存观测，后端恢复后在 15 分钟内完成第二次检查。核对同一历史事件、报告及堆内存点。重启期间仅独立后端短暂中断。

```powershell
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart before
pwsh -NoProfile -File .\deploy\ops\lab.ps1 restart-backend
python -B -X utf8 .\deploy\ops\verify_monitor.py --restart after
```
