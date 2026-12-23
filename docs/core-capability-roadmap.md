# lzf-datacube 核心能力评估与调整方案

> 下文保留升级前的对标记录。当前版本采用单账号、单实例调度和单一 MySQL 管理库。角色权限、开发发布、多机执行、数仓建模和数据服务暂缓。运维告警集中在首页，无外部通知渠道。使用方法见[项目说明](../README.md)。

## 当前版本实施结果

| 范围 | 已落地的行为 |
| --- | --- |
| 写入与位点 | 脏数据判失败，保留位点。质量检查在写入后独立执行，同表后续写入等待，强规则失败时阻止下游 |
| 首页与告警 | 支持全局和单项目统计，展示七日趋势、实时状态、执行器容量、告警与最近运行。运维中心保留月历和异常实例 |
| 调度与依赖 | 预览未来五次触发、复制任务、逐项批量启停、启用前校验。血缘和上游识别同库不同账号，上游按窗口内最新实例判断 |
| 恢复与历史 | 执行器本地保存尝试结果，API 提交后确认。结果未知需人工核对。删除单个定义后保留历史，重启补检会核实同表后续写入 |
| 管理库 | 保留 13 张表。在运行实例表增补两个可空字段和两个普通索引，无新增外键、唯一约束、数据库函数或存储过程 |

## 历史评估基线

评估基线为 `lzf-datacube` 的 `a4e8469` 和本地 `datax-web` 的 `dev-1.0.0 / f0aac36`。前者检查前端、API、执行器、建表脚本及测试，后者核对 Java 源码。DataWorks 以阿里云公开产品文档为依据，各项能力的适用引擎和版本以对应文档为准。

## 1. 下一版交付目标

**建议下一版交付一条可无人值守、可追溯、故障后能安全恢复的离线数据链路。** 以“订单入仓 → 客户汇总 → 对账 → 下游消费”为验收样例。负责人应能查到每次使用的发布版本和目标表写入结果，判断数据能否交付，并在异常时找到处理人。

按小团队共用、以 MySQL 和 PostgreSQL 离线同步为主的场景排序。若继续限于可信本机单人使用，仍优先做写入和恢复，可以推迟统一登录、审批和多执行器。若业务明确要求分钟级传播删除，应提前验证 CDC。

| 优先级 | 交付范围 | 完成判据 |
| --- | --- | --- |
| P0 生产试点 | 写入结果与位点保护、目标表互斥、派发与质检恢复、基本外部通知 | 重启、响应丢失、重试、补数均有可核对的结果。质量强规则未通过时下游不启动，异常能通知到人 |
| P0 团队开放 | 身份与项目权限、敏感预览、发布版本和环境隔离 | 开发修改不影响生产，越权请求被拒，生产操作有责任人和记录 |
| P1 扩大使用 | 批量增量模板、连接器扩展、资源组、多上游及跨周期依赖、按时交付监控 | 能批量维护任务，补数不挤占关键生产任务，能定位延迟原因 |
| P2 按需求立项 | 实时 CDC、复杂计算、字段级治理深化、建模和数据服务 | 每一项都有明确使用者、数据范围和可量化的时效或治理要求 |

## 2. 哪些已有基础，哪些需要补齐

| 领域 | 本项目已经实现 | 参考能力与下一步 |
| --- | --- | --- |
| 数据接入 | MySQL、PostgreSQL 双向，字段映射、同库只读 SQL、数据预览、结构基线、整数主键分片 | 参考 datax-web 的读写插件构建器，拆出方言、类型、写入能力和插件校验。优先接通一个真实业务需要的新源端 |
| 批量集成 | 一次最多 50 表，预览 DDL、建缺失表、逐表返回结果。新任务固定为全量、单通道、无调度 | 参考 datax-web 模板和 [DataWorks 整库离线同步](https://help.aliyun.com/zh/dataworks/user-guide/configure-a-database-wide-offline-synchronization-task)，增加规则选表、首次全量后转增量、逐表覆盖、失败项重试和新表发现 |
| 数据一致性 | 整数与时间增量、延迟和回看、增量窗口冻结、追加与主键更新、切库影响确认 | 明确删除、迟到、重复写与快照替换策略。需要逐条捕获变更时再接入 [实时与全增量同步](https://help.aliyun.com/zh/dataworks/user-guide/data-integration-overview) |
| 调度编排 | 任务和工作流 Cron、并行汇合、失败跳过、续跑、按日补数、漏跑提醒和外部上游等待 | 当前每个节点只能绑定一个流程外上游。参考 [调度依赖](https://help.aliyun.com/zh/dataworks/user-guide/scheduling-dependency-configuration-guide) 与 [跨周期依赖](https://help.aliyun.com/zh/dataworks/user-guide/configure-cross-cycle-scheduling-dependencies)，补多上游、上一周期、指定分区和依赖预览 |
| 数据开发 | 可用 SQL 映射做关联和聚合，画布中的业务节点绑定同步任务 | 参考 [DataWorks 节点类型](https://help.aliyun.com/zh/dataworks/user-guide/dataworks-nodes)，先独立支持数仓 SQL、质量检查和条件分支，再考虑隔离执行 Python 或 Shell |
| 执行与容量 | 独立 DataX 子进程、健康检查、排队、取消、超时、有限重试、API 轮询对账 | 参考 datax-web 注册与路由、[DataWorks 资源组](https://help.aliyun.com/zh/dataworks/user-guide/resource-group-management/)，先解决执行归属和结果落盘，再扩容 |
| 开发协作 | 项目范围校验、凭据加密、配置版本、并发编辑检查、差异和回滚 | 对照 [工作空间与权限](https://help.aliyun.com/zh/dataworks/user-guide/plan-workspaces) 和 [任务发布](https://help.aliyun.com/zh/dataworks/user-guide/deploy-nodes/)，补成员授权、开发与生产连接映射、发布审批和操作审计 |
| 运维保障 | 日历、运行历史、站内告警、漏跑补跑、摘要日志和计数 | 参考 datax-web 的邮件通知与 [DataWorks 智能基线](https://help.aliyun.com/zh/dataworks/user-guide/intelligent-baseline/)，补外发、认领、升级、截止时间和上游延误定位 |
| 质量与资产 | 目录分层、表级血缘、行数/空值/重复/合计、源目标对账、强弱规则、快照复检 | 参考 [数据质量](https://help.aliyun.com/zh/dataworks/user-guide/data-quality) 和 [字段血缘](https://help.aliyun.com/zh/dataworks/user-guide/view-lineages/)，补自动质检恢复、波动检测、资产责任人和版本化字段影响分析 |

## 3. 生产试点与团队开放前的六项改造

### 3.1 明确目标表写入语义，保护增量位点

[JobFactory](../datax.api/src/main/java/com/ndicsh/datax/api/service/JobFactory.java#L97) 以读取范围决定全量或增量，写端另选追加或更新。[MetadataService](../datax.api/src/main/java/com/ndicsh/datax/api/service/MetadataService.java#L321) 发现 `valid` 列时自动筛选有效行。假设订单 101 已同步，随后变为无效或被物理删除，普通全量更新也不会清掉目标表的旧订单。整数位点按有效行最大值推进，低编号记录晚提交也可能漏读。

- 任务表单分开展示读取范围、目标写入方式、过滤规则和删除行为。旧任务沿用原策略，新任务显式确认 `valid` 的业务含义。预览、同步、上界和质量对账共用同一过滤定义。
- 追加和主键合并保留现状。需要镜像时先写暂存表，校验通过后按目标库能力切换整表或替换指定分区。切换前检查空集、主键、约束和依赖，失败时保留旧版本。软删除需读取变更标志并按键更新，物理删除需完整快照差异或变更日志。
- [TaskService](../datax.api/src/main/java/com/ndicsh/datax/api/service/TaskService.java#L125) 兼容缺少 `expectedWatermark` 的旧请求，同范围编辑时仍可能写回旧位点。普通编辑沿用服务端值，显式重置才允许改变位点，并核对原值、范围和操作人。整数增量仅用于满足提交顺序假设的表，其他表使用可靠的更新时间加回看，辅以按键对账。

**验收**　同步订单后测试更新、软删除、物理删除、低编号晚提交和同日重复补数。每种策略的结果与界面说明一致。用旧表单修改描述时，已推进的位点保持不变，补数不能推进日常位点。

### 3.2 把并行写冲突检查放到服务端

[前端依赖检查](../datax.web/src/lineageGraph.ts#L19) 按连接编号和表名判断冲突。[工作流校验](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkflowPlan.java#L26) 检查拓扑和任务引用，[任务互斥](../datax.api/src/main/java/com/ndicsh/datax/api/service/TaskService.java#L88) 以任务编号为主。这些检查无法统一防止不同任务或不同工作流写入同一物理表。

本次直接调用 `dependencyWarnings`，构造两个无先后关系、都写 `orders` 的节点。目标连接编号同为 10 时返回一项 `WRITE_WRITE`，改为 10 和 11 时返回零项。若两个编号指向同库同表，前端没有足够信息区分它们。此实验只验证前端函数，未向数据库写入。

- 在 API 建立统一的物理表标识，由实例标识、库、模式、表名组成，处理连接别名与数据库大小写规则。可证明分区不重叠时才细分锁范围。
- 预检、发布、手动、定时、补数、续跑复用同一冲突判定。派发前原子占用写入范围，同表重叠写默认排队或拒绝，读写依赖错误提示补连线。结果未确认时继续保留占用。

**验收**　两条连接指向同一物理表，分别从 REST 与 Cron 触发，只允许一个写入者。不同库的同名表、可证明不重叠的分区仍能并发。

### 3.3 保存每次执行尝试，区分失败和结果未知

[API 派发与对账](../datax.api/src/main/java/com/ndicsh/datax/api/service/RunService.java#L461) 遇临时断连会保留互斥，持续收到 404 满 12 秒才判失败。[执行器](../datax.service/src/main/java/com/ndicsh/datax/worker/RunService.java#L20) 用内存保存最多 256 条记录，重启会丢失受理状态。[执行计数](../datax.service/src/main/java/com/ndicsh/datax/worker/RunState.java#L36) 成功时按读取减错误估算，失败时返回 0，目标库可能已有提交。

1. 在现有 `t_task_run` 下增加尝试记录，保留 `runId + attempt`、执行编号、执行器、配置版本、增量窗口、派发状态、时间及错误码。创建实例与待派发记录同事务提交，持久化内容不含连接明文口令。
2. 执行器先持久化受理记录，再启动子进程。重复编号返回同一次尝试，终态可在重启后查询。API 继续轮询，收到回执后只完成一次。失联时先核实原执行器的子进程与目标提交证据，无法确认则进入“待核对”，保留互斥并通知负责人。
3. 将重试判断从[中文消息前缀](../datax.api/src/main/java/com/ndicsh/datax/api/service/RunService.java#L390)改为结构化错误码。只对已知可重试且可安全重放的写法自动重试。写入量展示“估算”“已核实”或“未知”。对账后由授权人员确认完成或创建新尝试，记录理由。

**验收**　分别模拟提交前 API 退出、执行器受理后响应丢失、部分写入后执行器重启、旧尝试迟到回报。重复请求不重复拉起进程，未知结果不自动重写或推进位点，旧回报不能覆盖新尝试。

### 3.4 恢复中断的质量检测，主动通知异常

[运行结果提交](../datax.api/src/main/java/com/ndicsh/datax/api/service/RunService.java#L365) 先在事务内完成同步状态和日常位点更新，提交后才调用 [自动质检](../datax.api/src/main/java/com/ndicsh/datax/api/service/QualityService.java#L318)。若在两步间宕机，已成功的实例会退出运行对账扫描。现有[工作流强规则检查](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkflowScheduler.java#L118)在等待超时后阻断下游，弱规则则可能漏检。[告警服务](../datax.api/src/main/java/com/ndicsh/datax/api/service/AlertService.java#L48) 支持站内记录和标记处理。

- 复用现有规则与地址快照，在成功事务内登记待检记录。后台按实例、规则快照和检测轮次去重，恢复未完成的检测。若地址或检测范围无法核实，转人工处理。保持普通写入已提交的位点，复检不重写数据。
- 分别展示“同步状态”“质检状态”“交付状态”。强规则未通过时禁止工作流和外部依赖消费。对直接查询目标表的报表，若要求隔离未合格数据，应使用暂存表或经批准的发布视图。
- 先接通邮件或 Webhook，按项目或任务配置责任人。告警与发送记录同事务保存，独立重试、去重、确认及失败告警。优先覆盖写入未知、漏跑、超时、质检阻断和执行器失联。

**验收**　模拟位点提交后立即停机，重启能补检且不重写目标。强规则失败、弱规则异常和通知超时分别演练。强规则复检通过后只继续未完成节点，重复扫描不新增重复结果或重复告警事件。

### 3.5 团队接入前补齐授权与审计

当前按可信本机使用设计。[操作人字段](../datax.api/src/main/java/com/ndicsh/datax/api/entity/BaseEntity.java#L13) 以系统账号为默认值，[样本接口](../datax.api/src/main/java/com/ndicsh/datax/api/controller/CatalogController.java#L130) 按连接 ID 取数据。已有[连接口令加密](../datax.api/src/main/java/com/ndicsh/datax/api/service/SecretStore.java#L28)，样本和 SQL 试跑还需面向用户控制敏感列。可对照 [DataWorks 敏感数据访问记录](https://help.aliyun.com/zh/dataworks/user-guide/sensitive-data-access)。

- 保留本机模式，为团队模式接入统一身份和项目成员。第一版划分管理员、开发、运维、只读角色，另授敏感预览、生产发布、重置位点和修改连接权限。所有 ID 入口由服务端从资源反查项目并校验，定时任务使用明确的服务身份。
- 表样本预览和 SQL 试跑统一按列授权或脱敏，表达式来源不明时限制原值返回。记录操作者、项目、资源、时间、变更摘要和结果，避免保存口令和样本原文。远程执行器使用受信通道与服务身份认证，限制临时作业文件访问并清理异常退出残留。

**验收**　用户甲只属于项目 A，无法读取项目 B 的样本、日志或版本，也无法取消 B 的实例。只读角色无法发起同步。改连接、发布、补数、复检和重置位点均可定位到操作者。

### 3.6 分离草稿、发布版本与线上实例

[任务保存](../datax.api/src/main/java/com/ndicsh/datax/api/service/TaskService.java#L94) 直接更新定义和下次调度时间，带映射阻断项的 SQL 可保存，[生成作业时](../datax.api/src/main/java/com/ndicsh/datax/api/service/JobFactory.java#L134) 才要求可执行。[版本存储](../datax.api/src/main/java/com/ndicsh/datax/api/service/VersionStore.java#L74) 运行时取最新版本，[工作流版本](../datax.api/src/main/java/com/ndicsh/datax/api/service/VersionSnapshot.java#L57) 保存任务 ID，未锁定整套子任务版本。当前有运行中修改保护，仍需防止未验收的编辑影响下一次定时运行。

- 保留现有历史版本表。新增环境绑定、不可变发布清单和生效版本指针。清单固定工作流、子任务、规则、调度参数、环境连接版本及执行资源组。凭据只存引用，运行位点按环境、任务和增量范围单独维护。
- 草稿允许不完整。提交时复用 [WorkflowPreflight](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkflowPreflight.java#L37)，补目标环境权限、同表写冲突和依赖检查。发布人查看差异并确认，生产调度只读生效清单，启动时记录发布编号，派发前仍检查实时结构与占用。
- 回滚创建一份新发布记录。若增量范围变化，沿用切库位点确认流程。失败续跑保留原业务日，使用修订版时展示差异并重新判断成功节点能否复用。

**验收**　生产运行 V1 时编辑并保存有问题的 V2，下一次 Cron 仍用 V1。V2 校验通过并发布后新实例使用 V2，在途实例仍用 V1。回滚不改变同范围位点、不覆盖历史，也不撤销已写入的数据。

## 4. 后续迭代与验收场景

| 批次 | 改动位置与交付物 | 建议验收场景 |
| --- | --- | --- |
| P1 批量建任务 | 扩展 [BatchService](../datax.api/src/main/java/com/ndicsh/datax/api/service/BatchService.java#L244) 和 `batch.tsx`，持久化批次及逐表状态。模板包含增量列、命名、分片、调度、重试、质量规则。首轮记录一致的切换边界，无法确定边界的表不自动转增量 | 50 张表中两张建表失败，修正后只重试两张。初始化期间插入的记录可在首次增量后核对，不丢行、不重复建任务 |
| P1 连接器 | 拆分 `MetadataService`、`BatchDdl`、`JobFactory` 的数据库差异。前端按能力显示选项，[执行器校验](../datax.service/src/main/java/com/ndicsh/datax/worker/JobValidator.java#L74)、插件打包和健康检查同步更新。用脱敏作业样例做跨模块契约测试 | 保留现有四种读写组合。按业务新增一种来源，例如 Oracle 或 SQL Server，完成连通、类型、精度、增量、失败恢复和对账验证。未安装插件时在派发前提示 |
| P1 资源与容灾 | [WorkerClient](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkerClient.java#L20) 目前只有一个地址，[工作流](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkflowScheduler.java#L141) 按全局在途数限 2，执行器也固定并发 2、排队 16。先统一容量配置，再加心跳、插件清单、项目配额、调度优先级和执行租约。多 API 前增加计划触发唯一键与原子认领 | 一个执行器离线，未受理任务可改派，已受理任务先核对。两个调度器抢同一计划点只产生一个实例。补数占满自身配额时日常任务仍可启动 |
| P1 调度与开发 | 把 [外部单上游](../datax.api/src/main/java/com/ndicsh/datax/api/service/WorkflowUpstream.java#L39) 升级为产出依赖列表，保留同业务日和最近时段，增加周期偏移及允许空产出选项。统一 Cron、时间窗口、前端趋势所用时区。首个新节点采用受控 SQL 加工，复用业务日、超时、审计与取消 | 汇总依赖当天订单和前一天维表，缺一项时解释所等实例。允许空增量时零行可交付。UTC 与上海时区部署同一计划得到相同业务日 |
| P1 监控与容量验证 | [首页趋势](../datax.web/src/main.tsx#L101) 仅取最近 200 条，[月历](../datax.api/src/main/java/com/ndicsh/datax/api/service/OperationsService.java#L43) 加载整月明细。改为按日聚合，分列同步成功率、质量合格率和按时交付率。加入排队耗时、吞吐、脱敏分段日志与保留周期 | 用超过 200 条跨日实例对照数据库全量汇总。设置每天 08:00 前交付，模拟上游延误，预警能指出阻塞节点、负责人及剩余时间 |
| P1 资产与质量 | 元数据定期采集，保存资产负责人和变更历史。将[随任务逻辑删除的版本、质检和告警](../datax.api/src/main/java/com/ndicsh/datax/api/service/ResourceRecords.java#L25)按留存策略单独归档。服务端按发布版本保存表血缘，从直接字段映射开始追踪，复杂 SQL 标记解析范围。支持质量模板、波动阈值及异常处理记录 | 删除或改名一个字段，能列出受影响任务、规则和负责人。任务下线后，历史实例仍能关联当时的规则和发布版本 |

**P2 的立项条件**

- **实时 CDC**　业务有低延迟更新、删除传播或无可靠增量列的需求时，单独接入日志采集引擎。验证初始快照与日志位点衔接、断点恢复、重复事件、乱序、DDL 变更和延迟告警。沿用项目授权、发布与运维页面，实时任务使用独立的运行状态和检查点。
- **建模与数据服务**　已有多个团队复用同一指标时再建设业务域、维度、指标口径与模型版本。有外部消费方时再加数据 API 的申请、鉴权、限流、计量和下线流程。当前管理 REST 接口继续用于管理任务。范围可对照 [DataWorks 功能概览](https://help.aliyun.com/zh/dataworks/user-guide/functions-and-features/)。

## 5. 实施顺序和迁移

保留 `datax.web`、`datax.api`、`datax.service` 三个独立工程及现有 REST 通信。第一阶段用现有 MySQL 元数据库记录投递和恢复状态。先验证吞吐与恢复，再决定是否引入独立消息系统或调度框架。

### 建议新增的记录与约束

以下为建议模型，表名可随现有规范调整。新表沿用项目审计列，业务标识可作为唯一键，也可在仅允许主键索引时映射为稳定主键。

| 记录 | 去重或归属依据 | 关键约束 |
| --- | --- | --- |
| `t_run_attempt` | 运行编号、尝试序号 | 复用现有执行编号。同一次尝试只能受理一次，终态更新校验当前尝试与执行器归属 |
| `t_write_claim` | 物理目标、写入范围 | 整表写与任意分区写冲突。按物理表串行检查和登记占用，租约过期先核对旧进程 |
| `t_quality_job` | 运行编号、快照标识、检测轮次 | 首次检测与复检分开记录。首轮结果和实例状态可恢复，已完成的轮次不能覆盖 |
| `t_notification_delivery` | 告警编号、渠道、接收人、升级轮次 | 记录发送状态、重试次数、下次发送时间及回执，通知失败不改变同步结果 |
| `t_release`、`t_deployment` | 项目、环境、资源类型、资源编号 | 发布清单不可修改。每个资源在同一环境只有一个生效指针，工作流子任务按清单解析 |
| `t_project_member`、`t_audit_event` | 项目与成员、独立事件编号 | 操作事件记录当时的身份和授权结果，删除资源时按留存策略保留审计 |

### 切换步骤

1. **先改造运行记录与恢复流程。** API 增加执行尝试、写入占用、待检和通知投递记录。执行器增加受理与终态持久化。前端在运行详情展示尝试、写入可信度、质检和待核对入口。并行处理普通编辑的位点保护及过滤策略显示。
2. **配置团队权限与发布流程。** 在项目设置增加成员、角色、环境和通知。任务与工作流共用发布入口。从现有定义生成初始发布清单，核对原定时开关、下一触发时间、位点和连接。已有阻断项的定义列入待处理清单，修复前沿用原调度路径。试点项目先只比对新旧计划，核对通过后整体切换，任一时间只启用一个调度来源。
3. **按项目切换。** 先选一条支持主键更新的工作流，演练重启、回滚、异常通知、补数和复检。出现偏差时暂停新派发，核对在途执行和位点后切回上一个已验证版本。旧实例缺失的执行证据保留为未知。
4. **最后扩容。** [现有 13 张表](../datax.api/src/main/resources/schema.sql) 的建表脚本仅定义主键。用版本化迁移脚本管理增量变更。若可增加索引，优先用执行计划验证任务到期、实例状态、项目日期和质检结果查询，再添加对应组合索引。若仍限定只建主键索引，沿用单调度实例，先做历史归档、独立队列表和按主键加锁的认领方案，再评估扩容。

## 6. 对照依据和验证范围

本地 `datax-web` 的代码可直接按下面的类名查找。管理端位于 `datax-admin/src/main/java/com/wugui/datax/admin`，执行框架位于 `datax-core/src/main/java/com/wugui/datatx/core`。

| 参考点 | 可核对的源码 | 可借鉴的范围 |
| --- | --- | --- |
| 用户体系 | 管理端 `config/SecurityConfig.java:49–60`、`controller/UserController.java` | 登录与用户管理。项目权限、生产审批单独设计 |
| 数据源与模板 | 管理端 `tool/datax/DataxJsonHelper.java:94–168`、`service/impl/JobServiceImpl.java:409–459` | 读写构建分支覆盖 MySQL、PostgreSQL、Oracle、SQL Server、ClickHouse、Hive、HBase、MongoDB。本次只核对构建分支，未逐一实测连接器 |
| 调度与路由 | 管理端 `core/thread/JobScheduleHelper.java:73`、`core/thread/JobRegistryMonitorHelper.java:32–52`、`core/route/ExecutorRouteStrategyEnum.java:11–20` | 调度锁、离线摘除与派发前选路。运行中任务接管还需确认目标写入 |
| 执行与通知 | 执行框架 `thread/ExecutorRegistryThread.java:44`、`thread/TriggerCallbackThread.java:175–217`，管理端 `core/thread/JobFailMonitorHelper.java:155–203`、`controller/JobLogController.java:73–131` | 负载上报、失败回调落盘、邮件、按行取日志及清理。保留当前日志脱敏规则 |
| 扩展节点 | 执行框架 `glue/GlueTypeEnum.java:8–14`、`handler/impl/ScriptJobHandler.java` | 参考节点分类。脚本需要独立权限、资源限制与隔离执行环境 |

本次使用 JDK 17、Node.js 24.9.0 运行 API 和执行器的 Maven 单元测试，以及前端 `npm run check`。API 283 项、执行器 93 项、前端 51 项全部通过，共 427 项，TypeScript 检查通过。另做了第 3.2 节的前端函数实验。本次未启动真实 DataX 作业、写入业务库、进行多机压测或演练宕机。文中的故障场景是后续验收用例。
