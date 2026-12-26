package com.on.ebx.observability.security;

import com.on.ebx.observability.access.LocalUser;
import com.on.ebx.observability.access.PasswordRules;
import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.access.UserStore;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecureFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who may sign in with a password: the built-in admin, viewer and operator accounts, read from the settings at every
 * sign-in (so a password set by the first-run setup or changed in the file works at once, without a restart), then the
 * named users of {@link UserStore}. The viewer and operator accounts are off while they have no password.
 */
public class ConfigUsers implements UserDetailsService {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigUsers.class);

    private final ConfigService config;
    private final SecretResolver secrets;
    private final PasswordEncoder encoder;
    private final UserStore named;
    private final Map<String, String> encoded = new ConcurrentHashMap<>();
    private volatile String oneTime;

    public ConfigUsers(ConfigService config, SecretResolver secrets, PasswordEncoder encoder, UserStore named) {
        this.config = config;
        this.secrets = secrets;
        this.encoder = encoder;
        this.named = named;
        String admin = config.get().getSecurity().getAdmin().getPassword();
        if (Files.exists(config.file()) && (admin == null || admin.isBlank())) {
            oneTimePassword(config.get().getSecurity().getAdmin().getUser() == null ? "admin" : config.get().getSecurity().getAdmin().getUser());
        }
    }

    @Override
    public UserDetails loadUserByUsername(String name) {
        ObsConfig.Security sec = config.get().getSecurity();
        String adminUser = userName(sec.getAdmin(), "admin");
        if (adminUser.equals(name)) {
            String pwd = secrets.resolve(sec.getAdmin().getPassword());
            if (pwd == null || pwd.isBlank()) {
                pwd = oneTimePassword(adminUser);
            } else if (oneTime != null) {
                forgetOneTimePassword();
            }
            return account(adminUser, pwd, Role.ADMIN);
        }
        UserDetails builtIn = optional(sec.getViewer(), "viewer", name, Role.VIEWER);
        if (builtIn == null) {
            builtIn = optional(sec.getOperator(), "operator", name, Role.OPERATOR);
        }
        if (builtIn != null) {
            return builtIn;
        }
        LocalUser u = named.forSignIn(name).orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
        // with password rules "single sign-on", named users sign in with their company account only
        boolean ssoOnly = PasswordRules.SSO.equals(named.policy());
        return User.withUsername(u.name()).password(u.passwordHash()).authorities(Role.authorities(u.roles())).disabled(!u.enabled() || ssoOnly).build();
    }

    /** A built-in account that is on only when it has a password (viewer, operator), or null when it is not this one. */
    private UserDetails optional(ObsConfig.Account a, String defaultName, String name, Role role) {
        String user = userName(a, defaultName);
        String pwd = secrets.resolve(a.getPassword());
        return user.equals(name) && pwd != null && !pwd.isBlank() ? account(user, pwd, role) : null;
    }

    private UserDetails account(String user, String pwd, Role role) {
        return User.withUsername(user).password(encode(pwd)).authorities(Role.authorities(List.of(role))).build();
    }

    private static String userName(ObsConfig.Account a, String defaultName) {
        return a.getUser() == null || a.getUser().isBlank() ? defaultName : a.getUser();
    }

    /** Hashing is slow on purpose; each password is hashed once per run. */
    private String encode(String raw) {
        if (encoded.size() > 50) {
            encoded.clear();
        }
        return encoded.computeIfAbsent(raw, encoder::encode);
    }

    private String oneTimePassword(String user) {
        if (oneTime == null) {
            synchronized (this) {
                if (oneTime == null) {
                    byte[] b = new byte[12];
                    new SecureRandom().nextBytes(b);
                    oneTime = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
                    if (Files.exists(config.file())) {
                        tellOneTimePassword(user, oneTime);
                    }
                }
            }
        }
        return oneTime;
    }

    /**
     * Where the one-time password is: a file only this account can read (obs.home/secrets/initial-admin-password.txt),
     * never the log, which is kept for days and can be downloaded. Only when that file cannot be written is the password
     * printed in the log, as the last way in.
     */
    private void tellOneTimePassword(String user, String pwd) {
        Path f = oneTimeFile();
        try {
            Files.deleteIfExists(f);
            SecureFiles.createOwnerOnly(f, "user=" + user + System.lineSeparator() + "password=" + pwd + System.lineSeparator());
            LOG.warn("No obs.security.admin.password configured. A one-time admin password for user '{}' is in {} (readable by this account "
                    + "only); set a password in Configuration, and the file is deleted.", user, f);
        } catch (Exception e) {
            LOG.warn("No obs.security.admin.password configured, and {} cannot be written ({}). One-time admin password for user '{}': {}",
                    f, e.getMessage(), user, pwd);
        }
    }

    /** A real admin password is set: the one-time password and its file go. */
    private synchronized void forgetOneTimePassword() {
        oneTime = null;
        try {
            Files.deleteIfExists(oneTimeFile());
        } catch (Exception e) {
            LOG.warn("Cannot delete {}: {}", oneTimeFile(), e.getMessage());
        }
    }

    Path oneTimeFile() {
        return config.get().secretsDir().resolve("initial-admin-password.txt");
    }
}
