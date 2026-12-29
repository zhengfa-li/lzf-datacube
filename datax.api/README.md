# datax.api

Java 25、Spring Boot 4.2.1、MyBatis-Plus 3.5.19、Jackson 3、Spring Security、MySQL 元数据库。单实例运行，无注册中心和 Redis。工程只通过 HTTP 调用 datax.service。MyBatis 和 MyBatis-Spring 由 MyBatis-Plus 的 Spring Boot 4 Starter 引入。服务使用构造器注入，实体类使用标准 JavaBean 访问方法。

将 `JAVA_HOME` 和 `PATH` 切到 JDK 25，在本目录执行 `..\mvnw.cmd package`，再执行 `java -jar target/datax.api.jar`。单独启动时默认监听 127.0.0.1:8090。若管理库或业务库的 MySQL 版本低于 8.4，在仓库根目录执行 `.\mvnw.cmd -Plegacy-mysql clean verify`，统一构建 API 和执行器。两端共用[驱动版本配置](../config/datax-jdbc.properties)，构建时由[父 POM](../pom.xml)写入版本。

| 环境变量 | 作用 |
| --- | --- |
| API_PORT | HTTP 端口，默认 8090 |
| DATAX_ADMIN_USER、DATAX_ADMIN_PASSWORD | 工作台单账号，默认 admin / admin。无用户表或角色配置 |
| DATAX_PARALLELISM | 工作流并发数，正整数，默认 2。与执行器设置一致 |
| SPRING_DATASOURCE_URL | 管理库的完整 JDBC 地址，默认连接已有的 `localhost:3306/datax`，不自动建库 |
| DB_USER、DB_PASSWORD | 管理库账号和口令，默认 root、空口令 |
| DATAX_WORKER_URL | 执行器基地址，默认 http://127.0.0.1:8091 |
| DATAX_KEY_FILE | 连接密钥文件，默认 .runtime/source.key。备份时应与数据库分开保存 |

连接已有管理库后，`src/main/resources/schema.sql` 会补齐缺失的表。升级现有库时会为 `t_task_run` 补充物理目标摘要 `target_key`、自动检测截止时间 `quality_deadline` 和两个轮询所用的普通索引。大表请预留建索引时间，并确保启动账号有相应 DDL 权限。应从本项目目录启动，以使用同一密钥。

## REST 接口

前缀为 `/api`。统一响应包含 code、message、data，code 为 0 表示成功。

除健康检查和会话入口外，业务请求需要登录。客户端需保留 `DATAX_SESSION` Cookie。先请求 `GET /auth/current` 取得 `data.csrfToken`，所有写请求均在 `X-CSRF-TOKEN` 头中发送该值。登录成功后重新获取令牌。未登录访问业务数据返回 HTTP 401，令牌无效返回 HTTP 403。会话保存在 API 进程内，闲置 30 分钟失效。PowerShell 调用示例见 [session.ps1](../scripts/session.ps1)。

| 请求 | 说明 |
| --- | --- |
| GET /health | 显示执行器运行环境是否就绪 |
| GET /auth/current | 当前账号 username 和 csrfToken，未登录时 username 为空 |
| POST /auth/login | 表单提交 username、password，使用 application/x-www-form-urlencoded |
| POST /auth/logout | 清除登录会话和会话 Cookie |
| GET /home/summary | 可选 projectId，返回资源数、待处理数、近 7 天统计、实时状态和全局执行器容量。省略时汇总全部有效项目 |
| GET /home/runs | 可选 projectId，返回最近启动的 10 条任务实例 |
| GET /home/alerts | 跨项目或按 projectId 查询，支持 kind、handled、date、query 和分页 |
| PUT /alerts/{id}/handling | 传告警所属 projectId，标记已处理。保持原实例状态和写入占用 |
| GET /schedules/preview | 传 URL 编码的六段 cron，返回未来 5 次触发时间 time 和业务日期 businessDate |
| PUT /tasks/schedules | 传 projectId、enabled 和 1 至 50 个含 id、configVersion 的 items。每个任务独立提交，返回 id、success、message |
| GET /operations/trends | 传 projectId，返回截至北京时间今天的 7 天统计，按启动日升序，空日补零 |
| GET /projects | 项目列表 |
| GET /sources、/layers、/assets、/tasks | 传入 projectId 分别查看数据源、分层、目录和任务 |
| POST /资源、PUT /资源/{id}、DELETE /资源/{id} | 新建、编辑及逻辑删除 |
| POST /sources/{id}/test | 验证连接与模式 |
| GET /sources/{id}/impact?projectId=... | 返回原地址 endpoint、关联资产 assets、任务 tasks、工作流 workflows、占用状态 busy 及确认凭据 token |
| PUT /sources/{id}?impactToken=... | 更换有引用的主机、端口、数据库或 PostgreSQL 模式时，传入预览返回的 token。保存时复核原地址、引用和占用状态 |
| GET /sources/{id}/tables | 物理表列表 |
| GET /sources/{id}/columns、/sources/{id}/preview | 传入 table 获取列或样本 |
| POST /tasks/sql-inspection | 传 projectId、sourceId、querySql、targetId、targetTable、writeMode 和 mappings，返回 sourceTables、columns、mappings 和 warnings |
| GET /tasks/{id}/preview | 查看脱敏 DataX 作业 |
| GET /workflows、GET /workflows/{id} | 按 projectId 获取定义列表，或按编号获取定义 |
| GET /workflows/{id}/preflight | 只读预检已保存定义，返回手动运行业务日 businessDate、整体 errors 和各节点的 taskId、taskName、errors、warnings。不会创建实例或修改位点 |
| POST /workflows、PUT /workflows/{id}、DELETE /workflows/{id} | 创建、编辑、逻辑删除工作流 |
| POST /workflows/{id}/runs | 手动启动包含独立运行状态的工作流实例 |
| GET /workflow-runs、GET /workflow-runs/{id} | 按 projectId 和可选 workflowId 查询最近 100 个实例，或按编号查节点快照 |
| GET /workflow-runs/latest | 传入 projectId 获取每个有效工作流的最新实例摘要，返回 workflowId、status 和 startTime |
| PUT /workflow-runs/{id}/cancellation | 取消工作流及在途子任务 |
| POST /workflow-runs/{id}/resume | 普通失败续跑，存在 qualityBlocked 节点时拒绝重复派发 |
| POST /workflow-runs/{id}/recheck | 对原同步成功、强规则阻断的节点复检。未通过只归档结果，通过返回 triggerType 为 RECHECK 的新实例 |
| POST /backfills/{id}/recheck | 对单任务补数据中 qualityBlocked 为 true 的失败批次按原实例复检。通过则从下一日建立续批，末日直接登记完成。未通过只归档结果。普通执行失败仍用 POST /backfills/{id}/resume |
| GET /tasks/{id}/quality | 规则和检测结果。runId 指自动检测对应的同步实例，recheckOfRunId 指复检对应的原同步实例 |
| POST /tasks/{id}/quality/rules | 保存普通规则或对账规则。修改用 PUT /tasks/{id}/quality/rules/{ruleId} |
| POST /tasks/{id}/quality/check | 可传 businessDate 手动校验，记录结果，不推进工作流 |
| POST /tasks/{id}/runs | 创建手动运行实例，重跑使用新实例编号 |
| GET /runs | 按 projectId 和可选 taskId 查询最近 200 次运行 |
| GET /runs/latest | 传入 projectId 获取最新实例摘要。lastSuccessTime 单独统计最近同步成功时间，无成功记录时为空 |
| GET /runs/{id} | 查看实例、日志及统计 |
| PUT /runs/{id}/cancellation | 幂等提交取消请求，轮询至终态 |
| POST /runs/{id}/confirm-stopped | 仅限 UNKNOWN。人工核实已停止后按失败结束，保留日志和原位点 |

派发完成后，执行器持续 12 秒返回 404 时实例进入 `UNKNOWN`。该状态占用原任务和目标表，暂停关联工作流分支和补数据。确认停止前应核查实际 DataX 进程及已提交批次。网络暂时不可用时继续对账。自动重试只接受执行器明确报告的可重试错误码。

工作流请求包含 projectId、name、description、cron、enabled、nodes、edges。节点由 id、type（START、TASK 或 END）、x、y 和任务节点的 taskId 组成。边的 source 和 target 指向节点 id。子任务 triggerType 为 WORKFLOW。节点实例编号 runId 可用于查看任务运行日志。

运行实例记录 configVersion 和定时触发的 plannedTime。任务 lowerBound、upperBound 为字符串。通过 GET /versions/diff 指定 projectId、type（TASK 或 WORKFLOW）、resourceId、from 和 to 对比版本。旧实例缺失字段为空。

删除单个定义后，原项目内的历史实例、版本、告警和质量结果仍可查询。归档定义不可直接回滚、重跑或复检。执行器按尝试编号保存终态，API 提交后确认。旧执行器上报的成功结果若含脏数据，API 仍按失败处理，保留原位点。

任务 syncMode=TIME 时，delayMinutes 和 lookbackMinutes 为非负整数，默认 0。DATETIME 和无时区 TIMESTAMP 按 [位点减回看分钟数, 当前时间减延迟分钟数) 读取。DATE、补数据均按整日处理。自动重试复用原上下界，补数据不推进日常位点。

工作流 TASK 节点可传 `"external":{"taskId":12,"policy":"SAME_DAY","block":true}`。上游须在同项目且位于当前工作流外，写入该节点的来源表。SAME_DAY 按业务日检查。RECENT 需传 hours（1 至 720），排除补数，考虑尚未结束或在窗口内完成的实例。取窗口内最新派发的一条，核对成功状态、非零读写、零错误、原目标和强规则。block 为 false 时未就绪告警后继续，为 true 时阻断该分支。

同步成功后，API 将自动检测截止时间与位点一并提交。有规则时保留目标表写入占用，检测并发为 2，等待上限为 60 秒。超时释放占用并告警，迟到结果不再归档。重启补检会检查同一目标的后续写入，包含其他项目和已归档的实例。

每次新派发保存当时启用的质量规则快照。自动检测和工作流强规则复检均使用该快照。增量对账传 `windowed: true` 并留空两个日期字段，要求位点一对一映射。结果含 sourceWindowColumn、windowColumn、lowerBound、upperBound。手动检测无实例上下界，跳过窗口规则。

对账的 comparison 使用 DA（绝对差值上限）或 DP（百分比上限）。来源 sourceTable 须在当前任务的来源表内，sourceColumn 留空统计行数，填写数值列则求和。目标 metric 选 ROW_COUNT 或 SUM，求和时指定 columnName。按日对账须同时填写 sourceDateColumn 和 dateColumn。例子如下。

```json
{"metric":"SUM","columnName":"order_count","sourceTable":"shop_orders","sourceColumn":"","comparison":"DA","threshold":"0","enabled":true,"strongRule":false}
```

任务 mappingMode 默认为 FIELD。SQL 模式传 mappingMode=SQL、querySql、syncMode=FULL，sourceTable 可留空。mappings 为空数组代表按同名自动匹配，手工指定时传查询字段 source 和目标字段 target。保存成功后返回 warnings。派发前再次读取结果元数据，按实际查询列顺序重排目标字段。

增量任务编辑时，工作台将打开表单时的位点作为字符串 `expectedWatermark` 回传。API 在任务行锁内核对原值，发生冲突时返回业务码 400。数字位点最多 20 位，可带负号。时间位点使用 `yyyy-MM-dd HH:mm:ss`。没有 Cron 的任务保存为手动运行。

编辑前后均为增量任务且更换来源、目标、表、增量字段或增量模式时，必须传 `expectedWatermark` 和 `watermarkAction`。选择 `KEEP` 时 `watermark` 须与原值一致。选择 `RESET` 时传新起点，数字与时间增量互切仅允许此选项。范围未变且未指定动作时沿用锁内最新位点，忽略请求中的新起点。主动重置也必须传 `expectedWatermark` 和 `RESET`。

`POST /versions/rollback` 仅支持相同同步模式。回滚涉及增量范围变化时也须传原位点和处理方式，选择 `RESET` 时传入 `watermark`。范围未变时沿用当前位点，版本快照不保存位点。

字段模式保存和运行前都检查缺失的非空、无默认值的目标列。单表、批量和 SQL 映射检查可确认的长度、定点数精度、时间精度和可空性，兼容性风险不阻止保存或派发。SQL 映射允许保留警告，执行前按最新元数据重新检查。使用中文 SQL 表别名时，请在定义和引用处都加反引号。

来源与目标连接类型为 MYSQL 或 POSTGRESQL，后者用 schemaName 指定模式。写入模式为 insert 或 update，API 自动将 PostgreSQL 的 update 转为 upsert 并从元数据提取主键。

字段模式可传 `splitPk` 指定来源表唯一的整数主键列，配合 `channel` 为 2 到 8 使用。省略或留空即关闭。保存、预览和派发时核验列名、主键与类型。SQL 模式不接受分片键。分片配置随映射和版本一起保存。

工作流预检只校验已启用规则的字段、类型、日期、对账表和窗口映射，复用任务的列元数据。错误和提示携带规则编号，不执行质量聚合。新实例复用质量快照保存两端连接类型、主机、端口、数据库及 PostgreSQL 模式的 SHA-256 摘要，不含账号和密码。复用产出与复检时核对摘要。缺少摘要的旧实例仅在两端连接的最后修改时间均早于实例启动秒时才允许复用。
