package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCipherTest {

    private final String key = SecretCipher.generateKey();

    @Test
    void roundTripWithSpecialCharacters() {
        String secret = "p@ss wörd=:#!\\\\€";
        String enc = SecretCipher.encrypt(secret, key);
        assertThat(enc).startsWith("ENC(v1:").endsWith(")");
        assertThat(SecretCipher.isEncrypted(enc)).isTrue();
        assertThat(SecretCipher.decrypt(enc, key)).isEqualTo(secret);
    }

    @Test
    void sameValueEncryptsDifferentlyEachTime() {
        assertThat(SecretCipher.encrypt("x", key)).isNotEqualTo(SecretCipher.encrypt("x", key));
    }

    @Test
    void wrongKeyOrChangedTextIsRefused() {
        String enc = SecretCipher.encrypt("secret", key);
        assertThatThrownBy(() -> SecretCipher.decrypt(enc, SecretCipher.generateKey())).isInstanceOf(IllegalArgumentException.class);
        char c = enc.charAt(20);
        String changed = enc.substring(0, 20) + (c == 'A' ? 'B' : 'A') + enc.substring(21);
        assertThatThrownBy(() -> SecretCipher.decrypt(changed, key)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shortOrMissingKeysAreRefused() {
        assertThatThrownBy(() -> SecretCipher.encrypt("x", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SecretCipher.encrypt("x", "short")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fingerprintIsStableAndDoesNotRevealTheKey() {
        assertThat(SecretCipher.fingerprint(key)).isEqualTo(SecretCipher.fingerprint(key)).hasSize(12).doesNotContain(key.substring(0, 6));
    }
}
