package com.on.ebx.observability.control;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * The Control tab's control plane (operators only, SecurityConfig): the actions, starting one, and following the runs.
 * The EBX logs of the same tab are LogsController.
 */
@RestController
@RequestMapping("/api/v1/control")
public class ControlController {

    /** Why the operator runs it (kept in the audit trail), and the confirmation (the environment's name when asked). */
    public record Start(String reason, String confirm) { }

    private final ControlService control;

    public ControlController(ControlService control) {
        this.control = control;
    }

    /** The actions and the last runs, in one request. */
    @GetMapping
    public Map<String, Object> overview() {
        return Map.of("actions", control.actions(), "runs", control.runs());
    }

    @GetMapping("/actions")
    public List<ControlService.ActionView> actions() {
        return control.actions();
    }

    @PostMapping("/actions/{id}/run")
    public ControlRun.View start(@PathVariable String id, @RequestBody Start body, Authentication who) {
        return control.start(id, who.getName(), body == null ? null : body.reason(), body == null ? null : body.confirm());
    }

    @GetMapping("/runs")
    public List<ControlRun.View> runs() {
        return control.runs();
    }

    /** The terminal of a run: the lines after the first {@code since} (0 = all kept), and its state. */
    @GetMapping("/runs/{id}/output")
    public ControlRun.Output output(@PathVariable String id, @RequestParam(defaultValue = "0") long since) {
        return control.output(id, since);
    }

    @GetMapping("/runs/{id}")
    public ControlRun.View run(@PathVariable String id) {
        return control.run(id);
    }
}
