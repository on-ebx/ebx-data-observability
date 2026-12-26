package com.on.ebx.observability.config;

import com.on.ebx.observability.config.ConfigValidator.Level;
import com.on.ebx.observability.config.ConfigValidator.Warning;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The checks of the control plane's actions (obs.control.*): each action has an id, a known kind and type, an
 * environment that exists, and what its type needs to run. An action that cannot run is an ERROR (it is refused when
 * started, with the same sentence); nothing is said for a control plane without actions.
 */
public final class ControlChecks {

    private ControlChecks() {
    }

    static void validate(ObsConfig c, List<Warning> w) {
        ControlOptions control = c.getControl();
        if (!control.isEnabled()) {
            return;
        }
        Set<String> envs = new HashSet<>();
        c.getInstances().forEach(i -> envs.add(i.getId()));
        Set<String> ids = new HashSet<>();
        List<ControlOptions.Action> actions = control.getActions();
        for (int i = 0; i < actions.size(); i++) {
            String p = "obs.control.actions[" + i + "]";
            ControlOptions.Action a = actions.get(i);
            if (a.getId() == null || !a.getId().matches("[A-Za-z0-9._-]{1,64}")) {
                w.add(new Warning(Level.ERROR, p + ".id", "Give this action an id: 1 to 64 letters, digits, . _ or -."));
            } else if (!ids.add(a.getId())) {
                w.add(new Warning(Level.ERROR, p + ".id", "Two actions are called " + a.getId() + ": give each its own id."));
            }
            for (String problem : problems(a, envs)) {
                w.add(new Warning(Level.ERROR, p, problem));
            }
        }
    }

    /** What keeps an action from running, as sentences people can act on; empty when it can run. */
    public static List<String> problems(ControlOptions.Action a, Set<String> environments) {
        List<String> out = new ArrayList<>();
        if (!ControlOptions.KINDS.contains(a.effectiveKind())) {
            out.add("Unknown kind '" + a.getKind() + "': use start, stop, restart or pipeline.");
        }
        if (!ControlOptions.TYPES.contains(a.effectiveType())) {
            out.add("Unknown type '" + a.getType() + "': use " + String.join(", ", ControlOptions.TYPES) + ".");
        }
        if (a.getEnvironment() == null || !environments.contains(a.getEnvironment())) {
            out.add("Environment '" + a.getEnvironment() + "' is not one of the monitored environments.");
        }
        if (a.getConfirm() != null && !a.getConfirm().isBlank() && !ControlOptions.CONFIRMS.contains(a.getConfirm().trim())) {
            out.add("Unknown confirm '" + a.getConfirm() + "': use click or type-name.");
        }
        // a command or ssh action may do anything (a company deployment script too); the others do one thing
        String type = a.effectiveType();
        boolean pipelineType = type.equals("azure-devops") || type.equals("jenkins") || type.equals("gitlab") || type.equals("github");
        boolean ebxType = type.equals("windows-service") || type.equals("kubernetes");
        if (pipelineType && !"pipeline".equals(a.effectiveKind())) {
            out.add("A " + type + " action runs a pipeline: set kind=pipeline.");
        } else if (ebxType && "pipeline".equals(a.effectiveKind())) {
            out.add("A " + type + " action starts, stops or restarts EBX: set kind to start, stop or restart.");
        }
        needs(out, a, a.effectiveType());
        return out;
    }

    /** The settings each type needs. */
    private static void needs(List<String> out, ControlOptions.Action a, String type) {
        switch (type) {
            case "command" -> need(out, a.getCommand(), "command", "the program to run and its arguments");
            case "ssh" -> {
                need(out, a.getHost(), "host", "the machine to connect to");
                need(out, a.getUser(), "user", "the account on that machine");
                need(out, a.getCommand(), "command", "the command to run there");
            }
            case "windows-service" -> need(out, a.getService(), "service", "the Windows service name of the EBX application server");
            case "kubernetes" -> {
                need(out, a.getUrl(), "url", "the Kubernetes API address (https://...)");
                need(out, a.getDeployment(), "deployment", "the deployment of EBX");
                need(out, a.getToken(), "token", "a service account token allowed to patch and scale that deployment");
            }
            case "azure-devops" -> {
                need(out, a.getUrl(), "url", "the organization address (https://dev.azure.com/organization)");
                need(out, a.getProject(), "project", "the Azure DevOps project");
                need(out, a.getPipeline(), "pipeline", "the pipeline id");
                need(out, a.getToken(), "token", "a personal access token allowed to run pipelines (Build: Read & execute)");
            }
            case "jenkins" -> {
                need(out, a.getUrl(), "url", "the Jenkins address");
                need(out, a.getPipeline(), "pipeline", "the job (folder/job)");
                need(out, a.getUser(), "user", "the Jenkins user of the API token");
                need(out, a.getToken(), "token", "that user's API token");
            }
            case "gitlab", "github" -> {
                need(out, a.getProject(), "project", "gitlab".equals(type) ? "the project id or path" : "the repository (owner/name)");
                need(out, a.getToken(), "token", "a token allowed to run pipelines or workflows");
                if ("github".equals(type)) {
                    need(out, a.getPipeline(), "pipeline", "the workflow file (deploy.yml)");
                }
            }
            default -> { }
        }
        if (a.getUrl() != null && !a.getUrl().isBlank() && !a.getUrl().trim().matches("(?i)https://\\S+|http://(localhost|127\\.0\\.0\\.1)([:/]\\S*)?")) {
            out.add("url must start with https:// (http:// only on this machine): the token would travel in clear text.");
        }
    }

    private static void need(List<String> out, String value, String key, String what) {
        if (value == null || value.isBlank()) {
            out.add("Set " + key + ": " + what + ".");
        }
    }
}
