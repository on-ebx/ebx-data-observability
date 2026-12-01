package com.on.ebx.observability.api;

import com.on.ebx.observability.collect.Probes;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxCatalog;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.on.ebx.observability.api.Forms.blank;

/** Configuration > Data health: the watched tables, and the picker that reads the dataspaces, datasets and tables of EBX. */
@RestController
@RequestMapping("/api/v1")
public class DataHealthController {

    private final ConfigService config;
    private final ConfigView view;
    private final Probes probes;
    private final EbxCatalog catalog;

    public DataHealthController(ConfigService config, ConfigView view, Probes probes, EbxCatalog catalog) {
        this.config = config;
        this.view = view;
        this.probes = probes;
        this.catalog = catalog;
    }

    // ---------------------------------------------------------------- data-health picker (Full)
    @GetMapping("/admin/catalog/{id}/dataspaces")
    public List<EbxCatalog.Node> catalogDataspaces(@PathVariable String id, @RequestParam(required = false) String parent) {
        notEbx5(id);
        return catalog.dataspaces(instance(id), parent);
    }

    @GetMapping("/admin/catalog/{id}/datasets")
    public List<EbxCatalog.Node> catalogDatasets(@PathVariable String id, @RequestParam String dataspace,
                                                 @RequestParam(required = false) String parent) {
        notEbx5(id);
        return catalog.datasets(instance(id), dataspace, parent);
    }

    @GetMapping("/admin/catalog/{id}/tables")
    public List<EbxCatalog.Table> catalogTables(@PathVariable String id, @RequestParam String dataspace, @RequestParam String dataset) {
        notEbx5(id);
        return catalog.tables(instance(id), dataspace, dataset);
    }

    /** Data health is not offered for EBX 5.9 and 5.10: the picker says why instead of failing on their REST answers. */
    private void notEbx5(String id) {
        if (probes.isEbx5(instance(id))) {
            throw new IllegalStateException(Probes.DATA_HEALTH_EBX5);
        }
    }

    private ObsConfig.Instance instance(String id) {
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment " + id);
        }
        return in;
    }

    public record BulkChecks(List<CheckForm> items, String mode) { }

    /** Adds (or replaces) several data-health checks at once; duplicates are skipped. */
    @PostMapping("/config/checks/bulk")
    public Map<String, Object> bulkChecks(@RequestBody BulkChecks body) throws IOException {
        List<ObsConfig.Check> list = "replace".equalsIgnoreCase(body.mode()) ? new ArrayList<>() : new ArrayList<>(config.get().getChecks());
        int added = 0;
        for (CheckForm f : body.items() == null ? List.<CheckForm>of() : body.items()) {
            ObsConfig.Check c = f.toCheck();
            if (blank(c.getDataspace()) || blank(c.getDataset()) || blank(c.getTable())) {
                continue;
            }
            boolean dup = list.stream().anyMatch(x -> x.subject().equalsIgnoreCase(c.subject())
                    && String.valueOf(x.getInstances()).equalsIgnoreCase(String.valueOf(c.getInstances())));
            if (!dup) {
                list.add(c);
                added++;
            }
        }
        config.saveChecks(list);
        return Map.of("added", added, "total", list.size(), "warnings", view.warnings());
    }

    /** EBX did not answer the picker as expected: the gateway's problem, not the request's. */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> ebxError(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", String.valueOf(e.getMessage())));
    }

    // ---------------------------------------------------------------- table checks
    @PostMapping("/config/checks")
    public Map<String, Object> addCheck(@RequestBody CheckForm form, @RequestParam(required = false) Integer index) throws IOException {
        ObsConfig.Check c = form.toCheck();
        if (blank(c.getDataspace()) || blank(c.getDataset()) || blank(c.getTable())) {
            throw new IllegalArgumentException("Dataspace, dataset and table are required.");
        }
        List<ObsConfig.Check> list = new ArrayList<>(config.get().getChecks());
        if (index != null && index >= 0 && index < list.size()) {
            list.set(index, c);
        } else {
            list.add(c);
        }
        config.saveChecks(list);
        return Map.of("saved", c.subject(), "warnings", view.warnings());
    }

    @DeleteMapping("/config/checks/{index}")
    public Map<String, Object> deleteCheck(@PathVariable int index) throws IOException {
        List<ObsConfig.Check> list = new ArrayList<>(config.get().getChecks());
        if (index < 0 || index >= list.size()) {
            return Map.of("removed", false);
        }
        list.remove(index);
        config.saveChecks(list);
        return Map.of("removed", true);
    }
}
