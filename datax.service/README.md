# datax.service 跑批服务

`datax.api` 通过本机 HTTP 派发任务。服务为每个实例启动独立的 Java 17 进程，调用开源 DataX 的 `com.alibaba.datax.core.Engine`。前端仅访问 `datax.api`，运行记录也由 API 持久化。执行服务仅监听 `127.0.0.1:8091`，免登录，限可信本机使用。

## 启动与检查

在 datax.service 目录独立执行。已有 DataX 发行目录时设置 `DATAX_HOME` 并跳过准备步骤。

```powershell
D:\workspace\build\maven\bin\mvn.cmd -o package
.\scripts\prepare-datax.ps1
java -jar .\target\datax.service.jar
```

在另一终端执行 `Invoke-RestMethod http://127.0.0.1:8091/internal/health`。`ready=true` 表示已找到 Java、DataX 核心文件、MySQL 读写插件和 PostgreSQL 写入插件及驱动。实际连接由 API 的数据源测试验证。提交单个任务时只检查该任务需要的读写插件。

- `DATAX_HOME` 默认为项目根目录下的 `.runtime/datax`。运行目录过旧时，停止服务后执行 `.\scripts\prepare-datax.ps1 -Rebuild`。脚本只读取相邻的 `DataX` 源码。
- `DATAX_JAVA` 可指定 JDK 17 的 `java.exe` 完整路径，默认使用服务自身的 Java。每个子进程堆内存为 64 至 512 MB。
- 插件带有 `ext_libs` 目录时，健康检查会在该目录或其版本号子目录中查找指定版本的驱动。如果插件仅依赖 `libs` 中的驱动，请确认该插件没有空的 `ext_libs` 目录。

## 支持的同步任务

| 源端 | 目标端 | DataX 写入方式 |
| --- | --- | --- |
| MySQL | MySQL | `insert` 追加，`update` 按主键或唯一键插入或更新 |
| MySQL | PostgreSQL | `insert` 追加，`upsert` 通过 `ON CONFLICT` 插入或更新，要求 PostgreSQL 9.5 及以上 |

MySQL 驱动为 `8.0.33`，PostgreSQL 驱动为 `42.7.15`。PostgreSQL 使用 `currentSchema` 指定模式，表名和列名采用双引号。更新写入时，API 将目标表主键列放入 `uniqueIndexColumn`，映射须覆盖全部主键和至少一个非主键列。遇到冲突时更新映射中的非主键列。同步账号密码须非空。

字段模式使用单表、列和过滤条件。SQL 模式在 mysqlreader 的 connection 中使用 querySql，可以关联同库多张来源表，按结果列顺序写入一个目标表。执行器独立解析只读 SELECT，校验 API 为有效数据生成的派生表、函数、插件、连接参数和目标列，禁止脚本和写操作。工作流依赖由 API 管理。任务运行期间会在系统临时目录保存包含连接凭据的作业文件，进程结束后清理。仅保留执行阶段、行数和分类错误，不回传原始日志或数据行。

单表 MySQL 和 PostgreSQL 读取支持可选的 `reader.parameter.splitPk`。API 核对单列整数主键后下发，执行器限制列名格式及 2 至 8 个通道，SQL 查询模式拒绝该参数。分片由原生 DataX 完成，沿用任务的有效行条件和增量上下界。未指定分片键的单表任务保持单路读取。

## 内部接口

| 请求 | 作用 |
| --- | --- |
| `GET /internal/health` | 检查运行目录及驱动 |
| `POST /internal/runs` | 提交 `id`、`job`（完整 DataX 配置）和 `timeoutSeconds` |
| `GET /internal/runs/{id}` | 查询状态、进度摘要及计数 |
| `PUT /internal/runs/{id}/cancellation` | 取消排队或终止子进程，轮询至终态 |

最多同时运行 2 个实例，另可排队 16 个。校验中的实例可查询和取消，状态显示为 `QUEUED`。队列满时返回 HTTP 429，拒绝的请求不会挤掉已有历史。内存保留最多 256 个已接收或已取消的实例，重复提交已保留的实例号会返回原状态。重跑请由 API 分配新实例号。

超时从进程启动时计算。执行器接受 1 至 86400 秒，工作台 API 要求至少 30 秒。增量位点支持 1 至 20 位整数，可为零或负数。MySQL 写入列名按大小写不敏感判重，PostgreSQL 双引号列名区分大小写。SQL 中的中文别名和引用需使用反引号。

成功时写入统计按 DataX 读取数减失败数计算，表示已处理的记录数。失败和取消无法确定已提交行数，写入统计返回 0，已提交批次不会自动回滚。重试前请核对目标表或使用按主键更新的写入方式。
