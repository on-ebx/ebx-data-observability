package com.on.ebx.observability.config;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks of the user list (obs.security.users[n]) for the amber banner: a user nobody can sign in as, a name used
 * twice or taken by a built-in account, or a role that is not one of the three. A file edited by hand is where these
 * come from: the Users screen refuses them.
 */
final class UserChecks {

    private UserChecks() {
    }

    static void check(ObsConfig c, List<ConfigValidator.Warning> w) {
        ObsConfig.Security sec = c.getSecurity();
        String admin = sec.getAdmin().getUser() == null ? "admin" : sec.getAdmin().getUser();
        String viewer = sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser();
        Set<String> seen = new HashSet<>();
        List<UserAccount> users = sec.getUsers();
        for (int i = 0; i < users.size(); i++) {
            UserAccount u = users.get(i);
            String p = "obs.security.users[" + i + "]";
            if (u.getName() == null || u.getName().isBlank()) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.ERROR, p + ".name", "A user has no name: give it one or remove it."));
                continue;
            }
            String key = u.getName().toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.ERROR, p + ".name",
                        "The user name '" + u.getName() + "' is used twice: only the first one can sign in. Rename or remove the other."));
            }
            if (key.equalsIgnoreCase(admin) || key.equalsIgnoreCase(viewer)) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.ERROR, p + ".name",
                        "The user '" + u.getName() + "' has the name of a built-in account, which signs in instead: rename it."));
            }
            if (UserAccount.Role.of(u.getRole()) == null) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.WARNING, p + ".role",
                        "The role of '" + u.getName() + "' is '" + u.getRole() + "': it is admin, operator or viewer. It counts as viewer."));
            }
            if (u.getPasswordHash() == null || u.getPasswordHash().isBlank()) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.WARNING, p + ".password-hash",
                        "'" + u.getName() + "' has no password and cannot sign in: Reset password on Configuration → Users gives one."));
            } else if (!u.getPasswordHash().startsWith("{")) {
                w.add(new ConfigValidator.Warning(ConfigValidator.Level.ERROR, p + ".password-hash",
                        "The password of '" + u.getName() + "' is not a hash ({bcrypt}...): remove it from the file and use Reset password "
                                + "on Configuration → Users."));
            }
        }
    }
}
