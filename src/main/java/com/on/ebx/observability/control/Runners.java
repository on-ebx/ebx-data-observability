package com.on.ebx.observability.control;

import java.util.Map;

/** The runner of each action type. */
final class Runners {

    private Runners() {
    }

    static Map<String, Runner> all() {
        return Map.of("command", new CommandRunner(), "ssh", new SshRunner(), "windows-service", new WindowsServiceRunner(),
                "kubernetes", new KubernetesRunner(), "azure-devops", new AzureDevOpsRunner(), "jenkins", new JenkinsRunner(),
                "gitlab", new GitLabRunner(), "github", new GitHubRunner());
    }
}
