package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ConfigService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * The Control tab (operators only, SecurityConfig): the actions, starting one, and following the runs. Everything
 * answers 404 while the control plane is switched off.
 */
@RestController
@RequestMapping("/api/v1/control")
public class ControlController {

    /** Why the operator runs it (kept in the audit trail), and the confirmation (the environment's name when asked). */
    public record Start(String reason, String confirm) { }

    private final ControlService control;
    private final LogTail logs;
    private final ConfigService config;

    public ControlController(ControlService control, LogTail logs, ConfigService config) {
        this.control = control;
        this.logs = logs;
        this.config = config;
    }

    /**
     * The last lines (1000 at most) of an environment's application-server console log and EBX kernel.log, in one
     * request for the two panes of the Control tab. With knownServer / knownKernel (the {@code known} of the last
     * answer), only what changed is read and sent: nothing, the new lines, or the whole tail after a rotation.
     */
    @GetMapping("/logs/{environment}")
    public Map<String, LogTail.Tail> logs(@PathVariable String environment, @RequestParam(defaultValue = "1000") int lines,
                                          @RequestParam(required = false) String knownServer,
                                          @RequestParam(required = false) String knownKernel) throws IOException {
        if (!config.get().getControl().isEnabled()) {
            throw new NoSuchElementException("The control plane is switched off (obs.control.enabled=false).");
        }
        return Map.of("server", logs.tail(environment, LogTail.Which.SERVER, lines, knownServer),
                "kernel", logs.tail(environment, LogTail.Which.KERNEL, lines, knownKernel));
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
