package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The admin and viewer accounts, read from the settings at every sign-in, so a password set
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
            }
            return User.withUsername(adminUser).password(encode(pwd)).roles("ADMIN", "VIEWER").build();
        }
        String viewerUser = sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser();
        String viewerPwd = secrets.resolve(sec.getViewer().getPassword());
        if (viewerUser.equals(name) && viewerPwd != null && !viewerPwd.isBlank()) {
            return User.withUsername(viewerUser).password(encode(viewerPwd)).roles("VIEWER").build();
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
                        LOG.warn("No obs.security.admin.password configured. One-time admin password for user '{}': {}", user, oneTime);
                    }
                }
            }
        }
        return oneTime;
    }
}
