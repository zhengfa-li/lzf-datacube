package com.ndicsh.datax.worker;

import com.ndicsh.datax.worker.RunSnapshot.Status;

import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 每个实例独占状态锁，串行处理启动、取消、超时和自然退出之间的竞争。 */
final class RunState {
    private static final int LOG_CHARS = 8192;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern TOTALS = Pattern.compile(
            "Total (\\d{1,18}) records, .*?\\| Error (\\d{1,18}) records");
    private static final Pattern READ = Pattern.compile("(?:读出记录总数|Total records read)\\s*:\\s*(\\d{1,18})");
    private static final Pattern ERRORS = Pattern.compile("(?:读写失败总数|Total records failed)\\s*:\\s*(\\d{1,18})");

    private final long id;
    private final StringBuilder log = new StringBuilder();
    private Status status = Status.QUEUED;
    private String message = "等待执行";
    private long readCount;
    private long errorCount;
    private String diagnosis;
    private Process process;
    private boolean cancelled;
    private boolean timedOut;

    RunState(long id) {
        this.id = id;
        append(message);
    }

    synchronized RunSnapshot snapshot() {
        // 单表同步无转换或过滤器。失败时无法从 DataX 摘要推断已提交行数。
        long written = status == Status.SUCCEEDED ? Math.max(0L, readCount - errorCount) : 0L;
        return new RunSnapshot(id, status, log.toString(), readCount, written, errorCount, message);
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
        } else if (timedOut) {
            update(Status.FAILED, "DataX 执行超时，进程已终止");
        } else if (exitCode == 0) {
            append("读取 " + readCount + " 条，失败 " + errorCount + " 条");
            update(Status.SUCCEEDED, "同步完成");
        } else if (exitCode == -1) {
            update(Status.FAILED, "执行器异常，请检查 Java 和 DataX 运行目录及临时目录权限");
        } else {
            String detail = diagnosis == null ? "请检查数据源、表结构和插件配置" : diagnosis;
            update(Status.FAILED, "DataX 退出码 " + exitCode + "，" + detail);
        }
    }

    /** 只提取执行阶段、数值及常见错误类别，原始日志可能含密码、SQL 和行数据。 */
    synchronized void accept(String line) {
        Matcher totals = TOTALS.matcher(line);
        Matcher read = READ.matcher(line);
        Matcher errors = ERRORS.matcher(line);
        if (totals.find()) {
            readCount = Long.parseLong(totals.group(1));
            errorCount = Long.parseLong(totals.group(2));
            append("已读取 " + readCount + " 条，失败 " + errorCount + " 条");
        } else if (read.matches()) {
            readCount = Long.parseLong(read.group(1));
        } else if (errors.matches()) {
            errorCount = Long.parseLong(errors.group(1));
        } else if (line.startsWith("jobContainer starts to do prepare")) {
            append("准备数据读取和写入插件");
        } else if (line.startsWith("jobContainer starts to do schedule")) {
            append("开始同步数据");
        } else if (line.contains("Access denied")) {
            diagnosis = "MySQL 拒绝访问，请检查账号和权限";
        } else if (line.contains("password authentication failed") || line.contains("permission denied")
                || line.contains("密码认证失败") || line.contains("密码验证失败")) {
            diagnosis = "PostgreSQL 拒绝访问，请检查账号和写入权限";
        } else if (line.contains("Communications link failure") || line.contains("Connection refused")
                || line.contains("was refused") || line.contains("拒绝连接")) {
            diagnosis = "无法连接数据库，请检查主机和端口";
        } else if (line.contains("Duplicate entry") || line.contains("duplicate key value")
                || line.contains("重复键")) {
            diagnosis = "目标表存在重复键";
        } else if (line.contains("no unique or exclusion constraint") || line.contains("ON CONFLICT 语法")) {
            diagnosis = "请检查 PostgreSQL 版本以及目标表主键或唯一约束";
        } else if (line.contains("ClassNotFoundException") || line.contains("NoClassDefFoundError")) {
            diagnosis = "缺少运行依赖，请重新构建 DataX 运行目录";
        } else if (line.contains("脏数据条数检查不通过") && diagnosis == null) {
            diagnosis = "脏数据条数超过上限，请检查字段类型和目标表约束";
        }
    }

    private void update(Status next, String description) {
        status = next;
        message = description;
        append(description);
    }

    private void append(String text) {
        log.append(LocalTime.now().format(CLOCK)).append("  ").append(text).append('\n');
        while (log.length() > LOG_CHARS) {
            log.delete(0, log.indexOf("\n") + 1);
        }
    }
}
