# DataX 数据集成工作台

DataX 数据集成工作台基于 [Alibaba DataX](https://github.com/alibaba/DataX)，支持在 MySQL 和 PostgreSQL 之间离线同步数据。两种数据库都可以作为来源和目标。你可以在浏览器中配置字段映射或多表 SQL，编排定时工作流，核对两端数据并追踪表级血缘。

**第一次同步只需一个 MySQL 实例。** 用仓库里的样本同步 6 位客户，再接入 PostgreSQL，分两批同步 12 笔订单，按客户汇总并对账。

[快速开始](#快速开始) · [第一次同步](#第一次同步) · [跨库同步与对账](#跨库同步与对账) · [工作流编排](#工作流编排) · [调度与补数据](#调度与补数据) · [常见问题](#常见问题) · [系统组成](#系统组成) · [作者](#作者) · [许可](#许可)

## 快速开始

在 Windows 上用 PowerShell 打开仓库根目录，在同一窗口完成配置和启动。

| 准备项 | 用途 |
| --- | --- |
| JDK 25 | PowerShell 脚本依次使用 `JAVA25_HOME`、`JAVA_HOME` 或 `PATH` 中的 `javac.exe` 定位 JDK。仓库内的 Maven Wrapper 首次运行时下载 Maven 3.10.3 |
| Node.js、npm | 构建和运行前端，已验证 Node.js 22.22.2 和 24.9.0 |
| MySQL 8.4 或更高版本 | 默认在 `localhost:3306/datax` 保存工作空间配置、调度和运行历史。示例业务数据单独放在 `test` 库。旧环境见下方兼容构建说明 |
| DataX 3.0.9 | 准备脚本会下载、校验和编译源码。也可复用符合要求的运行目录 |

> **工作台默认账号和密码均为 `admin`。** 只有一个管理账号，无角色和权限配置。三个服务默认只监听 `127.0.0.1`，请在可信的本机环境使用。首次启动会初始化管理表，工作空间、数据源和任务需自行创建。

### 1. 准备 DataX

首次使用时需要联网。如果系统默认使用其他 JDK，先在当前终端将 `$env:JAVA25_HOME` 设为 JDK 25 的安装目录。升级前请停止旧服务，备份管理库及匹配的 `datax.api/.runtime/source.key`，清除指向旧 JDK 的 `DATAX_JAVA` 或将它改为 JDK 25 的 `java.exe`。

```powershell
.\scripts\prepare-datax.ps1
```

脚本固定使用 [DataX 3.0.9](https://github.com/alibaba/DataX/releases/tag/v3.0.9-20261221)，校验源码压缩包和依赖的 SHA-256，在临时副本中适配 JDK 25 与 PostGIS，再组装到 `datax.service/.runtime/datax`。看到 `DataX smoke test passed` 后即可继续。已有同版本源码时可加 `-Source ..\DataX`，本地 Maven 仓库可用 `-Repository` 指定。后续启动复用已构建的目录，需更换源码时请加 `-Rebuild`。

<details>
<summary>已有 DataX 运行目录时，如何跳过准备步骤？</summary>

将 `DATAX_HOME` 设为包含 `conf/core.json`、`lib` 和 `plugin` 的运行目录绝对路径，替换下面的示例路径。

```powershell
$env:DATAX_HOME = 'C:\tools\datax'
```

启动检查会核对 MySQL 和 PostgreSQL 的读写插件及 JDBC 驱动。MySQL 默认使用 `26.10.0`，兼容构建使用 `8.0.33`，PostgreSQL 使用 `42.7.15`。即使只连接 MySQL，也需要备齐这些插件。PostgreSQL 读取插件还需要 `postgis-jdbc` 和 `postgis-geometry`，准备脚本使用 `2025.1.1`。

</details>

### 2. 构建并启动

启动前请确认原有 MySQL 实例正在运行。API 默认连接已有的 `localhost:3306/datax`，连接失败或库不存在时会报错，不会自动建库。原库在其他地址时，请用 `SPRING_DATASOURCE_URL` 指定完整的 JDBC 地址，并用 `DATAX_KEY_FILE` 指向与原库匹配的密钥文件。

仅在首次部署全新环境时，由管理员执行 [create-database.sql](scripts/create-database.sql) 创建管理库。应用账号需要该库的建表、修改表结构和读写权限。

**旧版 MySQL 兼容构建**　默认驱动 [Connector/J 26.10.0 要求 MySQL 8.4 或更高版本](https://dev.mysql.com/doc/connector-j/en/connector-j-versions.html)。若管理库或任何业务库仍使用 MySQL 8.0 等旧版本，请将下方构建命令改为 `.\scripts\build.ps1 -LegacyMySql`。该选项为所有 MySQL 连接保留原驱动 8.0.33。切换时须同时重新构建并重启 API 和执行器。准备脚本已包含两版驱动。

```powershell
.\scripts\build.ps1
$db = Get-Credential -Message '请输入 MySQL 管理库的用户名和密码'
$env:DB_USER = $db.UserName
$env:DB_PASSWORD = $db.GetNetworkCredential().Password
.\scripts\start.ps1
```

看到 `DataX ready at http://127.0.0.1:5173` 后，打开[工作台](http://127.0.0.1:5173/)并登录。终端中输入的 MySQL 凭据用于管理库，业务库连接在工作台内单独配置。

可在启动前设置 `DATAX_ADMIN_USER` 和 `DATAX_ADMIN_PASSWORD` 替换默认凭据。验收脚本也读取这两个变量。闲置 30 分钟或 API 重启后需重新登录。执行器只供 API 调用，请勿对外开放其端口。

登录后进入[运行总览](http://127.0.0.1:5173/#home)。默认汇总全部工作空间，也可独立筛选一个工作空间。每 30 秒更新近 7 天趋势、当前实例、执行器容量、告警和最近 10 次运行。今日成功率只统计成功和失败的任务，跨日运行和待核对实例单独展示。

### 3. 日常操作

| 操作 | 在仓库根目录执行 |
| --- | --- |
| 检查服务，预期 `ready` 为 `True` | `(Invoke-RestMethod 'http://127.0.0.1:5173/api/health').data` |
| 查看 API 最近日志 | `Get-Content .\.runtime\datax.api.log -Tail 60` |
| 停止全部服务 | 确认没有在途任务后执行 `.\scripts\stop.ps1` |
| 再次启动 | `.\scripts\start.ps1`，新终端需重新设置上面的环境变量 |
| 重新构建 | 停止服务后执行 `.\scripts\build.ps1`，依赖已缓存时可加 `-Offline` |

## 第一次同步

<details>
<summary>可选 · 在同一台 MySQL 上自动创建并验证客户订单示例</summary>

如需一次准备好示例，先启动工作台，再在仓库根目录用 PowerShell 7 运行以下命令。需要 `mysql.exe` 和本机 `127.0.0.1:3306` 上的 MySQL 8.4。沿用上面设置的 `DB_USER` 和 `DB_PASSWORD`，账号须能检查及创建数据库和用户，并为测试库授权。

```powershell
.\scripts\setup-test.ps1 -Run
```

[初始化脚本](scripts/setup-test.ps1) 会新建 `test` 库、`test` 工作空间和只访问该库的本机账号 `datax_fixture`。任一同名资源已存在时会停止。脚本使用[专用的 MySQL 目标表](examples/06-mysql-targets.sql)，创建 5 个任务、3 条对账规则和「交易数据每日汇总」工作流，实际同步两批订单并校验结果。所有定时调度均关闭。完成后可直接浏览工作台，无需重复导入下面的样本。

需要附加调度、取消和重跑测试时，首次执行可加 `-Smoke`。脚本还会在 MySQL 中逐行核对 `TIME(6)` 的微秒、负时长、超过 24 小时的时长和 `BIT(1)` 空值。该选项在 `test` 库中保留两张已将样本标为无效的测试表，并在管理库保留审计记录。

使用独立测试实例时，可通过 `-FixturePort` 指定本机 MySQL 端口，通过 `-ApiPort` 指定工作台或 API 端口。两项默认为 `3306` 和 `5173`，初始化、冒烟和最终核对共用所选端口。请先确认测试 API 连接的是隔离管理库。

</details>

先用同一个 MySQL 连接，将客户表 `shop_customers` 同步到空表 `ods_customer_copy`。这个示例无需安装 PostgreSQL。

1. **准备样本。** 在 MySQL 中创建空白的 `test` 库，执行一次 [01-mysql.sql](examples/01-mysql.sql)。脚本会切换到 `test` 并创建客户表、订单表和客户副本表。请勿在已有业务数据的同名库执行。
2. **连接业务库。** 在工作台点击「工作空间 → 新建工作空间」，命名为 `test`。进入「[数据源](http://127.0.0.1:5173/#sources) → 新建数据源」，选择 MySQL，数据库填 `test`。使用密码非空、可读取源表并读写目标表的账号。保存后点击「测试连接」。
3. **配置任务。** 进入「[同步任务](http://127.0.0.1:5173/#tasks) → 新建任务」，按下表填写，保存后点击「运行 → 开始运行」。

| 配置项 | 选择或填写 |
| --- | --- |
| 任务名称 | 客户本地快照 |
| 来源与目标 | 两端都选刚创建的 MySQL 连接，来源表选 `shop_customers`，目标表选 `ods_customer_copy` |
| 映射方式 | 字段映射 → 按同名匹配，保留主键 `id` |
| 读取与写入 | 全量读取 → 插入或更新（update） |
| Cron 表达式 | 留空，手动运行 |

在「[运行记录](http://127.0.0.1:5173/#runs)」中应看到**读取 6 行、写入 6 行、错误 0 行**。源表共有 7 行，其中 1 行的 `valid` 为 `0`，同步时会过滤掉。再次运行时，已有客户按主键更新，目标表仍有 6 行。

可在「数据源 → 查看表」预览目标表，或直接在 MySQL 核对。

```sql
SELECT COUNT(*) AS active_customers
FROM test.ods_customer_copy
WHERE valid = 1;
```

## 跨库同步与对账

沿用上一步的 MySQL 样本。在 PostgreSQL 中新建空白的 `test` 库，执行 [02-postgresql.sql](examples/02-postgresql.sql)。回到同一工作空间，新增 PostgreSQL 数据源，模式填 `public`。请确保连接账号可以访问该模式，并对目标表有 `SELECT`、`INSERT`、`UPDATE` 权限。

### 分两批同步订单

新建「订单增量归集」任务，从 MySQL 的 `shop_orders` 写入 PostgreSQL 的 `ods_orders`。按同名字段匹配，读取方式选「数字增量」，增量字段选 `id`，起点填 `0`，写入方式选「插入或更新（upsert）」。

| 操作 | 本次写入 | 成功后位点 | 目标表累计 |
| --- | ---: | ---: | ---: |
| 首次运行 | 10 行 | 11 | 10 行 |
| 首次成功后，在 MySQL 执行一次 [03-new-orders.sql](examples/03-new-orders.sql)，再运行同一任务 | 2 行 | 14 | 12 行 |

位点记录已处理的最大有效 `id`。第二批新增的 3 笔订单中，只有 `13` 和 `14` 有效。脚本还修改了客户 2 的备注，重新运行「客户本地快照」即可同步这次修改。

### 按客户汇总并对账

1. 在 PostgreSQL 的 `test` 库执行 [04-postgresql-dws.sql](examples/04-postgresql-dws.sql)，为新表授权。
2. 新建「客户订单汇总」任务，选择「SQL 映射」。来源选 MySQL，目标选 PostgreSQL 的 `dws_customer_orders`。将 [05-customer-orders.sql](examples/05-customer-orders.sql) 粘贴到工作台，点击「试运行」预览 6 位客户的汇总结果。
3. 点击「校验 SQL」或在编辑框中按 `Ctrl + Enter`，按同名匹配字段，选择「插入或更新（upsert）」。保存并运行。
4. 打开该任务的「更多操作 → 数据质量 → 新增规则」，选择「源端与目标端对账」。按下表添加两条全表规则，将绝对差值阈值设为 `0`，点击「立即检测」。

| MySQL 来源指标 | PostgreSQL 目标指标 | 两端预期值 |
| --- | --- | ---: |
| `shop_orders` 有效行数 | `dws_customer_orders.order_count` 合计 | 12 笔 |
| `shop_orders.amount` 合计 | `dws_customer_orders.total_amount` 合计 | 1,806.60 元 |

工作台在关联前会对每张带 `valid` 字段的来源表过滤无效行。直接在数据库客户端运行原始示例 SQL 时，需要自行加上有效行条件。对账按选定的物理表统计，不会自动套用任务 SQL 中的关联和筛选条件。

## 工作流编排

在同一工作空间中再建两个全量任务，均从 MySQL 写入 PostgreSQL，使用「插入或更新（upsert）」。示例订单表的字段顺序一致，可点击「按顺序匹配」，再核对下表中的 6 对异名字段。

| 任务 | 来源表 → 目标表 | 字段映射 |
| --- | --- | --- |
| 客户维度同步 | `shop_customers` → `dim_customers` | 按同名匹配 |
| 订单明细同步 | `shop_orders` → `dwd_orders` | `order_no` → `order_code`、`customer_id` → `buyer_id`、`product_name` → `product`、`amount` → `paid_amount`、`order_status` → `status_name`、`ordered_at` → `order_time` |

进入「[工作流](http://127.0.0.1:5173/#workflows) → 新建工作流」，将任务拖入画布，从节点右侧连接到下游节点左侧，按图编排「交易数据每日汇总」。

```mermaid
flowchart LR
    start([开始]) --> customers[客户维度同步]
    start --> details[订单明细同步]
    start --> orders[订单增量归集]
    customers --> summary[客户订单汇总]
    details --> summary
    orders --> summary
    summary --> finish([结束])
```

保存后点击「运行前检查」，核对依赖、表结构、字段映射和质量规则。检查不会写入数据或推进位点。通过后点击「启动 → 立即运行」，在「运行历史」中点击节点查看日志、读写量和运行时配置。

如果已完成两批订单同步且没有新增订单，「订单增量归集」会读取 **0 行**。这是因为位点已经到达 `14`，汇总任务仍会统计全部 12 笔有效订单。

- **并行与汇合**　执行器最多同时运行 2 个任务，第三个分支等待空位。三个上游都成功后才执行汇总。连线控制执行顺序，示例汇总 SQL 仍读取 MySQL 原表。
- **失败续跑**　一个分支失败时，独立分支可以继续。修正问题并保持原图依赖和任务绑定后，在运行历史选择「从失败节点续跑」，复用成功节点。
- **质量复检**　弱规则失败会告警，强规则失败还会阻止下游。修复数据后选择「重新校验并继续」，按原规则和窗口复检，通过后仅继续未完成的节点。普通任务可在运行记录中选择「复检强规则」。

<details>
<summary>查看外部上游、质量规则与版本管理细节</summary>

- 每个任务节点可指定一个写入其来源表的流程外任务。同一业务日或最近 1 至 720 小时内，以最新派发的实例为准。只有同步成功、读写均非零、无脏数据且强规则通过才算就绪。手动和定时工作流最多等待 60 分钟，等待期间不占用执行通道。超时可阻断该分支或告警后继续。
- 目标表可检查行数、空值数、重复值数和数值合计。对账可按全表、业务日或实例增量窗口进行。窗口对账要求位点字段一对一映射，手动检测会跳过这类规则。
- 强规则复检使用派发时保存的规则和原检测范围，读取当前数据。复检保留原记录，不重复同步或推进位点。切换数据源地址后，系统会重新核对历史产出是否可用。
- 任务和工作流可在「配置版本」中对比或回滚。回滚会生成新版本，保留历史实例和已写入的数据。修改增量范围或切换数据源地址时，请逐项确认保留位点或重新指定起点。保存配置不会自动补数据。

</details>

## 调度与补数据

保存前可预览 Cron 未来 5 次触发时间和业务日期。任务列表每次可批量启停最多 50 项，逐项展示结果。复制任务后请重新填写增量起点并按需启用调度。删除任务或工作流后，可查看原工作空间内的历史实例、配置版本和检测结果，已删除的定义不能重跑或回滚。

任务和工作流可分别启用六段式 Cron。比如 `0 0 4 * * *` 表示每天 04:00 触发。手动运行业务日默认取上海时间的昨天，定时运行取计划触发日期的前一天，工作流内各节点共享业务日。

**先试跑一天的订单。** 在「SQL 映射」中选择示例 MySQL 数据源，粘贴以下查询，把「试跑业务日期」设为 `2026-12-05`，点击「试运行」。应返回订单 `8` 和 `9`。试运行只读来源库，最多显示 100 行。

```sql
SELECT o.id, o.order_no, c.display_name AS customer_name, o.amount
FROM shop_orders o
JOIN shop_customers c ON o.customer_id = c.id
WHERE o.ordered_at >= ${bizdate} AND o.ordered_at < ${next_day}
```

| 场景 | 如何设置 |
| --- | --- |
| 每天处理一个业务日 | `${bizdate}` 为业务日，`${next_day}` 和 `${today}` 均为业务日次日，`${month_start}` 为业务月首日。工作台自动加日期引号 |
| 接收迟到数据 | 时间增量按左闭右开区间读取。比如位点为 10:00，11:00 启动，延迟 2 分钟、回看 5 分钟，则读取 `[09:55, 10:58)`，成功后位点为 10:58。`DATE` 按整日处理 |
| 重试临时故障 | 默认关闭自动重试，最多重试 3 次。仅主键更新且无脏数据的任务，遇到明确的连接中断、超时或队列满才重试，沿用首轮业务日和增量窗口 |
| 核对未知结果 | 执行器持续找不到实例时，运行记录标记为「待核对」并保留目标表占用。核实原 DataX 进程已停止、检查已写入数据，再在运行记录确认停止。实例按失败结束，位点不变 |
| 补齐历史日期 | 在任务或工作流中点击「补数据」，一次选择 1 至 31 天，最晚到昨天。按日串行执行，保留日常位点。失败后可「从断点继续」，强规则阻断时可「重新校验并继续」 |
| 排查漏跑 | 在[运维中心](http://127.0.0.1:5173/#operations)查看运行日历和异常实例。在[运行总览](http://127.0.0.1:5173/#home)集中处理告警，从漏调记录核对所属工作空间和日期后发起补跑。标记已处理不会解除待核对状态 |

补数据适用于时间增量任务和带日期变量的 SQL 任务，工作流中每个任务都要满足条件。时间增量、自动重试和补数据都要求选择「插入或更新」并映射全部目标主键。

调度、业务日期和统计使用北京时间。首页近 7 天趋势和运维月历按任务启动日汇总全部记录。任务成功后服务意外中断，API 重启会按原快照补做缺失的质量检测。已有后续运行或原检测范围无法核实的实例会提示人工复查。

DataX 报告脏数据时，即使退出码为 0 也按失败处理，不重试、不推进位点。同步成功后有自动质量规则时，目标表继续保留写入占用，最多等待 60 秒，期间释放 DataX 执行通道。检测异常或超时会在首页告警，强规则未通过时阻止下游。同步结果和已经推进的位点保留。

当前支持单 API 实例。跨工作空间或使用不同账号写入同一目标表也会互斥，判断依据为数据库类型、主机、端口、库、模式和表名。指向同一服务器的连接请统一填写主机地址，避免不同 DNS 别名绕过检查。

## 常见问题

### 启动超时或页面打不开怎么办？

先查看根目录 `.runtime/` 下各模块的 `.log` 和 `.err.log`，再按现象排查。

| 现象 | 检查项 |
| --- | --- |
| 工作台无法打开 | 确认 `5173` 端口空闲且前端已构建。可直接访问 [API 健康检查](http://127.0.0.1:8090/api/health) 判断后端是否就绪 |
| API 未启动 | 检查 MySQL 地址、`DB_USER`、`DB_PASSWORD` 和管理库权限。确认已生成 `datax.api/target/datax.api.jar` |
| `ready` 为 `false` | 查看[执行器健康检查](http://127.0.0.1:8091/internal/health)的消息，检查 Java、DataX 运行目录、插件和驱动。健康检查通过后，业务库仍需在「数据源」中单独测试连接 |

### 同步成功后，为什么目标表还有旧数据？

全量读取不会清空目标表，源端删除或失效的记录也不会自动从目标表删除。数字增量只读取大于当前位点、且不超过本轮上界的有效行。修改旧记录时，可全量重跑或按实际更新时间配置时间增量。当前支持离线同步，未实现实时 CDC。

**停止、超时和质量检查失败都不会回滚已提交的批次。** 重跑前请核对目标表。追加写入可能遇到重复键，PostgreSQL 的插入或更新需要映射全部主键和至少一个非主键字段。

### 如何选择字段映射和 SQL 映射？

- **字段映射**适合单表全量、数字增量和时间增量。源表有单列整数主键时，可启用主键分片，使用 2 至 8 个通道。批量建任务一次最多选择 50 张表，可预览建表语句和字段风险。
- **SQL 映射**适合同一 MySQL 库或同一 PostgreSQL 模式内的多表关联和聚合。仅支持一条只读 `SELECT`，按查询结果全量写入一个目标表。暂不支持跨库查询、子查询、CTE、`UNION` 和主键分片。保存后仍有「阻断」项时，须在运行前修复。

## 系统组成

三个模块可独立构建。浏览器只请求同源的 `/api`，由 Vite 代理到 API。API 以单实例运行，通过 HTTP 派发任务，执行器为每次同步启动独立的 Java 进程。

| 模块与文档 | 默认端口 | 技术与职责 |
| --- | ---: | --- |
| [datax.web](datax.web/README.md) | 5173 | React、TypeScript、Vite。管理数据目录、同步任务、工作流、血缘和运行记录 |
| [datax.api](datax.api/README.md) | 8090 | Java 25、Spring Boot 4.2.1、MyBatis-Plus 3.5.19。管理元数据、调度、增量位点、数据质量和配置版本 |
| [datax.service](datax.service/README.md) | 8091 | Java 25、Spring Boot 4.2.1。校验 DataX 作业，管理队列、超时、取消和运行统计 |

新工作空间默认创建 ODS、DWD、DIM、DWS、ADS 五个分层。在「数据目录」登记或移动表只改变目录归属。打开[表级血缘](http://127.0.0.1:5173/#lineage)可以从一张表追踪上下游任务和关联表。

<details>
<summary>查看配置项、密钥备份和接口调用说明</summary>

| 环境变量 | 用途与默认值 |
| --- | --- |
| `DB_USER`、`DB_PASSWORD` | MySQL 管理库账号和密码，默认 `root` 和空密码 |
| `DATAX_ADMIN_USER`、`DATAX_ADMIN_PASSWORD` | 工作台登录账号和密码，默认 `admin` / `admin` |
| `DATAX_PARALLELISM`、`DATAX_QUEUE_CAPACITY` | 工作流和执行器并发数默认 2，执行器等待队列默认 16。两端使用相同的并发数 |
| `API_PORT`、`DATAX_API_URL` | API 端口默认 `8090`，Vite 代理默认指向 `http://127.0.0.1:8090` |
| `DATAX_WORKER_URL` | API 调用执行器的地址，默认 `http://127.0.0.1:8091` |
| `DATAX_HOME`、`DATAX_JAVA` | DataX 运行目录和 Java 可执行文件。默认使用执行器目录下的 `.runtime/datax` 和执行器自身的 Java |
| `DATAX_KEY_FILE` | 数据源密码的加密密钥文件，默认相对于 API 工作目录的 `.runtime/source.key` |
| `DATAX_RESULT_DIR` | 执行器的结果目录，默认相对于执行器工作目录的 `.runtime/run-results`。重启时保持原目录，切换管理库或重置实例编号时使用新目录 |

使用根目录脚本启动时，**请将 `datax.api/.runtime/source.key` 与管理库分开备份**。迁移时需恢复匹配的密钥，否则无法解密已保存的数据源密码。

- 更新任务或工作流时，原样传回编辑前的 `configVersion`。增量任务还需核对 `expectedWatermark`。普通保存沿用当前位点，重新指定起点需明确选择重置。遇到版本冲突，请比较差异并重新加载后修改。
- 修改有引用的数据源地址前，先请求 `GET /api/sources/{id}/impact?projectId=…`。更新时通过 `impactToken` 传回凭据，并在 `watermarkChoices` 中逐项提交 `taskId`、`expectedWatermark` 和 `watermarkAction`。选择 `RESET` 时还需传入新的 `watermark`。
- 工作流节点通过 `external.waitMinutes` 设置等待时间。普通任务可调用 `POST /api/runs/{id}/recheck` 复检强规则。其他接口见 [REST 接口说明](datax.api/README.md#rest-接口)。

</details>

## 开发与验证

根目录执行 `.\scripts\build.ps1` 会构建两个后端、按锁文件安装前端依赖、运行测试并生成生产包。离线构建需先缓存 Maven 发行包、Maven 依赖和 npm 包。只验证后端时可执行 `.\mvnw.cmd clean verify`，兼容构建加 `-Plegacy-mysql`。直接调用 Maven Wrapper 和 `java` 时，请将 `JAVA_HOME` 和 `PATH` 切到 JDK 25。

也可按需进入相应模块目录执行命令。单独调试前端时，先在根目录用 `.\scripts\start.ps1 -NoWeb` 启动已构建的两个后端，确保 `5173` 端口空闲。

| 目录 | 构建 | 测试 | 启动 |
| --- | --- | --- | --- |
| `datax.api` | `..\mvnw.cmd package` | `..\mvnw.cmd test` | `java -jar target/datax.api.jar` |
| `datax.service` | `..\mvnw.cmd package` | `..\mvnw.cmd test` | `java -jar target/datax.service.jar` |
| `datax.web` | `npm.cmd ci` 后执行 `npm.cmd run build` | `npm.cmd run check` | `npm.cmd run dev` |

<details>
<summary>验证完整示例与真实写入测试</summary>

完成上述跨库同步并成功运行示例工作流后，可在根目录执行以下只读检查。脚本默认访问工作空间 `test`，依赖表预览接口，适用于这组小样本。

```powershell
.\scripts\verify-test.ps1
.\scripts\verify-workflow.ps1
```

- [verify-test.ps1](scripts/verify-test.ps1) 逐字段核对客户副本、客户维度、订单明细和增量订单四张目标表。执行 `03-new-orders.sql` 后记得重新运行「客户本地快照」。
- [verify-workflow.ps1](scripts/verify-workflow.ps1) 检查汇总任务的映射警告、上游依赖顺序和每位客户的汇总结果。执行器并发数大于 1 时，还要求至少两个上游任务的执行时段有重叠。
- [smoke.ps1](scripts/smoke.ps1) 需显式传入 `-Run`，依赖 `mysql.exe` 和非空的测试账号密码。**只在隔离测试环境运行**。用 `-FixtureDatabase test` 指定测试库，省略时沿用 `datax`。脚本保留两张测试表及审计记录。

查看[本机 MySQL 回归记录](docs/mysql-regression.md)了解样本数据、核对结果和测试范围。历史检查结果见[功能与编码规范审查记录](CODE_REVIEW.md)。

</details>

## 开源交流

欢迎在 [GitHub Issues](https://github.com/zhengfa-li/lzf-datacube/issues) 分享使用场景或报告问题，也欢迎提交 Pull Request。报告同步问题时，请附上两端数据库类型、同步方式、复现步骤和脱敏后的错误信息。

## 作者

| 作者 | GitHub | 邮箱 |
| --- | --- | --- |
| zhengfa.li | [@zhengfa-li](https://github.com/zhengfa-li) | [zhengfa_li@163.com](mailto:zhengfa_li@163.com) |

## 许可

本项目源码采用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) 开源。
