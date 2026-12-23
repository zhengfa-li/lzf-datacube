package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ndicsh.datax.api.dto.Inputs.AssetInput;
import com.ndicsh.datax.api.dto.Inputs.LayerInput;
import com.ndicsh.datax.api.dto.Inputs.ProjectInput;
import com.ndicsh.datax.api.dto.Inputs.SourceInput;
import com.ndicsh.datax.api.entity.Asset;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.BaseEntity;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.entity.Layer;
import com.ndicsh.datax.api.entity.Project;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.AssetMapper;
import com.ndicsh.datax.api.mapper.LayerMapper;
import com.ndicsh.datax.api.mapper.ProjectMapper;
import com.ndicsh.datax.api.mapper.SourceMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 项目、数据源和目录维护，按项目串行校验关联关系。 */
@Service
public class CatalogService {
    private final TransactionTemplate transactions;
    private final ProjectMapper projects;
    private final BackfillMapper backfills;
    private final ResourceRecords records;
    private final SourceMapper sources;
    private final LayerMapper layers;
    private final AssetMapper assets;
    private final SyncTaskMapper tasks;
    private final TaskRunMapper runs;
    private final WorkflowMapper workflows;
    private final WorkflowRunMapper workflowRuns;
    private final SecretStore secrets;
    private final MetadataService metadata;
    private final SourceImpactService sourceImpacts;

    public CatalogService(TransactionTemplate transactions, ProjectMapper projects, BackfillMapper backfills,
                          ResourceRecords records, SourceMapper sources, LayerMapper layers, AssetMapper assets,
                          SyncTaskMapper tasks, TaskRunMapper runs, WorkflowMapper workflows,
                          WorkflowRunMapper workflowRuns, SecretStore secrets, MetadataService metadata,
                          SourceImpactService sourceImpacts) {
        this.transactions = transactions;
        this.projects = projects;
        this.backfills = backfills;
        this.records = records;
        this.sources = sources;
        this.layers = layers;
        this.assets = assets;
        this.tasks = tasks;
        this.runs = runs;
        this.workflows = workflows;
        this.workflowRuns = workflowRuns;
        this.secrets = secrets;
        this.metadata = metadata;
        this.sourceImpacts = sourceImpacts;
    }

    static <T extends BaseEntity> T get(BaseMapper<T> mapper, long id) {
        T entity = mapper.selectById(id);
        require(entity != null, "记录不存在或已删除");
        return entity;
    }

    static <T extends BaseEntity> T save(BaseMapper<T> mapper, T entity) {
        if (entity.getId() == null) {
            require(mapper.insert(entity) == 1, "新增记录失败");
        } else {
            require(mapper.updateById(entity) == 1, "记录已失效，请刷新");
        }
        return get(mapper, entity.getId());
    }

    static String text(String value) {
        return value == null ? "" : value.strip();
    }

    static void checkProject(long expected, long actual) {
        require(expected == actual, "记录不属于当前项目");
    }

    /** 同一项目下的结构变更串行化，避免删除后创建孤立关联。 */
    void lockProject(long id) {
        require(projects.selectOne(lambdaQuery(Project.class).eq(Project::getId, id)
                .last("FOR UPDATE")) != null, "项目不存在或已删除");
    }

    public List<Project> projects() {
        return projects.selectList(lambdaQuery(Project.class).orderByDesc(Project::getId));
    }

    /** 单实例项目名称互斥，锁覆盖事务提交。 */
    public synchronized Project saveProject(Long id, ProjectInput input) {
        return transactions.execute(status -> writeProject(id, input));
    }

    private Project writeProject(Long id, ProjectInput input) {
        require(!projects.exists(lambdaQuery(Project.class).eq(Project::getName, text(input.name()))
                .ne(id != null, Project::getId, id)), "项目名称已存在");
        if (id != null) {
            lockProject(id);
        }
        Project item = new Project();
        item.setId(id);
        item.setName(text(input.name()));
        item.setDescription(text(input.description()));
        Project saved = save(projects, item);
        if (id == null) {
            defaultLayer(saved.getId(), "ODS", "原始数据层", 10, "保留源系统的原始明细");
            defaultLayer(saved.getId(), "DWD", "明细数据层", 20, "清洗、规范化业务明细");
            defaultLayer(saved.getId(), "DIM", "公共维度层", 30, "统一业务维度与属性");
            defaultLayer(saved.getId(), "DWS", "汇总数据层", 40, "按主题和粒度汇总指标");
            defaultLayer(saved.getId(), "ADS", "应用数据层", 50, "面向报表和应用提供数据");
        }
        return saved;
    }

    private void defaultLayer(long projectId, String code, String name, int order, String description) {
        Layer layer = new Layer();
        layer.setProjectId(projectId);
        layer.setCode(code);
        layer.setName(name);
        layer.setSortOrder(order);
        layer.setDescription(description);
        require(layers.insert(layer) == 1, "初始化默认分层失败");
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteProject(long id) {
        lockProject(id);
        require(!tasks.exists(lambdaQuery(SyncTask.class).eq(SyncTask::getProjectId, id))
                && !sources.exists(lambdaQuery(Source.class).eq(Source::getProjectId, id))
                && !assets.exists(lambdaQuery(Asset.class).eq(Asset::getProjectId, id)), "请先删除项目中的任务、资产和数据源");
        require(!workflows.exists(lambdaQuery(Workflow.class).eq(Workflow::getProjectId, id)), "请先删除工作流");
        records.remove(id, null, null);
        backfills.delete(lambdaQuery(Backfill.class).eq(Backfill::getProjectId, id));
        workflowRuns.delete(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getProjectId, id));
        layers.delete(lambdaQuery(Layer.class).eq(Layer::getProjectId, id));
        runs.delete(lambdaQuery(TaskRun.class).eq(TaskRun::getProjectId, id));
        require(projects.deleteById(id) == 1, "项目已失效，请刷新");
    }

    public List<Source> sources(long projectId) {
        return sources.selectList(lambdaQuery(Source.class).eq(Source::getProjectId, projectId)
                .orderByDesc(Source::getId));
    }

    public Source source(long id) {
        return get(sources, id);
    }

    Source source(long projectId, long id) {
        Source source = source(id);
        checkProject(projectId, source.getProjectId());
        return source;
    }

    public SourceImpactService.Impact sourceImpact(long projectId, long id) {
        return sourceImpacts.inspect(source(projectId, id), false);
    }

    @Transactional(rollbackFor = Exception.class)
    public Source saveSource(Long id, SourceInput input, String impactToken) {
        lockProject(input.projectId());
        require(!sources.exists(lambdaQuery(Source.class).eq(Source::getProjectId, input.projectId())
                .eq(Source::getName, text(input.name())).ne(id != null, Source::getId, id)), "数据源名称已存在");
        Source item = id == null ? new Source() : source(input.projectId(), id);
        String type = input.dbType() == null ? "MYSQL" : input.dbType();
        if (id != null) {
            require(type.equals(item.getDbType()), "已保存的连接不能切换数据库类型，请新建连接");
        }
        item.setDbType(type);
        require(!item.postgres() || input.databaseName().length() <= 63, "PostgreSQL 库名最长 63 字节");
        String schema = text(input.schemaName());
        String targetSchema = item.postgres() ? (schema.isEmpty() ? "public" : schema) : "";
        if (id != null) {
            sourceImpacts.verify(item, input, targetSchema, impactToken);
        } else {
            require(input.watermarkChoices().isEmpty(), "新建数据源不能修改增量位点");
        }
        item.setSchemaName(targetSchema);
        String password = input.password() == null ? "" : input.password();
        if (id == null || !password.isEmpty()) {
            item.setSecret(secrets.seal(password));
        } else if (!input.host().equals(item.getHost()) || !input.port().equals(item.getPort())
                || !input.username().equals(item.getUsername())) {
            require(secrets.open(item.getSecret()).isEmpty(), "更换主机、端口或账号时请重新输入密码");
        }
        item.setProjectId(input.projectId());
        item.setName(text(input.name()));
        item.setHost(input.host());
        item.setPort(input.port());
        item.setDatabaseName(input.databaseName());
        item.setUsername(input.username());
        item.setDescription(text(input.description()));
        return save(sources, item);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteSource(long id) {
        long projectId = source(id).getProjectId();
        lockProject(projectId);
        require(!assets.exists(lambdaQuery(Asset.class).eq(Asset::getSourceId, id))
                && !tasks.exists(lambdaQuery(SyncTask.class)
                        .eq(SyncTask::getSourceId, id).or().eq(SyncTask::getTargetId, id)),
                "该数据源仍有关联资产或任务");
        require(sources.deleteById(id) == 1, "数据源已失效，请刷新");
    }

    public List<Layer> layers(long projectId) {
        return layers.selectList(lambdaQuery(Layer.class).eq(Layer::getProjectId, projectId)
                .orderByAsc(Layer::getSortOrder).orderByAsc(Layer::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public Layer saveLayer(Long id, LayerInput input) {
        lockProject(input.projectId());
        if (id != null) {
            checkProject(input.projectId(), get(layers, id).getProjectId());
        }
        require(!layers.exists(lambdaQuery(Layer.class).eq(Layer::getProjectId, input.projectId())
                .eq(Layer::getCode, input.code().toUpperCase(Locale.ROOT))
                .ne(id != null, Layer::getId, id)), "分层编码已存在");
        Layer item = new Layer();
        item.setId(id);
        item.setProjectId(input.projectId());
        item.setCode(input.code().toUpperCase(Locale.ROOT));
        item.setName(text(input.name()));
        item.setSortOrder(input.sortOrder());
        item.setDescription(text(input.description()));
        return save(layers, item);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteLayer(long id) {
        lockProject(get(layers, id).getProjectId());
        require(!assets.exists(lambdaQuery(Asset.class).eq(Asset::getLayerId, id)), "请先移走此层中的资产");
        require(layers.deleteById(id) == 1, "分层已失效，请刷新");
    }

    public List<Asset> assets(long projectId) {
        return assets.selectList(lambdaQuery(Asset.class).eq(Asset::getProjectId, projectId).orderByDesc(Asset::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public Asset saveAsset(Long id, AssetInput input) {
        lockProject(input.projectId());
        if (id != null) {
            checkProject(input.projectId(), get(assets, id).getProjectId());
        }
        checkProject(input.projectId(), get(layers, input.layerId()).getProjectId());
        metadata.columns(source(input.projectId(), input.sourceId()), input.tableName());
        require(!assets.exists(lambdaQuery(Asset.class).eq(Asset::getProjectId, input.projectId())
                .eq(Asset::getSourceId, input.sourceId()).eq(Asset::getTableName, input.tableName())
                .ne(id != null, Asset::getId, id)), "该表已登记为资产");
        Asset item = new Asset();
        item.setId(id);
        item.setProjectId(input.projectId());
        item.setSourceId(input.sourceId());
        item.setLayerId(input.layerId());
        item.setTableName(input.tableName());
        item.setName(text(input.name()));
        item.setDescription(text(input.description()));
        return save(assets, item);
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteAsset(long id) {
        lockProject(get(assets, id).getProjectId());
        require(assets.deleteById(id) == 1, "资产已失效，请刷新");
    }
}
