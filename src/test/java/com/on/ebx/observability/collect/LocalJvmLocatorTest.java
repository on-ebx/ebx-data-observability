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
        Path wd = Path.of(System.getProperty("java.io.tmpdir"), "sales-workspace", "EBX Server").toAbsolutePath();
        Properties p = new Properties();
        p.setProperty("user.dir", wd.toString());
        p.setProperty("ebx.home", "\"../EBX Home\"");
        String abs = LocalJvmLocator.absolute(p, "ebx.home");
        assertThat(LocalJvmLocator.norm(abs)).endsWith("sales-workspace/ebx home");
        assertThat(LocalJvmLocator.norm(abs)).contains(LocalJvmLocator.norm(wd.getParent().toString()));
        assertThat(LocalJvmLocator.isEbx(p)).isTrue();
    }

    @Test
    void byteBuddyBackupRecognisesJavaLaunchers() {
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("C:\\Program Files\\Java\\jre-21\\bin\\javaw.exe")).isTrue();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("/usr/lib/jvm/temurin-21-jre/bin/java")).isTrue();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("C:\\Tomcat 9\\bin\\tomcat9.exe")).isTrue();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("/usr/bin/javac")).isFalse();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("")).isFalse();
    }

    @Test
    void displayNameComesFromTheProcessItself() {
        Properties p = new Properties();
        assertThat(LocalJvmLocator.displayName("/usr/bin/java", p)).isEqualTo("/usr/bin/java");
        p.setProperty("sun.java.command", "org.apache.catalina.startup.Bootstrap start");
        assertThat(LocalJvmLocator.displayName("/usr/bin/java", p)).isEqualTo("org.apache.catalina.startup.Bootstrap start");
    }

    @Test
    void theJdkIsPreferredWhenItHasTheAttachApi() {
        LocalJvmLocator l = new LocalJvmLocator();
        if (LocalJvmLocator.jdkAvailable()) {
            assertThat(l.method()).isEqualTo("JDK Attach API");
        }
    }
}
