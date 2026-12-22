package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 冻结规则、两端地址摘要与检测范围，日期和窗口上下界沿用原同步实例。 */
record QualitySnapshot(Long projectId, Long taskId, Long targetId, String targetTable, Long sourceId,
                       Window window, List<QualityRule> rules, Endpoints endpoints) {
    record Endpoints(String source, String target) {
        static Endpoints of(Source source, Source target) {
            return new Endpoints(digest(source), digest(target));
        }

        // 仅计算连接地址，主机名不区分大小写，凭据、名称与描述均不进入摘要或历史。
        private static String digest(Source db) {
            String value = String.join("\0", db.getDbType(), db.getHost().toLowerCase(Locale.ROOT),
                    db.getPort().toString(), db.getDatabaseName(), db.postgres() ? db.getSchemaName() : "");
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest);
            } catch (NoSuchAlgorithmException ex) {
                throw new BusinessException("无法生成数据源地址摘要", ex);
            }
        }
    }

    record Window(String sourceTable, String mode, String sourceColumn, String targetColumn) {
        static Window of(SyncTask task) {
            return new Window(task.getSourceTable(), task.getSyncMode(), task.getWatermarkColumn(),
                    QualityWindow.targetColumn(task));
        }
    }

    static boolean windowed(List<QualityRule> rules) {
        return rules.stream().anyMatch(rule -> Boolean.TRUE.equals(rule.getWindowed()));
    }

    static String encode(ObjectMapper json, SyncTask task, List<QualityRule> rules, Endpoints endpoints) {
        var snapshot = new QualitySnapshot(task.getProjectId(), task.getId(), task.getTargetId(),
                task.getTargetTable(), task.getSourceId(), windowed(rules) ? Window.of(task) : null, rules, endpoints);
        try {
            return json.writeValueAsString(snapshot);
        } catch (JsonProcessingException ex) {
            throw new BusinessException("质量规则快照保存失败", ex);
        }
    }

    static QualitySnapshot decode(ObjectMapper json, String content, long taskId) {
        try {
            var snapshot = json.readValue(content, QualitySnapshot.class);
            require(snapshot != null && Objects.equals(snapshot.taskId(), taskId) && snapshot.rules() != null
                    && snapshot.rules().stream().allMatch(rule -> rule != null && rule.getId() != null
                    && Objects.equals(rule.getTaskId(), taskId)), "质量规则快照不完整或与任务不符");
            return snapshot;
        } catch (JsonProcessingException ex) {
            throw new BusinessException("质量规则快照损坏，无法确认原检测范围", ex);
        }
    }

    List<QualityRule> strongRules() {
        return rules.stream().filter(rule -> Boolean.TRUE.equals(rule.getStrongRule())).toList();
    }

    void verify(SyncTask task, List<QualityRule> selected) {
        boolean reconcile = selected.stream().anyMatch(rule -> QualityCheck.reconciles(rule.getComparison()));
        require(Objects.equals(projectId, task.getProjectId()) && Objects.equals(targetId, task.getTargetId())
                && Objects.equals(targetTable, task.getTargetTable())
                && (!reconcile || Objects.equals(sourceId, task.getSourceId()))
                && (!windowed(selected) || Objects.equals(window, Window.of(task))),
                task.getName() + " 的检测范围已改变，无法按原实例检测");
    }
}
