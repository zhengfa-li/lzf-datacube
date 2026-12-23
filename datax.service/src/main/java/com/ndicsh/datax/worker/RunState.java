package com.ndicsh.datax.worker;

import com.ndicsh.datax.worker.RunSnapshot.ErrorCode;
import com.ndicsh.datax.worker.RunSnapshot.Status;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 每个实例独占状态锁，串行处理启动、取消、超时和自然退出之间的竞争。 */
final class RunState {
    private static final int LOG_CHARS = 8192;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private static final Pattern TOTALS = Pattern.compile(
            "Total (\\d{1,18}) records, .*?\\| Error (\\d{1,18}) records");
    private static final Pattern READ = Pattern.compile("(?:读出记录总数|Total records read)\\s*:\\s*(\\d{1,18})");
    private static final Pattern ERRORS = Pattern.compile("(?:读写失败总数|Total records failed)\\s*:\\s*(\\d{1,18})");
    private static final Pattern DIRTY_COUNT = Pattern.compile("实际(?:上)?捕获了\\[(\\d{1,18})]条");

    private final long id;
    private final Consumer<RunSnapshot> onFinished;
    private final StringBuilder log = new StringBuilder();
    private Status status = Status.QUEUED;
    private String message = "等待执行";
    private long readCount;
    private long errorCount;
    private String diagnosis;
    private ErrorCode errorCode;
    private Process process;
    private boolean cancelled;
    private boolean timedOut;

    RunState(long id) {
        this(id, ignored -> { });
    }

    RunState(long id, Consumer<RunSnapshot> onFinished) {
        this.id = id;
        this.onFinished = onFinished;
        append(message);
    }

    synchronized RunSnapshot snapshot() {
        // 单表同步无转换或过滤器。失败时无法从 DataX 摘要推断已提交行数。
        long written = status == Status.SUCCEEDED ? readCount : 0L;
        return new RunSnapshot(id, status, log.toString(), readCount, written, errorCount, message,
                status == Status.FAILED ? errorCode : null);
    }

    synchronized boolean finished() {
        return status != Status.QUEUED && status != Status.RUNNING;
    }

    synchronized Process start(ProcessBuilder builder) throws IOException {
        if (finished()) {
            return null;
        }
        process = builder.start();
        update(Status.RUNNING, "DataX 已启动");
        return process;
    }

    synchronized void cancel() {
        if (status == Status.QUEUED) {
            update(Status.CANCELLED, "已取消排队");
        } else if (status == Status.RUNNING && !timedOut && !cancelled && process.isAlive()) {
            cancelled = true;
            process.destroyForcibly();
            update(Status.RUNNING, "正在停止 DataX");
        }
    }

    synchronized void timeout() {
        if (status == Status.RUNNING && !cancelled && process.isAlive()) {
            timedOut = true;
            process.destroyForcibly();
        }
    }

    synchronized void complete(int exitCode) {
        process = null;
        if (finished()) {
            return;
        }
        if (cancelled) {
            update(Status.CANCELLED, "执行已取消，已提交的数据不会回滚");
        } else if (errorCount > 0 || errorCode == ErrorCode.DIRTY_DATA) {
            // 即使引擎错误地返回 0，也不能把含失败记录的批次当作可推进位点的成功实例。
            errorCode = ErrorCode.DIRTY_DATA;
            update(Status.FAILED, "同步存在脏数据，请检查字段类型、目标表约束及已写入的数据");
        } else if (timedOut) {
            String reason = "DataX 执行超时，进程已终止";
            diagnose(ErrorCode.TIMEOUT, reason);
            update(Status.FAILED, errorCode == ErrorCode.TIMEOUT ? reason : reason + "，" + diagnosis);
        } else if (exitCode == 0) {
            append("读取 " + readCount + " 条，失败 " + errorCount + " 条");
            update(Status.SUCCEEDED, "同步完成");
        } else if (exitCode == -1) {
            errorCode = ErrorCode.ENGINE_FAILURE;
            update(Status.FAILED, "执行器异常，请检查 Java 和 DataX 运行目录及临时目录权限");
        } else {
            if (errorCode == null) {
                errorCode = ErrorCode.ENGINE_FAILURE;
            }
            String detail = diagnosis == null ? "请检查数据源、表结构和插件配置" : diagnosis;
            update(Status.FAILED, "DataX 退出码 " + exitCode + "，" + detail);
        }
    }

    /** 只提取执行阶段、数值及常见错误类别，原始日志可能含密码、SQL 和行数据。 */
    synchronized void accept(String line) {
        // 限制检查可能是唯一的失败计数来源，且比先前的重复键或断连诊断更可靠。
        if (line.contains("脏数据条数检查不通过") || line.contains("脏数据百分比检查不通过")) {
            errorCode = ErrorCode.DIRTY_DATA;
            Matcher count = DIRTY_COUNT.matcher(line);
            if (count.find()) {
                errorCount = Math.max(errorCount, Long.parseLong(count.group(1)));
            }
        }
        Matcher totals = TOTALS.matcher(line);
        Matcher read = READ.matcher(line);
        Matcher errors = ERRORS.matcher(line);
        if (totals.find()) {
            readCount = Long.parseLong(totals.group(1));
            errorCount = Math.max(errorCount, Long.parseLong(totals.group(2)));
            append("已读取 " + readCount + " 条，失败 " + errorCount + " 条");
        } else if (read.matches()) {
            readCount = Long.parseLong(read.group(1));
        } else if (errors.matches()) {
            errorCount = Math.max(errorCount, Long.parseLong(errors.group(1)));
        } else if (line.startsWith("jobContainer starts to do prepare")) {
            append("准备数据读取和写入插件");
        } else if (line.startsWith("jobContainer starts to do schedule")) {
            append("开始同步数据");
        } else if (line.contains("Access denied")) {
            diagnose(ErrorCode.AUTHENTICATION, "MySQL 拒绝访问，请检查账号和权限");
        } else if (line.contains("password authentication failed") || line.contains("permission denied")
                || line.contains("密码认证失败") || line.contains("密码验证失败")) {
            diagnose(ErrorCode.AUTHENTICATION, "PostgreSQL 拒绝访问，请检查账号和写入权限");
        } else if (line.contains("Communications link failure") || line.contains("Connection refused")
                || line.contains("was refused") || line.contains("拒绝连接")) {
            diagnose(ErrorCode.CONNECTION, "无法连接数据库，请检查主机和端口");
        } else if (line.contains("Duplicate entry") || line.contains("duplicate key value")
                || line.contains("重复键")) {
            diagnose(ErrorCode.CONSTRAINT, "目标表存在重复键");
        } else if (line.contains("no unique or exclusion constraint") || line.contains("ON CONFLICT 语法")) {
            diagnose(ErrorCode.CONSTRAINT, "请检查 PostgreSQL 版本以及目标表主键或唯一约束");
        } else if (line.contains("ClassNotFoundException") || line.contains("NoClassDefFoundError")) {
            diagnose(ErrorCode.CONFIGURATION, "缺少运行依赖，请重新构建 DataX 运行目录");
        }
    }

    private void diagnose(ErrorCode code, String detail) {
        // 清理期间的断连或超时不能覆盖已经发现的确定性故障。
        if (errorCode == null || errorCode == ErrorCode.CONNECTION) {
            errorCode = code;
            diagnosis = detail;
        }
    }

    private void update(Status next, String description) {
        status = next;
        message = description;
        append(description);
        if (finished()) {
            // 在释放该实例的锁前落盘，避免确认请求先于结果文件到达。
            onFinished.accept(snapshot());
        }
    }

    private void append(String text) {
        log.append(CLOCK.format(Instant.now())).append("  ").append(text).append('\n');
        while (log.length() > LOG_CHARS) {
            log.delete(0, log.indexOf("\n") + 1);
        }
    }
}
