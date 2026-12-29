# datax.service 跑批服务

`datax.api` 通过本机 HTTP 派发任务。服务基于 Spring Boot 4.2.1，为每个实例启动独立的 Java 25 进程，调用开源 DataX 的 `com.alibaba.datax.core.Engine`。前端仅访问 `datax.api`，运行记录也由 API 持久化。执行服务仅监听 `127.0.0.1:8091`，免登录，限可信本机使用。

## 启动与检查

将 `JAVA_HOME` 和 `PATH` 切到 JDK 25，在 datax.service 目录独立执行。已有兼容的 DataX 发行目录时设置 `DATAX_HOME` 并跳过准备步骤。

```powershell
..\mvnw.cmd package
.\scripts\prepare-datax.ps1
java -jar .\target\datax.service.jar
```

在另一终端执行 `Invoke-RestMethod http://127.0.0.1:8091/internal/health`。`ready=true` 表示已找到 Java、DataX 核心文件、MySQL 和 PostgreSQL 的读写插件及驱动。实际连接由 API 的数据源测试验证。提交单个任务时只检查该任务需要的读写插件。

- `DATAX_HOME` 默认为执行器工作目录下的 `.runtime/datax`。运行目录过旧时，停止服务后执行 `.\scripts\prepare-datax.ps1 -Rebuild`。脚本默认下载并校验 DataX 3.0.9，也可用 `-Source` 指定该版本的本地源码。脚本只修改编译用的临时副本。
- `DATAX_JAVA` 可指定 JDK 25 的 `java.exe` 完整路径，默认使用服务自身的 Java。旧的 Java 17 无法加载新编译的引擎。每个子进程堆内存为 64 至 512 MB。
- `DATAX_PARALLELISM` 默认为 2，控制执行器同时运行的实例数。API 的工作流调度也读取该值，请在两端设置相同的正整数。单个作业的 DataX 通道数由任务单独配置。
- `DATAX_QUEUE_CAPACITY` 默认为 16，控制执行器可排队的实例数，必须为正整数。
- `DATAX_RESULT_DIR` 默认为执行器工作目录下的 `.runtime/run-results`。请使用独占、可读写、支持原子重命名的持久目录。重启时保持路径不变，切换基础库或重置实例编号时使用新的独立目录，避免误用旧结果。
- 插件带有 `ext_libs` 目录时，健康检查会在该目录或其版本号子目录中查找指定版本的驱动。如果插件仅依赖 `libs` 中的驱动，请确认该插件没有空的 `ext_libs` 目录。

## 支持的同步任务

| 源端 | 目标端 | DataX 写入方式 |
| --- | --- | --- |
| MySQL 或 PostgreSQL | MySQL | `insert` 追加，`update` 按主键或唯一键插入或更新 |
| MySQL 或 PostgreSQL | PostgreSQL | `insert` 追加，`upsert` 通过 `ON CONFLICT` 插入或更新，要求 PostgreSQL 9.5 及以上 |

MySQL 默认驱动为 `26.10.0`，适用于 MySQL 8.4 及以上。旧环境可在仓库根目录执行 `.\mvnw.cmd -Plegacy-mysql clean verify`，统一将 API 与执行器切换到原版驱动 `8.0.33`。PostgreSQL 驱动为 `42.7.15`，读取插件包含 PostGIS JDBC 和 Geometry `2025.1.1`。

准备脚本将 [JdbcValues.java](scripts/JdbcValues.java) 编入 DataX 核心包，使 MySQL 和 PostgreSQL 之间的无时区 `TIME` 同步保留微秒，并区分布尔值 `NULL` 和 `false`。目标列需具备相应精度。MySQL 负时长和超过 24 小时的时长可同步到 MySQL 的 `TIME` 列，PostgreSQL 的 `time` 列无法表示这类时长。

升级时请在停止执行器后重新运行准备脚本。脚本会检测适配代码的变化并重建托管目录。自定义 `DATAX_HOME` 时，需指向包含该适配的构建。已写入的数据需从源端重新同步才能恢复丢失的精度或空值。

PostgreSQL 使用 `currentSchema` 指定模式，表名和列名采用双引号。更新写入时，API 将目标表主键列放入 `uniqueIndexColumn`，映射须覆盖全部主键和至少一个非主键列。遇到冲突时更新映射中的非主键列。同步账号密码须非空。

字段模式使用单表、列和过滤条件。SQL 模式在 mysqlreader 或 postgresqlreader 的 connection 中使用 querySql，可以关联同库同模式下的多张来源表，按结果列顺序写入一个目标表。执行器独立解析只读 SELECT，校验 API 为有效数据生成的派生表、函数、插件、连接参数和目标列，禁止脚本和写操作。工作流依赖由 API 管理。任务运行期间会在系统临时目录保存包含连接凭据的作业文件，进程结束后清理。仅保留执行阶段、行数和分类错误，不回传原始日志或数据行。

单表 MySQL 和 PostgreSQL 读取支持可选的 `reader.parameter.splitPk`。API 核对单列整数主键后下发，执行器限制列名格式及 2 至 8 个通道，SQL 查询模式拒绝该参数。分片由原生 DataX 完成，沿用任务的有效行条件和增量上下界。未指定分片键的单表任务保持单路读取。

## 内部接口

| 请求 | 作用 |
| --- | --- |
| `GET /internal/health` | 返回就绪状态 `ready`、说明 `message`、运行数 `running`、排队数 `queued`、并行上限 `parallelism` 和排队上限 `queueCapacity` |
| `POST /internal/runs` | 提交 `id`、`job`（完整 DataX 配置）和 `timeoutSeconds` |
| `GET /internal/runs/{id}` | 查询状态、进度摘要、计数及失败错误码 `errorCode` |
| `PUT /internal/runs/{id}/cancellation` | 取消排队或终止子进程，轮询至终态 |
| `PUT /internal/runs/{id}/acknowledgment` | API 提交本次尝试的结果后确认，可重复调用，执行中的实例返回 HTTP 409 |

校验中的实例可查询和取消，状态显示为 `QUEUED`。队列满时返回 HTTP 429（`QUEUE_FULL`），运行环境未就绪时返回 HTTP 503（`WORKER_NOT_READY`）。拒绝的请求不会挤掉已有历史。执行器在内存中保留最近 256 个实例，优先保留尚未结束的实例。

每次尝试使用 API 分配的独立执行编号 `id`。执行器在入队前创建占位文件，结束时通过原子替换保存脱敏终态，不保存任务配置、凭据或原始日志。重启或内存淘汰后仍能查询未确认的终态。重复派发可查到的编号直接返回原状态，只有占位、已确认或文件损坏且无内存记录时返回 HTTP 409，不重放任务。若终态落盘失败，仍可在内存保留期间查询。

API 确认后立即清空对应结果文件，保留空文件 1 天防止迟到的重复派发。未确认的结果和中断占位保留 7 天，残留临时文件保留 1 天，每小时清理一次。请勿复用过期编号。执行中异常退出且无终态时，由 API 按 `UNKNOWN` 流程处理。

API 只对已启用重试、通过主键更新校验且无失败记录的任务自动重试，错误码限于 `TIMEOUT`、`CONNECTION` 和 `QUEUE_FULL`。鉴权失败、约束冲突、脏数据、配置错误以及未知或缺失的错误码均不自动重试。

派发断连或收到无法确认受理结果的 5xx 时，API 保留实例并继续轮询。若实例查询持续返回 404 满 12 秒，API 将实例标为 `UNKNOWN`，保留任务和目标表占用。请核实原进程已停止并检查目标数据，再在工作台确认停止。确认后实例按失败结束，不自动补写或推进位点。

超时从进程启动时计算。执行器接受 1 至 86400 秒，工作台 API 要求至少 30 秒。增量位点支持 1 至 20 位整数，可为零或负数。MySQL 写入列名按大小写不敏感判重，PostgreSQL 双引号列名区分大小写。SQL 中的中文别名和引用需使用反引号。

DataX 退出码为 0 但存在失败记录时，执行器仍返回 `FAILED` 和 `DIRTY_DATA`，禁止推进位点。成功时写入统计等于 DataX 读取数，表示已处理的记录数。失败和取消无法确定已提交行数，写入统计返回 0，已提交批次不会自动回滚。重试前请核对目标表或使用按主键更新的写入方式。
