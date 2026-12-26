package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * type=azure-devops (the default CI/CD service): runs a pipeline with the Pipelines REST API (Runs - Run Pipeline,
 * api-version 7.1) on the branch of ref, with the parameters as template parameters, then follows the run until it
 * is completed. The token is a personal access token with "Build: Read &amp; execute".
 */
final class AzureDevOpsRunner implements Runner {

    private static final String VERSION = "api-version=7.1";

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        String base = ControlHttp.base(a.getUrl(), "https://dev.azure.com") + "/" + ControlHttp.enc(a.getProject())
                + "/_apis/pipelines/" + ControlHttp.enc(a.getPipeline());
        Map<String, String> auth = Map.of("Authorization", ControlHttp.basic("", step.secret(a.getToken())));
        String ref = a.getRef() == null || a.getRef().isBlank() ? "main" : a.getRef().trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resources", Map.of("repositories", Map.of("self", Map.of("refName", ref.startsWith("refs/") ? ref : "refs/heads/" + ref))));
        if (!a.getParameters().isEmpty()) {
            body.put("templateParameters", a.getParameters());
        }
        step.log("Starting Azure DevOps pipeline " + a.getPipeline() + " of " + a.getProject() + " on " + ref + ".");
        JsonNode run = ControlHttp.expectOk(ControlHttp.postJson(base + "/runs?" + VERSION, auth, body, step.deadline()), "Azure DevOps").body();
        String id = run.path("id").asString("");
        step.link(run.path("_links").path("web").path("href").asString(null));
        step.log("Run " + id + " started.");
        while (true) {
            ControlHttp.pause(step.deadline(), "Azure DevOps run " + id);
            JsonNode now = ControlHttp.expectOk(ControlHttp.get(base + "/runs/" + id + "?" + VERSION, auth, step.deadline()), "Azure DevOps").body();
            if ("completed".equalsIgnoreCase(now.path("state").asString(""))) {
                String result = now.path("result").asString("unknown");
                step.log("Run " + id + " completed: " + result + ".");
                if (!"succeeded".equalsIgnoreCase(result)) {
                    throw new Failed("Azure DevOps run " + id + " ended " + result + ": open it to see why.");
                }
                return;
            }
        }
    }
}
