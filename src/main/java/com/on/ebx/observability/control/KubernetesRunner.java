package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;

import java.time.Instant;
import java.util.Map;

/**
 * type=kubernetes: the deployment of EBX through the Kubernetes API with a service account token. Restart is a
 * rolling restart (as kubectl rollout restart: a new annotation on the pod template); stop scales it to 0 pods;
 * start scales it to replicas. Whether EBX answers again is then followed by the health wait of the control plane.
 */
final class KubernetesRunner implements Runner {

    @Override
    public void run(ControlOptions.Action a, Step step) throws Exception {
        String deployment = ControlHttp.base(a.getUrl(), null) + "/apis/apps/v1/namespaces/"
                + ControlHttp.enc(a.getNamespace() == null || a.getNamespace().isBlank() ? "default" : a.getNamespace())
                + "/deployments/" + ControlHttp.enc(a.getDeployment());
        Map<String, String> auth = Map.of("Authorization", "Bearer " + step.secret(a.getToken()));
        switch (a.effectiveKind()) {
            case "restart" -> {
                step.log("Rolling restart of deployment " + a.getDeployment() + ".");
                String patch = "{\"spec\":{\"template\":{\"metadata\":{\"annotations\":{\"kubectl.kubernetes.io/restartedAt\":\"" + Instant.now() + "\"}}}}}";
                ControlHttp.expectOk(ControlHttp.send("PATCH", deployment, auth, patch, "application/strategic-merge-patch+json", step.deadline()), "Kubernetes");
            }
            case "stop", "start" -> {
                int replicas = "stop".equals(a.effectiveKind()) ? 0 : Math.max(1, a.getReplicas());
                step.log("Scaling deployment " + a.getDeployment() + " to " + replicas + (replicas == 1 ? " pod." : " pods."));
                String patch = "{\"spec\":{\"replicas\":" + replicas + "}}";
                ControlHttp.expectOk(ControlHttp.send("PATCH", deployment + "/scale", auth, patch, "application/merge-patch+json", step.deadline()), "Kubernetes");
            }
            default -> throw new Failed("A kubernetes action starts, stops or restarts EBX.");
        }
        step.log("Kubernetes accepted the change.");
    }
}
