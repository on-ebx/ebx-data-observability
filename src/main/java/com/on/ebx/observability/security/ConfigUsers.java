package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecureFiles;
import com.on.ebx.observability.config.UserAccount;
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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The admin and viewer accounts, and the users of Configuration → Users ({@link UserDirectory}), read from the settings at every sign-in, so a password set
 * by the first-run setup or changed in the file works at once, without a restart.
 */
public class ConfigUsers implements UserDetailsService {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigUsers.class);

    private final ConfigService config;
    private final SecretResolver secrets;
    private final PasswordEncoder encoder;
    private final Map<String, String> encoded = new ConcurrentHashMap<>();
    private volatile String oneTime;

    public ConfigUsers(ConfigService config, SecretResolver secrets, PasswordEncoder encoder) {
        this.config = config;
        this.secrets = secrets;
        this.encoder = encoder;
        String admin = config.get().getSecurity().getAdmin().getPassword();
        if (Files.exists(config.file()) && (admin == null || admin.isBlank())) {
            oneTimePassword(config.get().getSecurity().getAdmin().getUser() == null ? "admin" : config.get().getSecurity().getAdmin().getUser());
        }
    }

    @Override
    public UserDetails loadUserByUsername(String name) {
        ObsConfig.Security sec = config.get().getSecurity();
        String adminUser = sec.getAdmin().getUser() == null ? "admin" : sec.getAdmin().getUser();
        if (adminUser.equals(name)) {
            String pwd = secrets.resolve(sec.getAdmin().getPassword());
            if (pwd == null || pwd.isBlank()) {
                pwd = oneTimePassword(adminUser);
            } else if (oneTime != null) {
                forgetOneTimePassword();
            }
            return User.withUsername(adminUser).password(encode(pwd)).roles(Roles.ADMIN, Roles.OPERATOR, Roles.VIEWER).build();
        }
        String viewerUser = sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser();
        String viewerPwd = secrets.resolve(sec.getViewer().getPassword());
        if (viewerUser.equals(name) && viewerPwd != null && !viewerPwd.isBlank()) {
            return User.withUsername(viewerUser).password(encode(viewerPwd)).roles("VIEWER").build();
        }
        for (UserAccount u : sec.getUsers()) {
            if (u.getName() != null && u.getName().equalsIgnoreCase(name) && u.getPasswordHash() != null) {
                // the hash as written ({bcrypt}...): the delegating encoder checks it; a switched-off user is refused
                return User.withUsername(u.getName()).password(u.getPasswordHash()).disabled(!u.isEnabled())
                        .roles(Roles.of(u.roleOrViewer()).toArray(String[]::new)).build();
            }
        }
        throw new UsernameNotFoundException("Unknown user");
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
