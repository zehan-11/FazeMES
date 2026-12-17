# FazeMES

在新电脑上启用人脸登录，见[本地部署步骤](deploy/FACE-LOGIN.md#在新电脑上启用本地人脸登录)。

<img src="frontend/public/fazemes-logo.svg" alt="FazeMES" width="64" height="64">

FazeMES 是基于 Spring Boot、Vue 3 和 TypeScript 的生产执行管理系统，供 Windows 本地开发和工厂业务适配使用。

## 功能范围

- **基础资料**：物料、产品、BOM、工艺路线、车间与工作站。
- **生产管理**：工单、排产、领料、报工、工序流转与完工。
- **生产决策中心**：交期风险预警、插单与加班方案仿真、质量关联、异常处置验证闭环、实时业务问答及流程瓶颈分析，详见[使用说明](deploy/PRODUCTION-INSIGHT.md)。
- **齐套缺料**：按工单 BOM、净领料及可用库存分析缺口，支持工单预占、释放和到料跟进。
- **受控作业**：SOP 审批发布、任务版本快照、步骤确认、参数及照片留痕，未完成必做步骤时拦截报工。
- **单件追溯**：SN 登记与工序过站，将已完成报工的实际耗料分摊到单件，支持按物料批次反查。
- **报表与大屏**：拖拽式 A4 报表画布、组件与白名单数据绑定、版本发布、Excel 导出与打印，以及带城市地图和 Three.js 动效的生产看板。
- **AI 与知识库**：文档上传解析、分块检索与来源引用、独立会话；支持配置 OpenAI 兼容 API Key 或本地 Ollama。
- **知识图谱**：通过 Spring Boot 查询按用户和租户隔离的 Neo4j 实体与关系，以 Galaxy View 星系图展示，支持搜索、邻居展开与来源查看；启动与配置见[知识图谱说明](deploy/KNOWLEDGE-GRAPH.md)。
- **模型网络连接**：支持系统 HTTP 代理及 OpenAI 虚拟 IP 的真实 DNS 恢复，见[连接配置与验证](deploy/MODEL-NETWORK.md)。
- **知识助手检索**：文档、图谱和混合模式，可从问题定位实体并查看一至两跳关系及来源；支持基于证据的模型问答和可点击引用，见[检索说明](deploy/GRAPH-RETRIEVAL.md)与[图谱问答](deploy/GRAPH-ANSWER.md)。
- **文档向量与问答**：发布后分批写入Neo4j，支持版本同步和恢复；文档可选关键词、语义或综合策略，按当前权限检索并生成带引用答复，界面展示命中方式和明确降级，见[使用说明](deploy/EMBEDDING.md)。
- **知识库权限与证据**：个人库仅本人，企业规则库按角色授权；文档和图谱统一校验证据来源，见[访问控制说明](deploy/KNOWLEDGE-ACCESS.md)。
- **文档建图**：知识库文档上传后解析明确关系，发布后异步写入 Neo4j，按名称与类型对齐原图谱，保留每份文档、版本、片段和原文来源；支持文件更新与历史版本、失败重试及撤回/删除清理，见[文档建图说明](deploy/DOCUMENT-GRAPH.md)。
- **Jev 异常分流试点**：异常分类、实际部门建议、人工确认与采纳记录；使用独立的 TypeSafe 密钥，详见 [Jev 接入说明](deploy/JEV-TRIAGE.md)。
- **业务助手成本查询**：按产品／工单编码查询标准及实际成本，复用价格与成本模块和独立查询权限；协作更新与 Agent 适配见[合并说明](deploy/UPSTREAM-INTEGRATION.md)。
- **客户门户**：独立客户账号、发布产品目录、订购申请审核及本客户生产进度查询。
- **人脸登录**支持员工凭当前密码录入、更新和撤销本人绑定，部门管理员可停用刷脸或要求本人重录。新版使用 PostgreSQL + pgvector 保存特征，安装和回退见[人脸登录部署说明](deploy/FACE-LOGIN.md)。
- **仓库管理**：库存、入库、出库、调拨、盘点与装箱。
- **配套管理**：质量、设备、工装夹具、班组与排班。
- **系统管理**：账号、角色、菜单、租户及本地附件存储。

当前启用 MES、系统管理和基础设施模块，并提供虚构示例数据。
前端以统一工作台为首页，业务导航按生产、质量追溯、仓库、设备工装、基础工艺和报表看板分组，常用入口按账号已有授权显示。原“MES 首页”地址跳转到工作台，人脸登录设置移至头像菜单。

“系统设置”保留已授权的账号、角色、组织、字典、公告和审计入口；菜单维护、租户套餐、第三方集成配置及“基础设施”不出现在交付导航和菜单搜索中。后台附件、配置、日志和调度服务继续供业务模块使用，原有页面地址和操作权限保留。

## Faze-UP Broky 产品示例

`BROKY-FG-V2` 是一款可调速摆头落地扇的教学制造案例，包括动力机头、立柱底座两种自制半成品和 28 种采购物料。三级 BOM 共 30 行，整机本层 17 项；采购叶子排除包装后有 24 种制造物料。三条路线共 11 道工序，只有末道关键工序经检验后产生产品库存。父工单领用半成品，子工单领用各自原料，避免重复领料。

“价格与成本”可查看 BOM 树、采购叶子汇总、版本价格、工单冻结计划及实际成本、采购入库价和销售毛利。金额均为人民币、不含税。示例预算为材料 148 元、人工 18 元、制造费用 6 元，总标准成本 **172 元**，标准售价 **299 元**；机头、底座标准成本分别为 85.50 元、31.50 元。上述金额是教学预算，并非供应商报价或实测成本。

新增迁移由启动脚本按顺序执行：`20261018_broky_cost.sql`、`20261018_broky_integrity.sql`、`20261018_broky_product.sql`。产品迁移只补缺失配置，身份冲突会中止回滚，保留后续价格和业务操作。初始仅一张 100 台父工单草稿，不预置库存、完成交易、质检结果或审批。

```powershell
python -X utf8 deploy/verify-broky-product.py
python -X utf8 deploy/verify-broky-product.py --base http://127.0.0.1:48080/admin-api
python -X utf8 deploy/verify-broky-product.py --base http://127.0.0.1:48080/admin-api --publish-demo-configuration
```

第一条离线检查配置；第二条认证后只读检查；第三条在核对内容后通过正常 API 发布教学 SOP、启用模板和物料及路线。凭据从本地 `.runtime/secrets.local.json` 读取。配置发布不表示实物已检验或认证，实际检验依据及技术参数仍需工艺和质量负责人审核。

正常流程为采购到货、来料检验与入库，确认父工单，再按其本层 BOM 分别生成 100 套机头和底座子工单。子工单完成生产、检验、入半成品仓、完工及成本结算后，才能带已确认成本投入父工单。原料入库需填写供应商批号；自制品按工单及生产日分批。工单确认时冻结本层 BOM 与价格计划；配方必须与工艺定额一致，修改使用新产品/工艺版本。排产及报工总量受工单容量和前序合格数量约束。

前序出现损耗时，可从工单列表选择“损耗结案”。系统逐工序核对投入、合格及不良数量，要求全部报工已完成、线边库存已清理、子工单已收尾，再保存结案原因、操作者和各工序证据；原计划和报工不被改写。损耗子工单按实际合格产出占用父工单需求，允许为缺口补建子工单。

不合格销售退货、生产退料、外协收货及关联不合格 IQC 的采购入库必须进入“不良隔离仓”，待检物料不得入库。隔离仓禁止销售、领料、调拨及盘亏等出库，齐套与出库选择不计入这部分库存；新租户可在仓库管理中按权限幂等初始化隔离仓。`20261019_quality_quarantine.sql` 会为能由历史实际流水可靠定位的混入库存及后续成对调拨库存加持久待核对标记，保持原数量及流水不变；无法可靠定位的异常留作人工核查。库存页“历史质量核查”可查看来源证据，普通解冻不会解除质量管控，也不代表实物已完成核对。

领料行及拣货明细保存后固定原单据归属，已完成、已取消记录不允许通过单条或批量接口改写、删除；已有领料行的草稿须先清理行，才能改挂其他工单。执行前核对全部行与明细的归属、物料和数量，再按同一组已验证明细完成库存扣减与线边入库。

销售通知支持分批履约，同一通知行的实际已发数量与未过账占用合计不得超过计划数量；出库草稿也占用额度，取消或删除草稿后释放。通知仅在每行实际出库流水足额后完成，销售退货不冲回原通知的履约数量。保存、拣货和执行均重验客户、通知归属、指定批次及必检 OQC，过账与通知状态在同一事务中提交。历史完成状态与流水不符、已删除的发货证据或跨通知错链会显示待核查并阻止继续履约；升级保留原数量与流水，不自动修平历史差异。

跨工序报工须选择本次实际使用的相邻前序报工并分配数量；草稿可暂不完整，提交和审核时核对，审核与实际扣料在同一事务中冻结来源。待检报工也占用已消耗的来源份额。批次追溯根据冻结来源链连接各工序实际耗料与最终产出，支持分流和合流；同一库存批次可能汇总多次报工，不能据此声称单件精度。历史已扣料报工保留缺证标识，既有草稿须补齐来源后才能提交。

实际成本取自真实入库价格、FIFO 耗料及各工序实际工时/费用。缺失依据显示“待核定”，不会用标准价补齐。零费用须明确录入，误录工时可带原因撤销并保留审计记录；结算后禁止修改。历史库存没有价格依据时保留不完整成本。前序损耗结案后，需有成本结算权限的人员填写依据，明确核定“全部实际投入成本由合格产出吸收”，再另行结算；缺少成本证据、没有合格产出或存在末序不良时不能按此规则核定。末序不良的报废、返工和分摊仍需完整处置，不能将不良品计入合格品分母。销售退货目前缺少原出库行关联，退货成本同样保留待核定；单张出库毛利不等于含退货的财务净销售报表。客户门户仅展示参考售价，不暴露内部成本及毛利。

## 环境要求

当前启动脚本面向 Windows。以下工具需要安装并加入 `PATH`：

| 工具       | 版本要求                    |
| ---------- | --------------------------- |
| Git        | 可使用 `git` 命令           |
| JDK        | 17                          |
| Maven      | 3.9.x                       |
| Node.js    | ≥22.13.0，推荐 24 LTS       |
| pnpm       | 11.25.0，按下方命令安装     |
| Python     | 3.12+                       |
| PowerShell | 7.2+，使用 `pwsh` 命令      |
| MySQL      | 8.0，安装服务端和客户端程序 |

MySQL 程序需位于 `C:\Program Files\MySQL\MySQL Server 8.0\bin`，当前脚本按此位置查找程序。首次安装和启动需要访问 npm、Maven 仓库、PyPI 及 GitHub；脚本自动准备 Redis 和人脸模型运行时，并校验模型摘要。

Java 优先使用 `JAVA_HOME\bin\java.exe`，未设置 `JAVA_HOME` 时从 `PATH` 查找；Maven、Node.js 和 PowerShell 从 `PATH` 查找。`JAVA_HOME` 如已设置，必须指向有效的 JDK 17 安装目录。`deploy/machine-local.ps1` 也使用这些环境变量，不再依赖某位开发者的用户目录。

## 首次启动

在 PowerShell 7 中依次执行：

```powershell
git clone https://github.com/ColdneonG/FazeMES.git
cd FazeMES

npm install --global pnpm@11.25.0
python -m pip install -r deploy/requirements.txt
pnpm --dir frontend install --frozen-lockfile

mvn -B -ntp -f backend/pom.xml -pl yudao-server -am package -DskipTests
pwsh -NoProfile -File deploy/start-local.ps1
```

首次启动脚本会创建本地 MySQL 实例、导入初始化 SQL 和示例数据，并启动 Redis、本地人脸服务、后端及 Vite 前端。已有安装仅恢复服务和应用增量迁移。客户账号与产品目录需在“客户门户管理”中开通、发布；模型 API Key 在“AI助手与知识库”的模型配置中填写。项目已移除模型计费和累计配额拦截，配置有效模型及密钥后即可使用；服务商自身的额度、速率和上下文限制仍适用。

| 项目     | 默认值                             |
| -------- | ---------------------------------- |
| 前端     | <http://127.0.0.1:5173>            |
| 后端 API | <http://127.0.0.1:48080/admin-api> |
| 租户     | 示例企业                           |
| 管理员   | `admin` / `MesLocal@2026`          |

以上账号仅用于本机开发环境。服务监听回环地址；MySQL、Redis 分别使用 3308、6381 端口。

## 日常开发

完整功能演示的角色准备、Broky 教学主线、90 分钟流程和专项功能清单，见[演示手册](deploy/DEMO-GUIDE.md)。

**双击重建并启动：**运行仓库根目录的 [`重置业务数据并保留配置.cmd`](重置业务数据并保留配置.cmd)。脚本自动准备本机 MySQL 和 Redis，完整备份后重建测试数据库，生成并校验完整测试数据，再启动后端、前端和人脸服务，最后打开浏览器。首次原库备份永久保留，后续自动备份压缩保存；仅在数据验收及全部服务启动成功后清理，保留最近 3 份，失败时不清理旧备份。每次运行都会替换旧业务数据和测试账号，保留管理员密码、本地管理员人脸凭据、业务助手及 JEV 模型配置；运行过程和失败原因保存在 `.runtime/logs/reset-and-start-*.log`，结束时窗口会保留结果。

需要清理旧演示记录并准备完整验收场景时，使用[测试数据设计与操作说明](database/TEST-DATA.md)。`deploy/reset-test-data.ps1` 会先完整备份本机专用数据库，再替换旧业务数据和测试账号，生成生产、质量、仓储、设备、排班、门户及报表场景，并校验关系、库存流水、成本与权限；原管理员密码和系统结构保留。

以下命令均在仓库根目录执行：

- 启动：`pwsh -NoProfile -File deploy/start-local.ps1`
- 停止：`pwsh -NoProfile -File deploy/stop-local.ps1`
- 更新代码或后端修改后：运行 `pwsh -NoProfile -File deploy/start-local.ps1 -Build`。已有安装先校验工具与配置并备份旧 JAR，再停止受管理后端、执行待应用的数据库迁移、构建和启动新后端，避免旧代码在质量核查和结构升级期间继续写入，也避开 Windows 对运行中 JAR 的文件锁。
- 仅重建并重启后端（MySQL 和 Redis 已运行）：`pwsh -NoProfile -File deploy/restart-backend.ps1 -Build`。

前端使用 Vite 热更新。本地运行配置、随机密码、MySQL 数据、附件和日志保存在 `.runtime/`，该目录不提交 Git。

迁移或构建失败时后端保持停止，数据库及其他服务继续保留。修复后再次运行 `-Build`；仅在确认兼容已应用迁移时，才可恢复 `.runtime/backups/yudao-server.previous.jar`。备份仅在此前存在可运行 JAR 时生成。日常恢复启动也会先停止受管理后端，再执行迁移和重新启动。

更新前请使用 MySQL 备份工具备份 `yudao_mes`，并另存本地配置。已有安装的日常启动只复用原数据，并通过 `fazemes_schema_migration` 的文件名和 SHA-256 记录顺序执行待应用迁移，不再导入初始化 SQL 或示例数据。同日迁移按声明的先决依赖排序，例如 Broky 产品配置会等待成本和受控 SOP 表就绪。已执行迁移的内容如有变化会中止，请添加新迁移文件。`-InitializeDatabase` 只用于显式的首次初始化或配置修复，不是日常升级命令；已有数据但配置不完整时，默认启动会报错，不会自动重新导入数据。

正常启动和恢复启动会同时运行独立的数据库备份进程，按 **Asia/Shanghai 每日 02:00** 生成完整逻辑备份，周日标记为周完整备份；首次启动或错过时间时补做最近一个到期时点。同一时点只保留一次有效执行，备份失败下一轮重试，不阻塞业务就绪等待。停止项目时先结束备份进程及其正在运行的导出，再停止数据库。备份位置为 `.runtime/backups/operations`，至少保留 30 天，并保留最新日备份与周备份；它与重建测试库的首次永久恢复点及最近 3 份政策相互独立。

```powershell
pwsh -NoProfile -File deploy/operational-backup.ps1 -Action Run       # 到期时补做；重复执行不重复导出
pwsh -NoProfile -File deploy/operational-backup.ps1 -Action Verify    # 校验全部运维备份，不连接数据库
pwsh -NoProfile -File deploy/operational-backup.ps1 -Action Status    # 查看最近一次调度结果
pwsh -NoProfile -File deploy/operational-backup.ps1 -Action TaskPlan  # 只输出无人登录任务配置
```

默认进程随当前 Windows 会话运行。需要在无人登录时备份，可在管理员 PowerShell 中执行 `deploy/operational-backup.ps1 -Action InstallTask`，注册本项目专属的 SYSTEM 任务；使用 `-Action RemoveTask` 移除。任务固定 Python、脚本及工作目录的绝对路径，按上海时间 02:00 触发，错过后补跑，失败后重试，MySQL 必须由运行环境保持可用。凭据只从本机 MySQL 配置文件读取，安装时限制该文件和备份目录的 ACL，不写入任务参数或日志。日常启动不会自动注册系统任务。详细校验和恢复条件见 [数据库说明](database/README.md#运维数据库备份)。

## 数量与排产约束

工单、BOM、排产、检验、仓储、SN分摊及门户订购的业务数量采用十进制文本处理，支持最多14位整数和6位小数。数量接口响应保留精确字符串，客户端不要先转为JavaScript `Number` 再保存；金额、尺寸、百分率和整数计数继续遵循各自接口定义。单件分摊、废品合计及可用数量比较使用精确运算，微量和大数不会在表单中被两位小数控件截断。

排产新增和甘特调整会在保存时检查工作站、所属车间及计划开始时刻的资源可用性。人员使用已确认排班，设备、工装和账号使用当前有效状态；未绑定具体人员或台账时显示未限制说明。该检查不保证未来整个任务时段的资源情况，实际作业与报工仍重新核验。保存前的资源与时间检查会提示同工作站重叠及结束—开始前序冲突，甘特批量调整同时核对本次拟提交方案；按设计保留人工确认时间重叠的方式，不自动移动其他任务。

## 会话与业务附件访问

在线会话清单不返回访问令牌或刷新令牌。旧 `/system/oauth2-token/delete` 接口改用记录 `id`，批量接口使用 `ids`；登录及普通注销接口的认证方式不变。注销、停用和管理员强退后，关联媒体访问也立即失效。

本地业务附件保留原URL，浏览器登录、刷新和重新进入页面时建立并续期600秒的只读媒体会话。凭据通过HttpOnly、SameSite=Strict Cookie传输，HTTPS下启用Secure；媒体Cookie仅用于文件GET，不授权上传、删除或其他业务写入。部署采用同源或同站点反向代理，跨站环境需相应部署适配，不能以恢复匿名下载替代认证。外部对象存储需使用私有桶；此保护覆盖应用代理的本地附件通道。

本地、FTP和数据库存储使用后端上传接口，不接受客户端自行登记已有路径。S3直传由服务端预签名接口返回短期一次性 `uploadTicket`；客户端完成PUT后携带票据登记成功，才能发布文件URL。票据绑定租户、存储配置、路径及文件名，失效或重复登记时应重新发起上传。

`20261025_file_tenant_access.sql` 根据可验证的创建用户回填历史文件租户，不猜配来源不明的附件。迁移后 `tenant_id IS NULL` 的文件默认不能读取，管理员使用 `SELECT id,creator,path FROM infra_file WHERE tenant_id IS NULL;` 定位，并核对真实业务引用后逐条确认归属，不应把全部历史附件直接归入某个默认租户。新上传文件使用 `tenant/{id}/` 独立路径，避免跨租户同名覆盖。

## 数据库读写分离、缓存与负载均衡（课程加固）

本地开发默认仍是单实例。新增了一套可选的本地集群脚本，对应课程中的缓存、MySQL 读写分离、Nginx 负载均衡和安全管理要求，详细步骤、算法切换、验证命令与安全基线见[数据库优化与安全管理](deploy/cluster/README.md)。

- **读写分离**：`deploy/cluster/setup-mysql-replication.ps1` 以 GTID + ROW 启动主库（3308）并创建只读从库（3309），自动克隆 `yudao_mes` 和复制账号。工单、任务、报工、物料、计量单位、物料分类的分页/聚合查询通过 `@DS(SLAVE)` 读从库；写入和单条强一致读取保持主库。
- **缓存**：计量单位、物料分类按主键缓存到 Redis 30 分钟，写操作主动失效；缓存键自动带租户信息。
- **负载均衡**：48080 与 48180 两个 Spring Boot 实例（内嵌 Tomcat）由 Nginx 8088 分发，支持轮询、最少连接、IP 哈希；集群前端入口为 <http://127.0.0.1:5188>。Nginx for Windows 需单独准备，脚本通过 `-NginxExe` 指定。
- **安全管理**：补齐 16 个 MES 接口权限；登录按用户名、短信按手机号在 Redis 中限流；模拟登录默认关闭、Druid 未鉴权监控页关闭；新增 `application-prod.yaml` 生产安全覆盖；数据库/Redis 最小权限与安全配置示例见 `deploy/cluster/security/`。
- **索引优化**：`database/migrations/20261217_read_write_security_indexes.sql` 为工单、任务、报工高频列表查询增加租户复合索引。

```powershell
# 1. 应用新代码：已有安装先重建；全新安装用 deploy/start-local.ps1 -Build
pwsh -NoProfile -File .\deploy\resume-local.ps1 -Build
# 2. 配置/重新克隆主从（会先停止应用；完成后从库会在普通启动时自动拉起）
pwsh -NoProfile -File .\deploy\cluster\setup-mysql-replication.ps1
# 3. 启动主栈，再启动负载均衡集群（按需替换 nginx.exe 路径）
.\普通启动.cmd
pwsh -NoProfile -File .\deploy\cluster\start-load-balancer.ps1 -Algorithm least-conn -NginxExe 'C:\nginx\nginx.exe'
# 4. 验收复制、只读账号、路由日志、Nginx 分发和安全响应头
pwsh -NoProfile -File .\deploy\cluster\verify-cluster.ps1
```

`重置业务数据并保留配置.cmd` 会破坏原复制位置，重置后需执行 `setup-mysql-replication.ps1 -ReinitializeReplica`。只停止集群附加进程使用 `deploy/cluster/stop-load-balancer.ps1`，全部停止仍使用 `deploy/stop-local.ps1`。

## 目录结构

```text
backend/    Spring Boot 后端
frontend/   Vue 3 管理端
database/   初始化 SQL、示例数据与迁移脚本
deploy/     本地启动脚本及辅助工具
.runtime/   本地运行数据，启动后生成
```

## 当前限制

本项目处于本地开发与适配阶段。实际质检标准、设备采集、现场终端、打印及 ERP 接口仍需结合工厂需求适配。报表设计限于内置数据集；大屏按现有业务记录统计。库存出库禁止负数，线边库存和预占按工单隔离；Redis 使用无持久化的开发配置。

知识库当前使用 BM25 词法检索，生成回答需要配置模型服务。业务 Agent 可查询真实工单、设备、库存、单据流水和成本，下载工单 Excel 快照，并在核对确认后创建异常、推进异常闭环。权限、租户隔离、正常状态流转和执行审计继续生效，详见 [Agent 业务使用说明](deploy/AGENT-BUSINESS.md)。扫描 PDF 需要先做 OCR。人脸核验不含硬件活体检测，需要本人在页面授权摄像头并完成录入。

## 来源与许可

后端基于 [ruoyi-vue-pro](https://github.com/YunaiV/ruoyi-vue-pro)，前端基于 [yudao-ui-admin-vue3](https://github.com/yudaocode/yudao-ui-admin-vue3)，上游代码分别保留 [后端 MIT 许可](backend/LICENSE)和[前端 MIT 许可](frontend/LICENSE)。Logo 等第三方素材的来源见[资源声明](frontend/public/ASSET-SOURCES.json)。

云枢功能参考与适配范围见[来源记录](THIRD-PARTY-SOURCES.json)，人脸模型许可保存在 [face-auth/licenses](face-auth/licenses)。

本 README 的原创说明内容采用 [CC BY-NC-SA 4.0（署名—非商业性使用—相同方式共享）](https://creativecommons.org/licenses/by-nc-sa/4.0/deed.zh-hans)。引用、转载或改编时，请署名 **FazeMES**，附上[本仓库链接](https://github.com/ColdneonG/FazeMES)和协议链接，标明修改，并遵守非商业性使用及相同方式共享要求。其他文件按各自的许可声明使用。
