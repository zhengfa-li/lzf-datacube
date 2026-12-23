package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ndicsh.datax.api.entity.ConfigVersion;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.mapper.ConfigVersionMapper;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 在任务或工作流的保存事务和项目锁内分配版本号。 */
@Service
public class VersionStore {
    private final ConfigVersionMapper versions;
    private final ObjectMapper json;

    public VersionStore(ConfigVersionMapper versions, ObjectMapper json) {
        this.versions = versions;
        this.json = json;
    }

    public record Key(long projectId, String type, long resourceId) {
        public Key {
            require(projectId > 0 && resourceId > 0, "请选择项目及资源");
            require("TASK".equals(type) || "WORKFLOW".equals(type), "不支持的版本类型");
        }

        boolean isTask() {
            return "TASK".equals(type);
        }
    }

    public record Summary(int versionNo, Integer restoredFrom, LocalDateTime addedTime) {
    }

    /** 和列表读取共用同一个快照，按资源一次取回当前版本，不读取历史配置正文。 */
    Map<Long, Integer> currentVersions(long projectId, String type) {
        return versions.selectList(Wrappers.query(ConfigVersion.class)
                        .select("resource_id", "MAX(version_no) AS version_no")
                        .eq("project_id", projectId).eq("resource_type", type).groupBy("resource_id"))
                .stream().collect(Collectors.toMap(ConfigVersion::getResourceId, ConfigVersion::getVersionNo));
    }

    /** 在定义行锁内检查。未建档的原始定义视为 V1，首次运行补录基线不会使编辑失效。 */
    int checkEdit(Key key, Integer expected) {
        require(expected != null, "缺少配置版本，请重新打开编辑页");
        int current = latest(key);
        require(expected == Math.max(1, current),
                "配置已更新至 V" + current + "，本次未保存。请查看版本差异后重新打开编辑页。");
        return current;
    }

    void recordTask(SyncTask before, SyncTask saved, int current) {
        int version = record(new Key(saved.getProjectId(), "TASK", saved.getId()), current,
                before == null ? null : VersionSnapshot.Task.from(before), VersionSnapshot.Task.from(saved));
        saved.setConfigVersion(version);
    }

    void recordWorkflow(Workflow before, Workflow saved, int current) {
        int version = record(new Key(saved.getProjectId(), "WORKFLOW", saved.getId()), current,
                before == null ? null : VersionSnapshot.Flow.from(before), VersionSnapshot.Flow.from(saved));
        saved.setConfigVersion(version);
    }

    int forRun(SyncTask task) {
        return forRun(new Key(task.getProjectId(), "TASK", task.getId()), () -> VersionSnapshot.Task.from(task));
    }

    int forRun(Workflow flow) {
        return forRun(new Key(flow.getProjectId(), "WORKFLOW", flow.getId()), () -> VersionSnapshot.Flow.from(flow));
    }

    /** 调用方已持有定义行锁。只有尚无历史版本的旧定义需要在首次运行时建档。 */
    private int forRun(Key key, Supplier<Object> baseline) {
        int current = latest(key);
        if (current > 0) {
            return current;
        }
        insert(key, 1, baseline.get());
        return 1;
    }

    private int record(Key key, int number, Object before, Object saved) {
        if (number == 0 && before != null) {
            // 升级前已存在的定义，第一次编辑时先保存旧值。
            insert(key, ++number, before);
        }
        insert(key, number + 1, saved);
        return number + 1;
    }

    private void insert(Key key, int number, Object value) {
        ConfigVersion item = new ConfigVersion();
        item.setProjectId(key.projectId());
        item.setResourceType(key.type());
        item.setResourceId(key.resourceId());
        item.setVersionNo(number);
        try {
            item.setConfigJson(json.writeValueAsString(value));
        } catch (JacksonException ex) {
            throw new BusinessException("配置版本序列化失败", ex);
        }
        require(versions.insert(item) == 1, "保存配置版本失败");
    }

    private static LambdaQueryWrapper<ConfigVersion> query(Key key) {
        return lambdaQuery(ConfigVersion.class).eq(ConfigVersion::getProjectId, key.projectId())
                .eq(ConfigVersion::getResourceType, key.type()).eq(ConfigVersion::getResourceId, key.resourceId());
    }

    int latest(Key key) {
        ConfigVersion item = versions.selectOne(query(key).select(ConfigVersion::getVersionNo)
                .orderByDesc(ConfigVersion::getVersionNo).last("LIMIT 1"));
        return item == null ? 0 : item.getVersionNo();
    }

    List<Summary> history(Key key) {
        return versions.selectList(query(key)
                        .select(ConfigVersion::getVersionNo, ConfigVersion::getRestoredFrom, ConfigVersion::getAddedTime)
                        .orderByDesc(ConfigVersion::getVersionNo)).stream()
                .map(v -> new Summary(v.getVersionNo(), v.getRestoredFrom(), v.getAddedTime())).toList();
    }

    Object read(Key key, int number) {
        ConfigVersion item = versions.selectOne(query(key).eq(ConfigVersion::getVersionNo, number));
        require(item != null, "该配置版本不存在或已删除");
        try {
            Class<?> type = key.isTask() ? VersionSnapshot.Task.class : VersionSnapshot.Flow.class;
            Object value = json.readValue(item.getConfigJson(), type);
            require(value != null, "配置版本内容为空");
            return value;
        } catch (JacksonException ex) {
            throw new BusinessException("配置版本内容损坏", ex);
        }
    }

    /** 同一事务中只标记本次保存刚追加的版本，任何失败都撤销整次回滚。 */
    void markRestored(Key key, int number, int original) {
        require(versions.update(lambdaUpdate(ConfigVersion.class)
                .eq(ConfigVersion::getProjectId, key.projectId())
                .eq(ConfigVersion::getResourceType, key.type()).eq(ConfigVersion::getResourceId, key.resourceId())
                .eq(ConfigVersion::getVersionNo, number).isNull(ConfigVersion::getRestoredFrom)
                .set(ConfigVersion::getRestoredFrom, original)) == 1, "记录回滚来源失败");
    }
}
