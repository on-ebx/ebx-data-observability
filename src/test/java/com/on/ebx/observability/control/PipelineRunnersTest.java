package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The CI/CD and Kubernetes runners against a fake server: the calls they make, how they follow a run, how it ends. */
class PipelineRunnersTest {

    /** One request the fake server got: method, raw path and query, the headers that matter, the body. */
    record Call(String method, String path, String auth, String contentType, String body) { }

    /** An answer of the fake server. */
    record Answer(int status, String body, String location) { }

    HttpServer server;
    String base;
    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Map<String, Function<Call, Answer>> routes = new ConcurrentHashMap<>();
    final List<String> log = new ArrayList<>();
    String link;

    @BeforeEach
    void start() throws Exception {
        ControlHttp.pollMs = 10;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String q = ex.getRequestURI().getRawQuery();
            Call c = new Call(ex.getRequestMethod(), ex.getRequestURI().getRawPath() + (q == null ? "" : "?" + q),
                    ex.getRequestHeaders().getFirst("Authorization") != null ? ex.getRequestHeaders().getFirst("Authorization")
                            : ex.getRequestHeaders().getFirst("PRIVATE-TOKEN"),
                    ex.getRequestHeaders().getFirst("Content-Type"), new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            calls.add(c);
            Function<Call, Answer> h = routes.get(c.method() + " " + ex.getRequestURI().getRawPath());
            Answer a = h == null ? new Answer(404, "{\"message\":\"no route\"}", null) : h.apply(c);
            if (a.location() != null) {
                ex.getResponseHeaders().add("Location", a.location());
            }
            byte[] b = a.body() == null ? new byte[0] : a.body().getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(a.status(), b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                ex.getResponseBody().write(b);
            }
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private Runner.Step step() {
        Instant deadline = Instant.now().plusSeconds(20);
        return new Runner.Step() {
            @Override public void log(String line) { log.add(line); }
            @Override public void link(String url) { link = url; }
            @Override public Instant deadline() { return deadline; }
            @Override public String secret(String reference) { return "s3cret-" + reference; }
        };
    }

    private static Function<Call, Answer> json(String body) {
        return c -> new Answer(200, body, null);
    }

    /** Answers "running" the first time, then the final body. */
    private static Function<Call, Answer> later(String running, String done) {
        AtomicInteger n = new AtomicInteger();
        return c -> new Answer(200, n.getAndIncrement() == 0 ? running : done, null);
    }

    private ControlOptions.Action action(String type) {
        ControlOptions.Action a = new ControlOptions.Action();
        a.setType(type);
        a.setKind("pipeline");
        a.setUrl(base);
        a.setToken("pat");
        return a;
    }

    @Test
    void azureDevOpsRunsThePipelineOnTheBranchAndFollowsItToTheEnd() throws Exception {
        routes.put("POST /org/Proj%20A/_apis/pipelines/12/runs", json("{\"id\":7,\"state\":\"inProgress\",\"_links\":{\"web\":{\"href\":\"https://dev.azure.com/run/7\"}}}"));
        routes.put("GET /org/Proj%20A/_apis/pipelines/12/runs/7", later("{\"state\":\"inProgress\"}", "{\"state\":\"completed\",\"result\":\"succeeded\"}"));
        ControlOptions.Action a = action("azure-devops");
        a.setUrl(base + "/org");
        a.setProject("Proj A");
        a.setPipeline("12");
        a.setRef("release");
        a.getParameters().put("target", "prod");
        new AzureDevOpsRunner().run(a, step());
        Call start = calls.get(0);
        assertThat(start.path()).endsWith("?api-version=7.1");
        assertThat(start.auth()).isEqualTo("Basic " + Base64.getEncoder().encodeToString(":s3cret-pat".getBytes(StandardCharsets.UTF_8)));
        assertThat(start.body()).contains("\"refName\":\"refs/heads/release\"").contains("\"templateParameters\":{\"target\":\"prod\"}");
        assertThat(link).isEqualTo("https://dev.azure.com/run/7");
        assertThat(String.join("\n", log)).contains("completed: succeeded").doesNotContain("s3cret");
    }

    @Test
    void aFailedRunOrARefusedTokenIsAFailureThatSaysWhatToCheck() {
        routes.put("POST /org/p/_apis/pipelines/1/runs", c -> new Answer(401, "{\"message\":\"TF400813: not authorized\"}", null));
        ControlOptions.Action a = action("azure-devops");
        a.setUrl(base + "/org");
        a.setProject("p");
        a.setPipeline("1");
        assertThatThrownBy(() -> new AzureDevOpsRunner().run(a, step())).isInstanceOf(Runner.Failed.class)
                .hasMessageContaining("HTTP 401").hasMessageContaining("token was refused").hasMessageContaining("TF400813");
        routes.put("POST /api/v4/projects/company%2Febx/pipeline", json("{\"id\":9,\"web_url\":\"https://gitlab/p/9\"}"));
        routes.put("GET /api/v4/projects/company%2Febx/pipelines/9", json("{\"status\":\"failed\"}"));
        ControlOptions.Action g = action("gitlab");
        g.setProject("company/ebx");
        assertThatThrownBy(() -> new GitLabRunner().run(g, step())).isInstanceOf(Runner.Failed.class).hasMessageContaining("ended failed");
        assertThat(calls.get(calls.size() - 1).auth()).isEqualTo("s3cret-pat");
    }

    @Test
    void jenkinsWaitsForTheQueuedBuildThenItsResult() throws Exception {
        routes.put("POST /job/ebx/job/deploy/buildWithParameters", c -> new Answer(201, null, base + "/queue/item/5/"));
        routes.put("GET /queue/item/5/api/json", later("{\"why\":\"waiting\"}", "{\"executable\":{\"number\":3,\"url\":\"" + base + "/job/ebx/job/deploy/3/\"}}"));
        routes.put("GET /job/ebx/job/deploy/3/api/json", later("{\"building\":true}", "{\"building\":false,\"result\":\"SUCCESS\"}"));
        ControlOptions.Action a = action("jenkins");
        a.setPipeline("ebx/deploy");
        a.setUser("ci");
        a.getParameters().put("ENV", "prod");
        new JenkinsRunner().run(a, step());
        assertThat(calls.get(0).path()).isEqualTo("/job/ebx/job/deploy/buildWithParameters?ENV=prod");
        assertThat(link).isEqualTo(base + "/job/ebx/job/deploy/3/");
    }

    @Test
    void gitHubFindsTheRunItDispatched() throws Exception {
        routes.put("POST /repos/company/ebx/actions/workflows/deploy.yml/dispatches", c -> new Answer(204, null, null));
        routes.put("GET /repos/company/ebx/actions/workflows/deploy.yml/runs", json("{\"workflow_runs\":[{\"id\":11,\"created_at\":\"" + Instant.now().plusSeconds(1)
                + "\",\"html_url\":\"https://github.com/run/11\"},{\"id\":10,\"created_at\":\"2020-01-01T00:00:00Z\"}]}"));
        routes.put("GET /repos/company/ebx/actions/runs/11", later("{\"status\":\"in_progress\"}", "{\"status\":\"completed\",\"conclusion\":\"success\"}"));
        ControlOptions.Action a = action("github");
        a.setProject("company/ebx");
        a.setPipeline("deploy.yml");
        new GitHubRunner().run(a, step());
        assertThat(link).isEqualTo("https://github.com/run/11");
        assertThat(calls.get(0).auth()).isEqualTo("Bearer s3cret-pat");
        assertThat(calls.get(0).body()).contains("\"ref\":\"main\"");
    }

    @Test
    void kubernetesRestartsWithAnAnnotationAndStopsByScalingToZero() throws Exception {
        routes.put("PATCH /apis/apps/v1/namespaces/ebx/deployments/ebx-server", json("{}"));
        routes.put("PATCH /apis/apps/v1/namespaces/ebx/deployments/ebx-server/scale", json("{}"));
        ControlOptions.Action a = action("kubernetes");
        a.setNamespace("ebx");
        a.setDeployment("ebx-server");
        a.setKind("restart");
        new KubernetesRunner().run(a, step());
        a.setKind("stop");
        new KubernetesRunner().run(a, step());
        assertThat(calls.get(0).contentType()).isEqualTo("application/strategic-merge-patch+json");
        assertThat(calls.get(0).body()).contains("kubectl.kubernetes.io/restartedAt");
        assertThat(calls.get(1).body()).isEqualTo("{\"spec\":{\"replicas\":0}}");
        assertThat(calls.get(1).auth()).isEqualTo("Bearer s3cret-pat");
    }
}
