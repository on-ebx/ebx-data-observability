package com.on.ebx.observability.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The control plane (obs.control.*): actions an administrator defines once (start, stop or restart an EBX, run a
 * CI/CD pipeline) and that the Operator role runs from the Control tab. On by default; enabled=false hides the tab and
 * refuses every control call.
 */
public class ControlOptions {

    /** What an action does. */
    public static final List<String> KINDS = List.of("start", "stop", "restart", "pipeline");
    /** How an action runs. */
    public static final List<String> TYPES = List.of("command", "ssh", "windows-service", "kubernetes",
            "azure-devops", "jenkins", "gitlab", "github");
    /** How the Operator confirms: no question, a confirmation click, or typing the environment's name. */
    public static final List<String> CONFIRMS = List.of("click", "type-name");

    /** the control plane is on (Control tab, operator actions); false hides and refuses it */
    private boolean enabled = true;
    /** the longest an action may run before it is stopped and reported as failed */
    private Duration timeout = Duration.ofMinutes(10);
    /** after a start or restart, how long to wait for EBX to answer again before reporting it as not up */
    private Duration healthWait = Duration.ofMinutes(10);
    private List<Action> actions = new ArrayList<>();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Duration getTimeout() { return timeout; }
    public void setTimeout(Duration timeout) { this.timeout = timeout; }
    public Duration getHealthWait() { return healthWait; }
    public void setHealthWait(Duration healthWait) { this.healthWait = healthWait; }
    public List<Action> getActions() { return actions; }
    public void setActions(List<Action> actions) { this.actions = actions; }

    /** The lines of one action in the properties file; empty values and defaults are left out. */
    static List<String> lines(int i, Action a) {
        String p = "obs.control.actions[" + i + "].";
        List<String> l = new ArrayList<>();
        Action d = new Action();
        put(l, p + "id", a.id, null);
        put(l, p + "label", a.label, null);
        put(l, p + "environment", a.environment, null);
        put(l, p + "kind", a.kind, null);
        put(l, p + "type", a.type, null);
        put(l, p + "confirm", a.confirm, null);
        put(l, p + "timeout", ConfigService.duration(a.timeout), null);
        put(l, p + "command", a.command, null);
        put(l, p + "working-dir", a.workingDir, null);
        put(l, p + "host", a.host, null);
        put(l, p + "port", String.valueOf(a.port), String.valueOf(d.port));
        put(l, p + "user", a.user, null);
        put(l, p + "key-file", a.keyFile, null);
        put(l, p + "known-hosts-file", a.knownHostsFile, null);
        put(l, p + "service", a.service, null);
        put(l, p + "url", a.url, null);
        put(l, p + "namespace", a.namespace, d.namespace);
        put(l, p + "deployment", a.deployment, null);
        put(l, p + "replicas", String.valueOf(a.replicas), String.valueOf(d.replicas));
        put(l, p + "project", a.project, null);
        put(l, p + "pipeline", a.pipeline, null);
        put(l, p + "ref", a.ref, d.ref);
        put(l, p + "token", a.token, null);
        a.parameters.forEach((k, v) -> put(l, p + "parameters." + k, v, null));
        return l;
    }

    private static void put(List<String> l, String key, String value, String defaultValue) {
        if (value != null && !value.isBlank() && !value.equals(defaultValue)) {
            l.add(PropertiesFileEditor.line(key, value.trim()));
        }
    }

    /** The action with this id, or null. */
    public Action action(String id) {
        return actions.stream().filter(a -> a.getId() != null && a.getId().equals(id)).findFirst().orElse(null);
    }

    /**
     * One action. Which fields are used depends on the type:
     * <ul>
     *   <li>command: command (program and arguments; quote an argument with spaces), working-dir</li>
     *   <li>ssh: host, port, user, key-file, known-hosts-file, command (run on the host)</li>
     *   <li>windows-service: service, host (another Windows machine; blank = this one)</li>
     *   <li>kubernetes: url (API server), namespace, deployment, replicas, token</li>
     *   <li>azure-devops: url (https://dev.azure.com/organization), project, pipeline (id), ref, token (PAT)</li>
     *   <li>jenkins: url, pipeline (job path, folder/job), user, token (API token)</li>
     *   <li>gitlab: url (https://gitlab.com), project (id or group/name), ref, token</li>
     *   <li>github: url (https://api.github.com), project (owner/repository), pipeline (workflow file), ref, token</li>
     * </ul>
     * parameters are sent to pipelines as their variables or inputs.
     */
    public static class Action {
        private String id;
        private String label;
        /** the id of the environment (obs.instances[n].id) this action works on */
        private String environment;
        private String kind = "restart";
        private String type = "command";
        /** click, type-name; blank = type-name for a production environment, click otherwise */
        private String confirm;
        /** this action's own time limit; blank = obs.control.timeout */
        private Duration timeout;
        private String command;
        private String workingDir;
        private String host;
        private int port = 22;
        private String user;
        private String keyFile;
        private String knownHostsFile;
        private String service;
        private String url;
        private String namespace = "default";
        private String deployment;
        private int replicas = 1;
        private String project;
        private String pipeline;
        private String ref = "main";
        /** a secret like any password: ENC(...), env:, file: or vault: */
        private String token;
        private Map<String, String> parameters = new LinkedHashMap<>();

        /** start, stop, restart or pipeline (lower case; unknown values as written, reported by the check). */
        public String effectiveKind() { return kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT); }
        public String effectiveType() { return type == null ? "" : type.trim().toLowerCase(Locale.ROOT); }
        /** Starting, stopping or restarting EBX: alerts are paused while it runs and its health is followed after. */
        public boolean changesEbx() { return !"pipeline".equals(effectiveKind()); }

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public String getEnvironment() { return environment; }
        public void setEnvironment(String environment) { this.environment = environment; }
        public String getKind() { return kind; }
        public void setKind(String kind) { this.kind = kind; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getConfirm() { return confirm; }
        public void setConfirm(String confirm) { this.confirm = confirm; }
        public Duration getTimeout() { return timeout; }
        public void setTimeout(Duration timeout) { this.timeout = timeout; }
        public String getCommand() { return command; }
        public void setCommand(String command) { this.command = command; }
        public String getWorkingDir() { return workingDir; }
        public void setWorkingDir(String workingDir) { this.workingDir = workingDir; }
        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getKeyFile() { return keyFile; }
        public void setKeyFile(String keyFile) { this.keyFile = keyFile; }
        public String getKnownHostsFile() { return knownHostsFile; }
        public void setKnownHostsFile(String knownHostsFile) { this.knownHostsFile = knownHostsFile; }
        public String getService() { return service; }
        public void setService(String service) { this.service = service; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getNamespace() { return namespace; }
        public void setNamespace(String namespace) { this.namespace = namespace; }
        public String getDeployment() { return deployment; }
        public void setDeployment(String deployment) { this.deployment = deployment; }
        public int getReplicas() { return replicas; }
        public void setReplicas(int replicas) { this.replicas = replicas; }
        public String getProject() { return project; }
        public void setProject(String project) { this.project = project; }
        public String getPipeline() { return pipeline; }
        public void setPipeline(String pipeline) { this.pipeline = pipeline; }
        public String getRef() { return ref; }
        public void setRef(String ref) { this.ref = ref; }
        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
        public Map<String, String> getParameters() { return parameters; }
        public void setParameters(Map<String, String> parameters) { this.parameters = parameters; }
    }
}
