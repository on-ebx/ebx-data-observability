package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * type=github: dispatches a workflow (workflow_dispatch) on ref with the parameters as inputs, finds the run it
 * started (GitHub does not return it), then follows it until it is completed.
 */
final class GitHubRunner implements Runner {

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        if (!a.getProject().trim().matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            throw new Failed("project must be the repository as owner/name.");
        }
        String repo = ControlHttp.base(a.getUrl(), "https://api.github.com") + "/repos/" + a.getProject().trim();
        String workflow = repo + "/actions/workflows/" + ControlHttp.enc(a.getPipeline());
        Map<String, String> auth = Map.of("Authorization", "Bearer " + step.secret(a.getToken()), "X-GitHub-Api-Version", "2022-11-28");
        String ref = a.getRef() == null || a.getRef().isBlank() ? "main" : a.getRef().trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ref", ref);
        body.put("inputs", a.getParameters());
        Instant since = Instant.now().minusSeconds(10);
        step.log("Dispatching GitHub workflow " + a.getPipeline() + " of " + a.getProject() + " on " + ref + ".");
        ControlHttp.expectOk(ControlHttp.postJson(workflow + "/dispatches", auth, body, step.deadline()), "GitHub");
        String run = null;
        while (run == null) {
            ControlHttp.pause(step.deadline(), "The dispatched GitHub workflow");
            JsonNode runs = ControlHttp.expectOk(ControlHttp.get(workflow + "/runs?event=workflow_dispatch&per_page=10&branch=" + ControlHttp.enc(ref),
                    auth, step.deadline()), "GitHub").body().path("workflow_runs");
            for (JsonNode r : runs) {
                if (!Instant.parse(r.path("created_at").asString("1970-01-01T00:00:00Z")).isBefore(since)) {
                    run = r.path("id").asString();
                    step.link(r.path("html_url").asString(null));
                    break;
                }
            }
        }
        step.log("Run " + run + " started.");
        while (true) {
            ControlHttp.pause(step.deadline(), "GitHub run " + run);
            JsonNode r = ControlHttp.expectOk(ControlHttp.get(repo + "/actions/runs/" + run, auth, step.deadline()), "GitHub").body();
            if ("completed".equals(r.path("status").asString(""))) {
                String conclusion = r.path("conclusion").asString("unknown");
                step.log("Run " + run + " completed: " + conclusion + ".");
                if (!"success".equals(conclusion)) {
                    throw new Failed("GitHub run " + run + " ended " + conclusion + ": open it to see why.");
                }
                return;
            }
        }
    }
}
