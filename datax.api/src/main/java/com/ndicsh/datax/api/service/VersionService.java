package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.VersionStore.Key;
import com.ndicsh.datax.api.service.VersionStore.Summary;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.checkProject;

/** 历史查询与回滚均按项目、资源类型、资源 ID 隔离。 */
@Service
@RequiredArgsConstructor
public class VersionService {
    private static final Pattern SQL_STRING = Pattern.compile("'[^']*+'");
    private final VersionStore versions;
    private final TaskService tasks;
    private final WorkflowService workflows;
    private final WorkflowStore workflowStore;
    private final CatalogService catalog;
    private final ObjectMapper json;

    public record Rollback(@Positive long projectId, @NotNull String type, @Positive long resourceId,
                           @Positive int versionNo, @Positive int expectedVersion,
                           @Size(max = 5) String watermarkAction, @Size(max = 32) String watermark,
                           @Size(max = 32) String expectedWatermark) {
    }

    public record Field(String field, JsonNode from, JsonNode to, boolean changed) {
    }

    private void checkResource(Key key) {
        long projectId = key.isTask() ? tasks.find(key.resourceId()).getProjectId()
                : workflows.find(key.resourceId()).getProjectId();
        checkProject(key.projectId(), projectId);
    }

    public List<Summary> history(Key key) {
        checkResource(key);
        return versions.history(key);
    }

    public List<Field> diff(Key key, int from, int to) {
        checkResource(key);
        JsonNode left = json.valueToTree(versions.read(key, from));
        JsonNode right = from == to ? left : json.valueToTree(versions.read(key, to));
        Set<String> fields = new LinkedHashSet<>();
        left.fieldNames().forEachRemaining(fields::add);
        right.fieldNames().forEachRemaining(fields::add);
        return fields.stream().map(name -> {
            JsonNode oldValue = left.path(name);
            JsonNode newValue = right.path(name);
            return new Field(name, display(name, oldValue), display(name, newValue), !oldValue.equals(newValue));
        }).toList();
    }

    private static JsonNode display(String field, JsonNode value) {
        // 用原值计算差异，预览中隐藏 SQL 字符串常量。
        if ("querySql".equals(field) && value.isTextual()) {
            return TextNode.valueOf(SQL_STRING.matcher(value.asText()).replaceAll("'***'"));
        }
        return value;
    }

    @Transactional(rollbackFor = Exception.class)
    public int rollback(Rollback input) {
        Key key = new Key(input.projectId(), input.type(), input.resourceId());
        require(input.versionNo() > 0 && input.versionNo() < input.expectedVersion(), "请选择早于当前版本的配置");
        catalog.lockProject(key.projectId());
        SyncTask current = key.isTask() ? tasks.lock(key.resourceId()) : null;
        checkProject(key.projectId(), key.isTask() ? current.getProjectId()
                : workflowStore.lock(key.resourceId()).getProjectId());
        int latest = versions.latest(key);
        require(latest == input.expectedVersion(), "配置已更新，请刷新版本列表后重试");
        Object snapshot = versions.read(key, input.versionNo());
        // 复用保存路径中的运行、补数据、工作流引用检查和定义校验。保存钩子会追加版本。
        if (snapshot instanceof VersionSnapshot.Task task) {
            tasks.store(key.resourceId(), task.restore(current, input));
        } else {
            workflows.saveDefinition(key.resourceId(), ((VersionSnapshot.Flow) snapshot).restore(key.projectId(), latest));
        }
        versions.markRestored(key, latest + 1, input.versionNo());
        return latest + 1;
    }
}
