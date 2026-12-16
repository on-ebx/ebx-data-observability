package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ObsConfig;
import org.springframework.boot.convert.DurationStyle;

import static com.on.ebx.observability.api.Forms.trim;

/** One data-health check (a watched table) as the Data health screen sends it. */
public record CheckForm(String instances, String dataspace, String dataset, String table, String freshness,
                        Double volumeDeviation, Long minRows, Long maxRows, String dateField, String label) {

    public ObsConfig.Check toCheck() {
        ObsConfig.Check c = new ObsConfig.Check();
        c.setInstances(trim(instances) == null ? "*" : trim(instances));
        c.setDataspace(trim(dataspace));
        c.setDataset(trim(dataset));
        String t = trim(table);
        c.setTable(t == null ? null : (t.startsWith("/") ? t : "/root/" + t));
        c.setFreshness(trim(freshness) == null ? null : DurationStyle.detectAndParse(trim(freshness)));
        c.setVolumeDeviation(volumeDeviation);
        c.setMinRows(minRows);
        c.setMaxRows(maxRows);
        c.setDateField(trim(dateField));
        c.setLabel(trim(label));
        return c;
    }
}
