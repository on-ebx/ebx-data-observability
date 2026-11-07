package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** Matching a local JVM by project root: slashes, case and relative paths. */
class LocalJvmLocatorTest {

    @Test
    void normalisesWindowsAndUnixPaths() {
        assertThat(LocalJvmLocator.norm("C:\\On\\EBX\\FT\\")).isEqualTo("c:/on/ebx/ft");
        assertThat(LocalJvmLocator.norm("c:/on/ebx/FT")).isEqualTo("c:/on/ebx/ft");
        assertThat(LocalJvmLocator.norm(null)).isEmpty();
    }

    @Test
    void relativeEbxHomeIsResolvedAgainstTheWorkingFolder() {
        Path wd = Path.of(System.getProperty("java.io.tmpdir"), "koch-workspace", "EBX Server").toAbsolutePath();
        Properties p = new Properties();
        p.setProperty("user.dir", wd.toString());
        p.setProperty("ebx.home", "\"../EBX Home\"");
        String abs = LocalJvmLocator.absolute(p, "ebx.home");
        assertThat(LocalJvmLocator.norm(abs)).endsWith("koch-workspace/ebx home");
        assertThat(LocalJvmLocator.norm(abs)).contains(LocalJvmLocator.norm(wd.getParent().toString()));
        assertThat(LocalJvmLocator.isEbx(p)).isTrue();
    }
}
