package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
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

    @Test
    void anEbxStartedWithoutItsSystemPropertiesIsFoundByItsApplicationInTheServer(@TempDir Path dir) throws Exception {
        Path tomcat = java.nio.file.Files.createDirectories(dir.resolve("tomcat/webapps/ebx-root-1.0"));
        assertThat(LocalJvmLocator.ebxDeployed(dir.resolve("tomcat").toString())).isTrue();
        java.nio.file.Files.createDirectories(dir.resolve("other/webapps/ROOT"));
        assertThat(LocalJvmLocator.ebxDeployed(dir.resolve("other").toString())).isFalse();
        java.nio.file.Files.createDirectories(dir.resolve("wildfly/deployments"));
        java.nio.file.Files.writeString(dir.resolve("wildfly/deployments/ebx.ear"), "");
        assertThat(LocalJvmLocator.ebxDeployed(dir.resolve("wildfly").toString())).isTrue();
        assertThat(LocalJvmLocator.ebxDeployed(null)).isFalse();
        assertThat(tomcat).exists();
    }

    @Test
    void aFolderGivenThroughALinkMatchesTheFolderItPointsTo(@TempDir Path dir) throws Exception {
        Path real = java.nio.file.Files.createDirectories(dir.resolve("apps/ebx-6.2/tomcat"));
        Path link;
        try {
            link = java.nio.file.Files.createSymbolicLink(dir.resolve("ebx"), dir.resolve("apps/ebx-6.2"));
        } catch (java.nio.file.FileSystemException | UnsupportedOperationException e) {
            // Windows lets only administrators (or Developer Mode) make links
            Assumptions.abort("links cannot be made here: " + e.getMessage());
            return;
        }
        String needle = LocalJvmLocator.norm(link.resolve("tomcat").toString());
        String needleReal = LocalJvmLocator.norm(LocalJvmLocator.realPath(link.resolve("tomcat").toString()));
        // the process shows the real folder; the settings give the link
        assertThat(LocalJvmLocator.folderHit(real.toString(), needle, needleReal)).isTrue();
        assertThat(LocalJvmLocator.folderHit(dir.resolve("apps").toString(), needle, needleReal)).isFalse();
        assertThat(LocalJvmLocator.folderHit(null, needle, needleReal)).isFalse();
    }

    @Test
    void tomcatRunAsALinuxServiceThroughJsvcIsAJavaProcess() {
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("/usr/bin/jsvc")).isTrue();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("/usr/lib/jsvc.exec")).isTrue();
        assertThat(LocalJvmLocator.ByteBuddyAttacher.isJavaLauncher("/usr/bin/python3")).isFalse();
        // this test's own JVM is a Java process of this user
        assertThat(LocalJvmLocator.javaProcesses()).containsKey(String.valueOf(ProcessHandle.current().pid()));
    }

    @Test
    void anEbxDeployedByATomcatContextFileOutsideWebappsIsFound(@TempDir Path dir) throws Exception {
        Path host = Files.createDirectories(dir.resolve("conf/Catalina/localhost"));
        assertThat(LocalJvmLocator.ebxDeployed(dir.toString())).isFalse();
        Files.writeString(host.resolve("ebx-ui.xml"), "<Context docBase=\"/opt/ebx/ebx-ui.war\"/>");
        assertThat(LocalJvmLocator.ebxDeployed(dir.toString())).isTrue();
    }

    @Test
    void aRefusedProcessSaysItHasAnotherGroupOrNoAttach(@TempDir Path proc) throws Exception {
        Files.createDirectories(proc.resolve("self"));
        Files.writeString(proc.resolve("self/status"), "Name:\tjava\nUid:\t1001\t1001\t1001\t1001\nGid:\t1001\t1001\t1001\t1001\n");
        Files.createDirectories(proc.resolve("42"));
        Files.writeString(proc.resolve("42/status"), "Name:\tjava\nUid:\t1001\t1001\t1001\t1001\nGid:\t2002\t2002\t2002\t2002\n");
        Files.write(proc.resolve("42/cmdline"), "java\0-XX:+DisableAttachMechanism\0Bootstrap".getBytes());
        assertThat(LocalJvmLocator.attachHint(proc, "42")).contains("another primary group (gid 2002, this service 1001)").contains("DisableAttachMechanism");

        Files.writeString(proc.resolve("42/status"), "Uid:\t1001\t1001\t1001\t1001\nGid:\t1001\t1001\t1001\t1001\n");
        Files.write(proc.resolve("42/cmdline"), "java\0Bootstrap".getBytes());
        assertThat(LocalJvmLocator.attachHint(proc, "42")).isNull();
        assertThat(LocalJvmLocator.attachHint(proc, "43")).isNull();

        Files.writeString(proc.resolve("42/status"), "Uid:\t1002\t1002\t1002\t1002\nGid:\t1001\t1001\t1001\t1001\n");
        assertThat(LocalJvmLocator.attachHint(proc, "42")).contains("another OS user");
    }

    @Test
    void aProcessWithItsOwnTmpIsReachedThroughItsRoot(@TempDir Path proc) throws Exception {
        Path mine = Files.createDirectories(proc.resolve("tmp"));
        Files.createDirectories(proc.resolve("7/root/tmp"));
        assertThat(LocalJvmLocator.ByteBuddyAttacher.privateTmp(proc, "7", mine)).isEqualTo(proc.resolve("7/root/tmp").toString());
        assertThat(LocalJvmLocator.ByteBuddyAttacher.privateTmp(proc, "8", mine)).isNull();
        // the same folder as this service's /tmp: nothing special to do
        assertThat(LocalJvmLocator.ByteBuddyAttacher.privateTmp(proc, "7", proc.resolve("7/root/tmp"))).isNull();
        if (Files.isDirectory(Path.of("/proc/self/root/tmp"))) {
            // this process shares /tmp with itself
            assertThat(LocalJvmLocator.ByteBuddyAttacher.privateTmp(Path.of("/proc"), "self", Path.of("/tmp"))).isNull();
        }
    }
}
