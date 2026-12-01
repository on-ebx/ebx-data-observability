package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Secret files are this account's only from the moment they exist, and are never replaced. */
class SecureFilesTest {

    @TempDir
    Path dir;

    @Test
    void aSecretFileIsOwnerOnlyAndNeverReplaced() throws Exception {
        Path key = dir.resolve("secrets").resolve("master.key");
        SecureFiles.createOwnerOnly(key, "k1\n");
        assertThat(Files.readString(key, StandardCharsets.UTF_8)).isEqualTo("k1\n");
        if (SecureFiles.posix(key)) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(key))).isEqualTo("rw-------");
        }
        assertThatThrownBy(() -> SecureFiles.createOwnerOnly(key, "k2\n")).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(key, StandardCharsets.UTF_8)).isEqualTo("k1\n");
    }

    @Test
    void theSettingsFileIsWrittenOwnerOnlyOnLinuxAndMac() throws Exception {
        assumeTrue(SecureFiles.posix(dir));
        Path tmp = dir.resolve("ebx-data-observability.properties.tmp");
        Files.writeString(tmp, "left over from a crash");
        Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-r--r--"));
        SecureFiles.writeTemporary(tmp, "obs.security.admin.password=x\n");
        assertThat(Files.readString(tmp)).isEqualTo("obs.security.admin.password=x\n");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(tmp))).isEqualTo("rw-------");
    }
}
