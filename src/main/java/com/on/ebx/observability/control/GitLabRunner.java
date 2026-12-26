package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** type=gitlab: creates a pipeline on ref with the parameters as variables, then follows it until it ends. */
final class GitLabRunner implements Runner {

    private static final Set<String> ENDED = Set.of("success", "failed", "canceled", "skipped");

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        String api = ControlHttp.base(a.getUrl(), "https://gitlab.com") + "/api/v4/projects/" + ControlHttp.enc(a.getProject());
        Map<String, String> auth = Map.of("PRIVATE-TOKEN", step.secret(a.getToken()));
        String ref = a.getRef() == null || a.getRef().isBlank() ? "main" : a.getRef().trim();
        List<Map<String, String>> vars = new ArrayList<>();
        a.getParameters().forEach((k, v) -> vars.add(Map.of("key", k, "value", v == null ? "" : v)));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ref", ref);
        body.put("variables", vars);
        step.log("Starting a GitLab pipeline of " + a.getProject() + " on " + ref + ".");
        JsonNode p = ControlHttp.expectOk(ControlHttp.postJson(api + "/pipeline", auth, body, step.deadline()), "GitLab").body();
        String id = p.path("id").asString("");
        step.link(p.path("web_url").asString(null));
        step.log("Pipeline " + id + " started.");
        while (true) {
            ControlHttp.pause(step.deadline(), "GitLab pipeline " + id);
            String status = ControlHttp.expectOk(ControlHttp.get(api + "/pipelines/" + id, auth, step.deadline()), "GitLab").body().path("status").asString("");
            if (ENDED.contains(status)) {
                step.log("Pipeline " + id + " ended: " + status + ".");
                if (!"success".equals(status)) {
                    throw new Failed("GitLab pipeline " + id + " ended " + status + ": open it to see why.");
                }
                return;
            }
        }
    }
}
