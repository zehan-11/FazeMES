# 第 1 阶段 · 工单查询与测试数据

2026-12-14 在本机 `xxy` 的 `e512b609` 业务代码上核对了浏览器页面、分页与详情以及独立客户端。2026-12-15 在同一隔离副本补齐需检工单的物料，复验接口、工序和库存。仅测试库发生备料入库与领料，未提交报工、审批报工、执行质检或扣减报工用料。未进入第 2 阶段。

[组员跟进清单](TEAM.md) ｜ [浏览器截图](work-order.jpg) ｜ [脱敏请求、响应与工序输入](samples.json) ｜ [独立客户端](verify.py) ｜ [启动和恢复](lab.ps1) ｜ [建库准备](prepare.py)

## 1. 在本机复验

使用 PowerShell 7.4 以上版本，工作目录是含 `deploy` 的 **FazeMES 内层仓库**。本机已准备好样例和恢复点。若 5185 已在运行，直接执行第 2 条命令。

```powershell
pwsh -NoProfile -File .\deploy\stage1\lab.ps1 start
python -X utf8 .\deploy\stage1\verify.py
```

- 需要让父终端保持运行的环境，在 `start` 后加 `-KeepAlive`，另开终端执行校验。冷启动 Vite 可能需要几分钟，等脚本输出地址。端口冲突时脚本停止，不会接管别的服务。
- [打开原生产工单页](http://127.0.0.1:5185/mes/pro/work-order)。租户为「华辰精工测试工厂」，本机测试账号 `stage1admin` 和 `stage1guest` 的随机口令在 `.runtime/stage1/accounts.local.json`。若登录后回到工作台，点「生产工单」。
- 用有查询权限的账号在「工单编码」输入 `TST-MFG-PROGRESS`，按回车。把表格的横向滚动条拖到中间偏右，核对工单编码、单位、工单数量和已生产数量。点编码查看详情。详情里的「去排产」会打开 `/mes/pro/task?workOrderId=972915`，无需新增或保存。
- 默认命令只登录、查询和登出，要求处于**已备料、未新增报工**的初始状态，写入本机 `.runtime/stage1/verified.json`。它检查三类响应、三个工单的页面代理数据、工位、前序、SOP、待审待检、工序 BOM、归属本工单的可用线边库存和检验模板。浏览器目视检查单独进行。
- **仅比对实时查询**用 `python -X utf8 .\deploy\stage1\verify.py --query-only`。写入 `.runtime/stage1/query.json`，不覆盖完整复验记录。仍校验权限、三类响应、五个字段、计划量与六位小数格式。已产量按同一时点的详情和分页比对，后续报工后可复用。核对期间暂停对同一工单的并发写入。

![主单原始页面，工单数量 30.000000，已生产数量 5.000000](work-order.jpg)

## 2. REST 约定与实测

`GET /admin-api/mes/pro/work-order/get?id=972915`。必填参数 `id` 为 Long 型主键。使用 `tenant-id: 1` 和 `Authorization: Bearer <redacted>`。权限为 `mes:pro-work-order:query`。两个测试账号都实际登录，通过 `/system/auth/get-permission-info` 核对是否具有该权限。无权限测试使用已登录、无角色的账号。

| 情况 | id | HTTP | 外层 code | data | msg |
|---|---:|---:|---:|---|---|
| 有权限 | 972915 | 200 | 0 | 工单对象 | 空字符串 |
| 无权限 | 972915 | 200 | 403 | null | 没有该操作权限 |
| 有权限，主键不存在 | 999999999 | 200 | 0 | null | 空字符串 |

先看 HTTP 和外层 `code`。外层非零时按错误处理。外层为零且 `data` 明确为 `null` 时，显示未找到。只有拿到对象后才读取 `data.code`。[脱敏记录](samples.json) 隐去了请求令牌，成功响应只保留核对字段。

源码入口为 [MesProWorkOrderController.java](../../backend/yudao-module-mes/src/main/java/cn/iocoder/yudao/module/mes/controller/admin/pro/workorder/MesProWorkOrderController.java)、[MesProWorkOrderRespVO.java](../../backend/yudao-module-mes/src/main/java/cn/iocoder/yudao/module/mes/controller/admin/pro/workorder/vo/MesProWorkOrderRespVO.java)、[MesDecimalResponseAdvice.java](../../backend/yudao-module-mes/src/main/java/cn/iocoder/yudao/module/mes/framework/web/MesDecimalResponseAdvice.java) 和 [原工单列表](../../frontend/src/views/mes/pro/workorder/index.vue)。

| 交接字段 | 主单实际 JSON 值 | 页面证据 |
|---|---|---|
| `data.id` | `972915` | 表格没有 ID 列，详情 GET 的参数和排产跳转参数均为 972915 |
| `data.code` | `"TST-MFG-PROGRESS"` | 工单编码 |
| `data.quantity` | `"30.000000"` | 工单数量 |
| `data.quantityProduced` | `"5.000000"` | 已生产数量 |
| `data.unitMeasureName` | `"件"` | 单位 |

数量在 Java 中使用 BigDecimal，本次响应保留六位小数的字符串。读取时保留原始文本，运算使用 `Decimal(text)` 或 `new BigDecimal(text)`，不要经由浮点数。复验时还会检查字段类型及详情与分页的原文。页面查的是 `/mes/pro/work-order/page`，点编码才调用 `/get`。按编码查询可能匹配子单，务必再按 ID 确认。

浏览器核验时，22:33:53 按编码筛选，22:34:30 打开详情，22:34:41 跳至排产。测试后端日志依次记录了 `page?code=TST-MFG-PROGRESS`、`get?id=972915` 和同一 ID 的读取。数量、单位均在列表可见，详情显示计划量和需求日期。

## 3. 供后续复用的样例

日期取 `requestDate`，按北京时间解释毫秒时间戳。车间按生产任务 → 工作站 → 车间关联，工单详情没有独立的车间字段。以下工单均为已确认，三个工位均返回可用。

| 用途 | 工单 ID 和编码 | 计划 / 已产 | 车间 | 需求日期 | 任务 / 路线 / 工序 / 工位 ID |
|---|---|---|---|---|---|
| 主验收、关键免检 | 972915 · TST-MFG-PROGRESS | 30 / 5 件 | 教学试制车间 900001 | 2026-11-17 | 28 / 900001 / 900002 / 900002 |
| 关键需检 | 972977 · S1-PQC-001 | 4 / 0 件 | 教学试制车间 900001 | 2026-12-21 | 76 / 972104 / 972112 / 980007 |
| 落地扇查询 | 972922 · TST-BROKY-ORDER-A | 100 / 0 台 | Broky装配车间 972001 | 2026-12-05 | 75 / 972101 / 972101 / 972101 |

- **主单可用于下一次只读对照。** 任务 28「组件装配」是关键免检工序。工单与任务各余 25 件。前序报工 29 合格 10 件，已分配 5 件，可分配 5 件。每件消耗物料 900102 共 4 件，专属线边库存 96 件。当前样例上限为 **5 件**，建议先用 1 件，来源填 `[{"sourceFeedbackId":29,"quantity":"1.000000"}]`。已核对必做 SOP 无未确认项。
- 任务 76「测试·精加工与尺寸全检」是首道关键需检工序，来源留空。旧单 972939 的 6 件已全部待检，保持原状。副本内的 972977 排产 4 件，专属线边库 900101 有 **4 件**，每件消耗 1 件。成品检验子类型为 `5`，模板 `986004`，指标 `986006`。两张关键工单的数量调整均为 0，工位可用。以上为报工前检查结果。
- 落地扇工单原本未排产，仅在副本补了 4 台结构总装任务。它是非关键免检首序，`FG-10-CHECK` 仍需操作者确认，未代签。可直接查工单，不能据此认定已能完成报工。筛选编码还会出现两个单位为「套」的子单，父单单位为「台」。

可复用的输入为 `samples.json` 的 `cases[0].response.data`、`pageViaProxy` 和 `samples`。关键工序的 `materials` 包含单位用量、可用线边库存和样例上限，字段只用于测试记录。原业务接口、权限和页面均未变化。

### 12 月 15 日备料复验

| 实测环节 | 结果 |
|---|---|
| 领料前 | 972977 线边库存 0，齐套分析缺 4 件。原料仓旧批次 986215 的 8,953 件全部被预占。首次领料被业务码 `1047100003` 拦截，没有出库流水。获准后只取消了本次测试单 54，状态为 5。 |
| 入库及领料 | 通过现有入库单 `S1-RCV-PQC-001`（986050）补入 4 件。按入库行返回的批次 986304 领料，有效单为 `S1-ISS-PQC-002`（55）。流水共三笔，原料仓 +4、原料仓 −4、工单 972977 线边库 +4。齐套分析返回 `ISSUED`，缺料项 0。 |
| 防重复 | 再跑 `--prepare-materials`，入库、有效领料各一张。工单 972919 和 972920 针对旧批次的预占仍分别为 40、8,913 件。三笔流水、工单产量和 84 条报工记录均未变。 |
| 只读复验 | 完整检查和 `--query-only` 均通过。三个响应与原脱敏记录一致。本轮未重新做浏览器目视检查。 |

还原后内部自增 ID 可能改变。查入库、领料用单号，查批次用入库行实际返回的 `batchId`。无需复现旧单 54 的取消。备料命令只对本机已校验的初始样例生效，不会释放其他工单的预占。遇到未完成的领料单、已有报工或库存不符时先核对单据，不要手工改库存。

## 4. 环境、恢复与回退

| 环境 | 页面 → 后端 | MySQL | Redis |
|---|---|---|---|
| 既有 xxy | 5173 → 48080 | 3308 / yudao_mes | 6381 / DB 0 |
| 既有 main | 5174 → 48081 | 3308 / fazemesmain5174 | 6381 / DB 14 |
| 本次独立测试 | 5185 → 48085 | 3325 / fazemes_stage1 | 6395 / DB 0，独立进程 |

- 起始 xxy 干净，main 与 xxy 指向同一提交。保留 main 原有的 `deploy/start-face-local.ps1` 修改和两个未跟踪日志。两套演示端口检查时均未监听，未启动或重启。两套工单表文件和相应配置前后哈希相同。
- 复用本机 JDK 21.0.12.1、Maven 3.9.11 离线缓存、Python 3.13.7、MySQL 8.0.43、Redis 5.0.14.1、Node 26.13.1、Vite 8.1.4。旧 JAR 早于后端最新提交，改为在 `.runtime/stage1/src` 构建当前提交，Maven 打包成功，跳过完整测试套件。前端复用现有 node_modules，源码、生成文件和 Vite 缓存单独存放。
- 新建测试环境时，`start` 需要本机原有 `.runtime/backups/operations/ops-20261128-020000-daily-4557c6c17954.sql.gz`、`.runtime/redis-bin`、`.runtime/tools/apache-maven-3.9.11`、前端依赖和上述工具。脚本校验压缩包和 SQL 的 SHA-256，载入所需表，排除旧令牌、人脸数据、模型配置等，独立生成本地测试账号。数据库和密钥不会随 Git 分发，空白机器尚未验证。
- 旧备份缺少 `mes_face_cleanup`，仅在副本应用项目现有 `database/migrations/20261127_face_versions.sql`，共 260 张表。首次启动发现设备保养任务因 `creator` 为空失败，仅在本环境设置 `mes.dv.tasks.enabled=false`，未修复设备模块。Quartz 不自动运行。未启动人脸、图谱等外部服务，首页图谱读取不可用。
- 已有环境用 `start` 复用原测试库和已构建源码。若后续改动业务代码，先核对启动时输出的构建版本与 `.runtime/stage1/src.commit`。首次建立新副本时在启动后执行以下三条。保存前先退出网页账号，脚本拒绝覆盖已有恢复点。最后一条仅在指定副本补入和领用 4 件，日常查询不需要执行。

```powershell
python -X utf8 .\deploy\stage1\verify.py --prepare-samples
pwsh -NoProfile -File .\deploy\stage1\lab.ps1 save
python -X utf8 .\deploy\stage1\verify.py --prepare-materials
```

**只想结束演示时仅执行首条。** 恢复会覆盖独立样本库中的同名表，先确认可放弃恢复点之后的测试改动。原恢复点在领料前。若要退回 12 月 14 日状态，执行前两条即可。若要重新备料并验收，再执行后两条。

```powershell
pwsh -NoProfile -File .\deploy\stage1\lab.ps1 stop
pwsh -NoProfile -File .\deploy\stage1\lab.ps1 restore
python -X utf8 .\deploy\stage1\verify.py --prepare-materials
python -X utf8 .\deploy\stage1\verify.py
```

- 恢复文件为 `.runtime/stage1/baseline.sql`，本次 SHA-256 为 `289029623cdce32529384a8b84ee1f060bf3ebe6c37512b123845805488aed00`。启动前核对哈希，导入前核对端口、库名和数据目录。仅还原专用库，独立内存 Redis 随重启清空。SQL 与口令均只在本机保存，勿外发。
- **12 月 14 日实际恢复通过。** 22:30:28 留存恢复前结果，停掉独立四进程、还原、重启。重新登录前旧访问和刷新令牌各 0 条，报工记录仍为 84 条。22:32:03 再跑校验，除检查时间外，三类请求、五个字段和三组样例全部一致。12 月 15 日保留原恢复点，校验哈希未变。本轮使用已有测试副本完成备料，未覆盖测试库重跑还原和备料的完整组合。
- 回退本阶段仓库改动时先停测试环境，再在 xxy 执行 `git revert <本阶段提交哈希>`。该操作仅撤销本目录，独立副本仍在忽略目录中。不需要恢复演示库。代码回退命令未实际执行。
