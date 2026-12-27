package com.on.ebx.observability.access;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Who may download log files: the EBX logs (Control tab and Diagnostics) and this service's own logs. A feature of its
 * own in Users and permissions ({@link Area#LOG_DOWNLOAD}), on for administrators only by default, because log files
 * can hold names, addresses and data.
 */
@Component
public class LogDownloads {

    private final Permissions permissions;

    public LogDownloads(Permissions permissions) {
        this.permissions = permissions;
    }

    /** Whether this person may download logs. */
    public boolean allowed(Authentication who) {
        return who != null && permissions.level(Role.of(who), Area.LOG_DOWNLOAD).canChange();
    }

    /** Refuses (403) a person who may not download logs, with what to do. */
    public void check(Authentication who) {
        if (!allowed(who)) {
            throw new SecurityException("Downloading logs is not allowed for your role. An administrator can allow it in "
                    + "Configuration > Users and permissions.");
        }
    }
}
