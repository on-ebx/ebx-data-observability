package com.on.ebx.observability.config;

import java.util.List;

/** Which settings of the properties file hold a secret (stored plain, ENC(...) or as a reference). */
public final class SecretKeys {

    private static final List<String> SUFFIXES = List.of("password", "api-key", "token", "routing-key", "-key", "-secret", "webhook-url");

    private SecretKeys() {
    }

    /** A secret setting: not the master key itself (always a reference), not an address. */
    public static boolean isSecret(String key) {
        if (key == null || key.startsWith("obs.secrets.")) {
            return false;
        }
        return SUFFIXES.stream().anyMatch(key::endsWith) || key.startsWith("obs.ai.llm.headers.");
    }
}
