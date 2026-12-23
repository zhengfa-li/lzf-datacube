package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Inputs.AssetInput;
import com.ndicsh.datax.api.dto.Inputs.LayerInput;
import com.ndicsh.datax.api.dto.Inputs.ProjectInput;
import com.ndicsh.datax.api.dto.Inputs.SourceInput;
import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.Asset;
import com.ndicsh.datax.api.entity.Layer;
import com.ndicsh.datax.api.entity.Project;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.service.CatalogService;
import com.ndicsh.datax.api.service.MetadataService;
import com.ndicsh.datax.api.service.SourceImpactService.Impact;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

import static com.ndicsh.datax.api.dto.Result.ok;

/** 项目、数据源、分层、数据资产及只读元数据查询接口。 */
@RestController
@RequestMapping("/api")
public class CatalogController {
    private final CatalogService catalog;
    private final MetadataService metadata;

    public CatalogController(CatalogService catalog, MetadataService metadata) {
        this.catalog = catalog;
        this.metadata = metadata;
    }

    @GetMapping("/projects")
    public Result<List<Project>> projects() {
        return ok(catalog.projects());
    }

    @PostMapping("/projects")
    public Result<Project> createProject(@Valid @RequestBody ProjectInput input) {
        return ok(catalog.saveProject(null, input));
    }

    @PutMapping("/projects/{id}")
    public Result<Project> updateProject(@PathVariable long id, @Valid @RequestBody ProjectInput input) {
        return ok(catalog.saveProject(id, input));
    }

    @DeleteMapping("/projects/{id}")
    public Result<Void> deleteProject(@PathVariable long id) {
        catalog.deleteProject(id);
        return ok(null);
    }

    @GetMapping("/sources")
    public Result<List<Source>> sources(@RequestParam long projectId) {
        return ok(catalog.sources(projectId));
    }

    @PostMapping("/sources")
    public Result<Source> createSource(@Valid @RequestBody SourceInput input) {
        return ok(catalog.saveSource(null, input, null));
    }

    @GetMapping("/sources/{id}/impact")
    public Result<Impact> sourceImpact(@PathVariable long id, @RequestParam long projectId) {
        return ok(catalog.sourceImpact(projectId, id));
    }

    @PutMapping("/sources/{id}")
    public Result<Source> updateSource(@PathVariable long id, @Valid @RequestBody SourceInput input,
                                       @RequestParam(required = false) String impactToken) {
        return ok(catalog.saveSource(id, input, impactToken));
    }

    @DeleteMapping("/sources/{id}")
    public Result<Void> deleteSource(@PathVariable long id) {
        catalog.deleteSource(id);
        return ok(null);
    }

    @GetMapping("/layers")
    public Result<List<Layer>> layers(@RequestParam long projectId) {
        return ok(catalog.layers(projectId));
    }

    @PostMapping("/layers")
    public Result<Layer> createLayer(@Valid @RequestBody LayerInput input) {
        return ok(catalog.saveLayer(null, input));
    }

    @PutMapping("/layers/{id}")
    public Result<Layer> updateLayer(@PathVariable long id, @Valid @RequestBody LayerInput input) {
        return ok(catalog.saveLayer(id, input));
    }

    @DeleteMapping("/layers/{id}")
    public Result<Void> deleteLayer(@PathVariable long id) {
        catalog.deleteLayer(id);
        return ok(null);
    }

    @GetMapping("/assets")
    public Result<List<Asset>> assets(@RequestParam long projectId) {
        return ok(catalog.assets(projectId));
    }

    @PostMapping("/assets")
    public Result<Asset> createAsset(@Valid @RequestBody AssetInput input) {
        return ok(catalog.saveAsset(null, input));
    }

    @PutMapping("/assets/{id}")
    public Result<Asset> updateAsset(@PathVariable long id, @Valid @RequestBody AssetInput input) {
        return ok(catalog.saveAsset(id, input));
    }

    @DeleteMapping("/assets/{id}")
    public Result<Void> deleteAsset(@PathVariable long id) {
        catalog.deleteAsset(id);
        return ok(null);
    }

    @PostMapping("/sources/{id}/test")
    public Result<String> test(@PathVariable long id) {
        return ok(metadata.test(catalog.source(id)));
    }

    @GetMapping("/sources/{id}/tables")
    public Result<List<String>> tables(@PathVariable long id) {
        return ok(metadata.tables(catalog.source(id)));
    }

    @GetMapping("/sources/{id}/columns")
    public Result<List<MetadataService.Column>> columns(@PathVariable long id, @RequestParam String table) {
        return ok(metadata.columns(catalog.source(id), table));
    }

    @GetMapping("/sources/{id}/preview")
    public Result<List<Map<String, String>>> preview(@PathVariable long id, @RequestParam String table) {
        return ok(metadata.preview(catalog.source(id), table));
    }
}
