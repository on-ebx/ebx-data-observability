package com.on.ebx.observability.api;

import com.on.ebx.observability.collect.Snapshot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a viewer (and an AI assistant over MCP) gets of an environment's latest check: everything but addresses and
 * folders, as for the settings ({@link ConfigView.Overview#forViewer()}). Administrators get the check as it is.
 */
public final class SnapshotView {

    private SnapshotView() {
    }

    /** The check without the EBX addresses (baseUrl, ebxUrl) and the folders of EBX and its server. */
    public static JsonNode forViewer(ObjectMapper mapper, Snapshot s) {
        ObjectNode n = mapper.valueToTree(s);
        n.remove("baseUrl");
        n.remove("ebxUrl");
        if (n.get("platform") instanceof ObjectNode p) {
            p.remove("ebxHome");
            p.remove("catalinaBase");
        }
        return n;
    }
}
