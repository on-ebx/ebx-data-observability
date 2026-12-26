package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * type=jenkins: builds a job (folder/job) with an API token (no crumb is needed with one), with the parameters when
 * there are any, waits for the queued build to start, then follows it until it ends.
 */
final class JenkinsRunner implements Runner {

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        String base = ControlHttp.base(a.getUrl(), null);
        Map<String, String> auth = Map.of("Authorization", ControlHttp.basic(a.getUser(), step.secret(a.getToken())));
        String job = base + jobPath(a.getPipeline());
        String url = job + (a.getParameters().isEmpty() ? "/build" : "/buildWithParameters?" + query(a.getParameters()));
        step.log("Starting Jenkins job " + a.getPipeline() + ".");
        ControlHttp.Reply queued = ControlHttp.expectOk(ControlHttp.send("POST", url, auth, null, null, step.deadline()), "Jenkins");
        String item = queued.headers().firstValue("Location").orElseThrow(() -> new Failed("Jenkins did not say where the build was queued."));
        item = URI.create(base + "/").resolve(item).toString();
        String build = null;
        while (build == null) {
            ControlHttp.pause(step.deadline(), "The queued Jenkins build");
            JsonNode q = ControlHttp.expectOk(ControlHttp.get(slash(item) + "api/json", auth, step.deadline()), "Jenkins").body();
            if (q.path("cancelled").asBoolean(false)) {
                throw new Failed("The Jenkins build was cancelled while queued.");
            }
            build = q.path("executable").path("url").asString(null);
        }
        step.link(build);
        step.log("Build started: " + build);
        while (true) {
            ControlHttp.pause(step.deadline(), "Jenkins build");
            JsonNode b = ControlHttp.expectOk(ControlHttp.get(slash(build) + "api/json", auth, step.deadline()), "Jenkins").body();
            if (!b.path("building").asBoolean(true)) {
                String result = b.path("result").asString("unknown");
                step.log("Build ended: " + result + ".");
                if (!"SUCCESS".equalsIgnoreCase(result)) {
                    throw new Failed("The Jenkins build ended " + result + ": open it to see why.");
                }
                return;
            }
        }
    }

    /** folder/job becomes /job/folder/job/job. */
    static String jobPath(String pipeline) {
        StringBuilder out = new StringBuilder();
        for (String part : pipeline.trim().split("/")) {
            if (!part.isBlank()) {
                out.append("/job/").append(ControlHttp.enc(part));
            }
        }
        return out.toString();
    }

    private static String query(Map<String, String> params) {
        List<String> parts = new ArrayList<>();
        params.forEach((k, v) -> parts.add(ControlHttp.enc(k) + "=" + ControlHttp.enc(v == null ? "" : v)));
        return String.join("&", parts);
    }

    private static String slash(String u) {
        return u.endsWith("/") ? u : u + "/";
    }
}
