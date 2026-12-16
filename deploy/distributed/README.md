# FazeMES 生产协同

日常启动默认使用本地统计，关闭事件写入。启用分布式演示后，打开「生产大屏 → 生产协同」查看统计来源、最近30个事件、报工动态、质量预警和工单完工通知。输入工单主键或点击记录中的工单ID，通过SOAP查询进度。这个ERP演示客户端复用当前登录会话，独立系统可以导入同一份WSDL。

## 1. 启动隔离演示环境

需要JDK 17、Maven、Node.js、项目指定的pnpm、Python 3.9+和Docker Compose。以下命令从仓库根目录运行。默认使用独立的 `fazemes-jzh` 项目和新数据卷。先核对该项目名与端口未被其他环境占用。首次初始化使用仓库教学数据，后续启动保留卷中的数据。

```sh
mvn -s deploy/maven-local-settings.xml -f backend/pom.xml -pl yudao-server,fazemes-statistics-service -am package -DskipTests
pnpm --dir frontend install --frozen-lockfile
pnpm --dir frontend run build:prod
python3 deploy/distributed/prepare.py
cd deploy/distributed
```

在本机受保护的 `.env` 中分别设置独立随机值 `MES_ROOT_PASSWORD`、`MES_DB_PASSWORD`、`MES_MQ_PASSWORD`，仅供新演示环境使用。不要把此文件放入构建目录或版本库。可选项有 `MES_WEB_PORT`（默认5185）、`MES_THRESHOLD`（百分数，默认95）、`MES_QUALITY_ENABLED`（默认true）。已有卷不能靠改环境变量重置数据库及队列的口令。

```sh
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

- [网页](http://127.0.0.1:5185/mes/dashboard)和[RabbitMQ控制台](http://127.0.0.1:15672/)仅绑定本机。队列管理用户名为 `fazemes`。使用有权限的演示账号登录MES。
- [生产服务WSDL](http://127.0.0.1:5185/ws/production.wsdl)提供工单进度、生产汇总、质量预警。SOAP 1.1请求发送至同源 `/ws`，携带MES签发的Bearer登录凭证和 `tenant-id` 请求头。仅在受信任内网中使用，禁止记录或分享登录头。
- `docker compose stop` 停止服务并保留卷。更新代码后重新构建、运行prepare.py和Compose。新迁移需要对已有卷单独执行。不要将生成的bootstrap.sql导入已有数据库，其中含上游初始化脚本。
- 在授权云主机部署时保留回环监听，通过内网隧道访问。公网发布前另行配置TLS、受控账号和服务间加密，关闭教学数据入口。此配置使用单台MySQL，未实现主从复制。人脸、知识图谱和外部模型沿用各自部署流程。

## 2. 已有本机开发环境

先在隔离开发库应用 `database/migrations/20261216_production_events.sql`。该脚本只新增两张表，不回填历史通知。下列变量分别传给对应进程。

| 进程 | 设置 |
| --- | --- |
| MES主系统 | `FAZEMES_EVENTS_ENABLED=true`、`FAZEMES_STATISTICS_HOST=127.0.0.1`、`FAZEMES_STATISTICS_PORT=1099` |
| 统计服务 | `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD` 指向同一隔离库，设置 `SPRING_RABBITMQ_HOST`、`SPRING_RABBITMQ_PORT`、`SPRING_RABBITMQ_USERNAME`、`SPRING_RABBITMQ_PASSWORD`，启用 `FAZEMES_EVENTS_ENABLED=true`。主系统地址 `STATISTICS_MESURL` 默认 http://127.0.0.1:48080/admin-api |
| Vite开发服务器 | `VITE_BASE_URL` 留空，`VITE_API_PROXY_TARGET=http://127.0.0.1:48080`、`VITE_STATISTICS_PROXY_TARGET=http://127.0.0.1:18081` |

启动统计服务时指定RMI客户端可达地址。注册端口1099和对象端口1100仅供内部通信，原生RMI传输不加密，不要对外暴露。跨主机应使用受保护网络。关闭分布式功能时将主系统的统计主机留空并停用事件开关，已生成的待投递记录仍然保留。

```sh
java -Djava.rmi.server.hostname=127.0.0.1 -jar backend/fazemes-statistics-service/target/fazemes-statistics.jar
```

### 工单核对

使用独立Java进程查询工单。客户端从控制台隐藏输入或标准输入读取短期访问令牌（不含Bearer前缀），写入一个全新的业务结果文件并反序列化比较。不要把令牌写进命令行、文件名或日志。下例仅用于复建过[阶段一数据](../stage1/README.md)的环境，普通新库请替换为本库工单ID。

```sh
java -Dloader.main=cn.iocoder.fazemes.statistics.OrderCheck -cp backend/fazemes-statistics-service/target/fazemes-statistics.jar org.springframework.boot.loader.launch.PropertiesLauncher 127.0.0.1 1099 1 972915 order-check.json
```

对照 `GET /admin-api/mes/pro/work-order/get?id=972915` 的ID、编码、计划量、已产量、单位。示例数量为字符串30.000000及5.000000。查无工单返回code=0且data=null，无权限返回code=403。工单查询委托MES校验权限。统计汇总每次先向主系统核对大屏权限与租户，再查询该租户已完成的报工，按报工时间统计，当天和前6天共7天。大屏在远程不可用时按原有范围本地查询。

### 现场复验

1. 在授权的隔离库运行 `deploy/verify-mes-flow.py`。普通报工通过审批后产生一条完成事件，核对前序来源、实际扣料、成品入库及工单完工。数量、领料和入库会真实写入测试库。重复核对同一流程需复用run-id。
2. 使用 `deploy/verify-mes-quality.py` 测试需检报工，审批后待检不通知。质检完成才生成报工事件。低于阈值额外生成质量预警，等于阈值不预警。关注报工单号与事件编号。
3. 设置 `MES_QUALITY_ENABLED=false`，运行 `docker compose up -d statistics`，再完成报工。观察 `mes.quality.warning` 积压，其他消费者继续运行。恢复为true并重建该服务，等待队列清空。每个队列默认两个消费线程。
4. 在测试环境向质量队列重投同一事件编号，消息内容为纯文本，类型为text/plain。报工记录和预警各仅保留一条。消费失败重试共3次，仍失败进入 `mes.dead.letter`。消息仅携带编号，数量、工单和租户全部取自已提交的数据库记录。
5. 停止统计服务，刷新大屏核对本地统计。恢复后再次刷新，对比产量、合格量、不合格量、笔数及趋势。统计服务也负责从主系统事务内写入的待发记录派送事件，停机期间记录保存在MySQL，重启后继续发送。未收到消息确认时，30秒后可重发。消费端以事件编号和通知类型去重，不执行扣料、入库或生产进度更新。

### 回归测试

```sh
mvn -s deploy/maven-local-settings.xml -f backend/pom.xml -pl yudao-server,fazemes-statistics-service -am package '-Dtest=MesProFeedbackServiceImplTest,MesProductionDashboard*Test,MesProWorkOrderLossServiceTest,ProductionOutboxTest,Statistics*Test' -Dsurefire.failIfNoSpecifiedTests=false
cd frontend
node --test tests/*.test.cjs
```

前端类型检查需要先运行一次开发服务器生成auto-imports.d.ts与auto-components.d.ts，然后执行 `pnpm exec vue-tsc --noEmit`。
