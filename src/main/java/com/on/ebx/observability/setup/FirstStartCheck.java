package com.on.ebx.observability.setup;

import com.on.ebx.observability.collect.LocalJvmLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * At the first start (no settings yet), looks once for an EBX running on this machine under the OS user of this
 * service, the way the guided setup does, and warns in the log (and so on the console of the start scripts) when there
 * is none: the setup would then find nothing to pick, and the reason is usually that EBX runs under another account.
 * The result is always one line starting with "First start: ", in the service log when it keeps that level, else on
 * the console (console.log): the start scripts wait for it and show it under the setup address.
 * Runs in the background, so the dashboard and the setup open at once; never stops the start.
 */
@Component
public class FirstStartCheck {

    private static final Logger LOG = LoggerFactory.getLogger(FirstStartCheck.class);

    private final SetupService setup;
    private final LocalJvmLocator locator;

    public FirstStartCheck(SetupService setup, LocalJvmLocator locator) {
        this.setup = setup;
        this.locator = locator;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void started() {
        if (!setup.needed()) {
            return;
        }
        Thread t = new Thread(this::check, "obs-first-start-check");
        t.setDaemon(true);
        t.start();
    }

    void check() {
        try {
            String me = System.getProperty("user.name", "?");
            String warning = warning(locator.list(), me, LocalJvmLocator.otherJavaUsers());
            if (warning != null) {
                warn(warning);
            } else if (LOG.isInfoEnabled()) {
                LOG.info("{}", found(me));
            } else {
                console(found(me));
            }
        } catch (Exception e) {
            warn("First start: could not look for EBX on this machine (" + e.getMessage() + "); add the environment by hand in the guided setup.");
        }
    }

    static String found(String me) {
        return "First start: EBX found on this machine under the OS user '" + me + "': the guided setup lists it.";
    }

    /** In the service log when it keeps warnings, else on the console (console.log of the start scripts). */
    private static void warn(String line) {
        if (LOG.isWarnEnabled()) {
            LOG.warn("{}", line);
        } else {
            console("WARNING " + line);
        }
    }

    private static void console(String line) {
        System.out.println(line);
        System.out.flush();
    }

    /** The warning for what was found (null when an EBX runs under this OS user and can be read). */
    static String warning(List<LocalJvmLocator.LocalJvm> found, String me, Set<String> others) {
        if (found.stream().anyMatch(j -> j.ebx() && j.error() == null)) {
            return null;
        }
        LocalJvmLocator.LocalJvm broken = found.stream().filter(j -> j.pid() == null && j.error() != null).findFirst().orElse(null);
        if (broken != null) {
            return "First start: the guided setup cannot look for EBX on this machine: " + broken.error()
                    + " Add the environment by hand in the setup (its address; JMX through a port).";
        }
        long refused = found.stream().filter(j -> j.pid() != null && j.error() != null).count();
        StringBuilder w = new StringBuilder("First start: no EBX found running on this machine under the OS user '").append(me)
                .append("' that runs EBX Observability, so the guided setup will have none to pick.");
        if (!others.isEmpty()) {
            w.append(" Java processes run under other accounts (").append(String.join(", ", others)).append("): EBX may be one of them.");
        }
        if (refused > 0) {
            w.append(' ').append(refused).append(" Java process(es) could not be read (another user or group, or attach switched off).");
        }
        return w.append(" To have it found: start EBX first, or run EBX Observability under the account (and group) that runs EBX,")
                .append(" then restart it. Otherwise add the environment by hand in the setup: its address, and JMX through a port.")
                .toString();
    }
}
