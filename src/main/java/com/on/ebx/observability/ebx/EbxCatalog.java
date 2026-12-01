package com.on.ebx.observability.ebx;

import tools.jackson.databind.JsonNode;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Browses dataspaces, datasets and tables through the EBX data REST service,
 * for the data-health picker. Read-only, paged, and only what the monitoring
 * user is allowed to see.
 */
@Component
public class EbxCatalog {

    public record Node(String name, String label, boolean hasChildren) { }

    public record Table(String path, String label) { }

    private static final int MAX_PAGES = 20;

    private final EbxClient ebx;

    public EbxCatalog(EbxClient ebx) {
        this.ebx = ebx;
    }

    /** Root dataspaces when parent is blank, otherwise the children of that dataspace. */
    public List<Node> dataspaces(ObsConfig.Instance in, String parent) {
        String path = parent == null || parent.isBlank()
                ? EbxClient.DATA + "?pageSize=100"
                : EbxClient.DATA + "B" + EbxClient.enc(parent) + ":children?pageSize=100";
        List<Node> out = new ArrayList<>();
        for (JsonNode row : rows(in, path)) {
            String key = text(row, "key");
            if (key == null) {
                continue;
            }
            String name = key.startsWith("B") ? key.substring(1) : key;
            if (row.path("closed").asBoolean(false)) {
                continue;
            }
            out.add(new Node(name, text(row, "label") != null ? text(row, "label") : name, row.path("hasChildren").asBoolean(false)));
        }
        return out;
    }

    /** Root datasets of a dataspace when parent is blank, otherwise the children of that dataset. */
    public List<Node> datasets(ObsConfig.Instance in, String dataspace, String parent) {
        String base = EbxClient.DATA + "B" + EbxClient.enc(dataspace);
        String path = parent == null || parent.isBlank()
                ? base + "?pageSize=100"
                : base + "/" + EbxClient.enc(parent) + ":children?pageSize=100";
        List<Node> out = new ArrayList<>();
        for (JsonNode row : rows(in, path)) {
            String key = text(row, "key");
            if (key != null) {
                out.add(new Node(key, text(row, "label") != null ? text(row, "label") : key, row.path("hasChildren").asBoolean(false)));
            }
        }
        return out;
    }

    /** Tables of a dataset, with their paths, read from the dataset tree. */
    public List<Table> tables(ObsConfig.Instance in, String dataspace, String dataset) {
        String path = EbxClient.DATA + "B" + EbxClient.enc(dataspace) + "/" + EbxClient.enc(dataset)
                + "?includeDetails=false&includeMetamodel=true&includeContent=false";
        EbxClient.Result r = ebx.get(in, path, true);
        if (!r.ok()) {
            r = ebx.get(in, EbxClient.DATA + "B" + EbxClient.enc(dataspace) + "/" + EbxClient.enc(dataset), true);
        }
        if (!r.ok()) {
            throw new IllegalStateException("EBX answered HTTP " + r.status() + (r.error() != null ? " (" + r.error() + ")" : ""));
        }
        List<Table> out = new ArrayList<>();
        JsonNode root = EbxJson.parse(r.body());
        collectTables(root, out, 0);
        if (out.isEmpty() && root != null) {
            compactTree(root, "", out, 0);
        }
        return out;
    }

    private static void collectTables(JsonNode n, List<Table> out, int depth) {
        if (n == null || depth > 40) {
            return;
        }
        if (n.isObject()) {
            if ("table".equals(n.path("type").asString()) && n.hasNonNull("pathInDataset")) {
                out.add(new Table(n.get("pathInDataset").asString(), n.path("label").asString(n.path("name").asString())));
            }
            Iterator<JsonNode> it = n.iterator();
            while (it.hasNext()) {
                collectTables(it.next(), out, depth + 1);
            }
        } else if (n.isArray()) {
            for (JsonNode c : n) {
                collectTables(c, out, depth + 1);
            }
        }
    }

    /** Compact tree: {"root":{"group":{"table":{}},"table2":{}}}; empty objects are tables. */
    private static void compactTree(JsonNode n, String prefix, List<Table> out, int depth) {
        if (!n.isObject() || depth > 20) {
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> it = n.properties().iterator();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getKey().equals("hasChildren") || !e.getValue().isObject()) {
                continue;
            }
            String p = prefix + "/" + e.getKey();
            if (e.getValue().isEmpty() && depth > 0) {
                out.add(new Table(p, e.getKey()));
            } else {
                compactTree(e.getValue(), p, out, depth + 1);
            }
        }
    }

    private List<JsonNode> rows(ObsConfig.Instance in, String firstPath) {
        List<JsonNode> out = new ArrayList<>();
        String path = firstPath;
        for (int page = 0; page < MAX_PAGES && path != null; page++) {
            EbxClient.Result r = ebx.get(in, path, true);
            if (!r.ok()) {
                throw new IllegalStateException("EBX answered HTTP " + r.status() + (r.error() != null ? " (" + r.error() + ")" : ""));
            }
            JsonNode root = EbxJson.parse(r.body());
            if (root == null) {
                break;
            }
            for (JsonNode row : root.path("rows")) {
                out.add(row);
            }
            String next = root.path("pagination").path("nextPage").asString(null);
            path = next == null || next.isBlank() || "null".equals(next) ? null : relative(next);
        }
        return out;
    }

    /** Next-page links are absolute; keep the part from /ebx-dataservices on. */
    static String relative(String url) {
        int i = url.indexOf("/ebx-dataservices/");
        return i >= 0 ? url.substring(i) : null;
    }

    private static String text(JsonNode row, String field) {
        JsonNode v = EbxJson.unwrap(row.get(field));
        return v == null || v.isNull() || v.isMissingNode() ? null : (v.isValueNode() ? v.asString() : null);
    }
}
