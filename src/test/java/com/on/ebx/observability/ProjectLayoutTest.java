package com.on.ebx.observability;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the project root small: only the files and folders below may be there (see "Where things go" in AGENTS.md).
 * Local files that Git ignores (the settings file, the data folder, IDE files) are allowed too. Also checks that the
 * double-click files still use the data folder at the project root, and that the release package keeps every script in
 * its scripts/ folder.
 */
class ProjectLayoutTest {

    private static final Path ROOT = Path.of("").toAbsolutePath();

    /** What the repository keeps at the root. */
    private static final Set<String> KEPT = Set.of("README.md", "AGENTS.md", "CLAUDE.md", "pom.xml",
            ".gitignore", ".gitattributes", ".github", ".claude", "launch", "scripts", "src", "docs", "tools");

    /** Local, ignored by Git: build output, the running service's files, IDE and system files. */
    private static final Set<String> LOCAL = Set.of(".git", "target", "observability-data", "secrets",
            "ebx-data-observability.properties", ".classpath", ".project", ".settings", ".idea", ".vscode", ".DS_Store",
            ".mvn");

    @Test
    void theProjectRootHoldsOnlyTheExpectedFiles() throws IOException {
        List<String> unexpected;
        try (Stream<Path> s = Files.list(ROOT)) {
            unexpected = s.map(p -> p.getFileName().toString()).filter(n -> !allowed(n)).sorted().toList();
        }
        assertThat(unexpected).as("Files at the project root: move them to launch/, scripts/, docs/, tools/ or src/"
                + " (see \"Where things go\" in AGENTS.md)").isEmpty();
    }

    @Test
    void theLaunchFilesUseTheDataFolderAtTheProjectRoot() throws IOException {
        List<String> options = Files.readAllLines(ROOT.resolve("launch/start-options.properties"));
        assertThat(options).contains("home=observability-data");
        for (String name : List.of("Start", "Stop", "Restart")) {
            assertThat(Files.readString(ROOT.resolve("launch/" + name + " EBX Observability.cmd")))
                    .contains("\"%~dp0..\\scripts\\" + name.toLowerCase() + ".cmd\"");
            assertThat(Files.readString(ROOT.resolve("launch/" + name + " EBX Observability.command")))
                    .contains("cd \"$(dirname \"$0\")/..\"", "\"scripts/" + name.toLowerCase() + ".sh\"");
        }
        // the scripts resolve a relative home= against the project folder (OBS_BASE), not against launch/
        assertThat(Files.readString(ROOT.resolve("src/main/dist/scripts/lib/common.sh")))
                .contains("START_OPTIONS=\"$BASE/launch/start-options.properties\"", "OBS_HOME=\"$BASE/$OBS_HOME\"");
        assertThat(Files.readString(ROOT.resolve("src/main/dist/scripts/lib/common.cmd")))
                .contains("set \"START_OPTIONS=%BASE%\\launch\\start-options.properties\"");
    }

    @Test
    void theReleasePackageKeepsEveryScriptInItsScriptsFolder() throws IOException {
        Path dist = ROOT.resolve("src/main/dist");
        List<String> atTop;
        try (Stream<Path> s = Files.list(dist)) {
            atTop = s.map(p -> p.getFileName().toString())
                    .filter(n -> n.matches(".*\\.(sh|bat|cmd|command|ps1)") || n.equals("bin")).sorted().toList();
        }
        assertThat(atTop).as("Scripts at the top of src/main/dist: move them to src/main/dist/scripts/").isEmpty();
        for (String name : List.of("start", "stop", "restart", "status", "encrypt")) {
            assertThat(dist.resolve("scripts/" + name + ".sh")).exists();
            assertThat(dist.resolve("scripts/" + name + ".bat")).exists();
        }
        // the scripts find the package (the jar, jre/, the settings) one folder up
        assertThat(Files.readString(dist.resolve("scripts/start.sh"))).contains("APP_HOME=\"$(dirname \"$SCRIPTS\")\"");
        assertThat(Files.readString(dist.resolve("scripts/start.bat"))).contains("for %%I in (\"%SCRIPTS%\\..\") do set \"APP_HOME=%%~fI\"");
        assertThat(Files.readString(ROOT.resolve("src/assembly/standalone.xml"))).contains("<include>scripts/*.sh</include>")
                .doesNotContain("<include>*.sh</include>");
    }

    private static boolean allowed(String name) {
        // also local copies Git ignores: other data folders (observability-data-test), old settings files
        return KEPT.contains(name) || LOCAL.contains(name) || name.startsWith("ebx-data-observability.run")
                || name.startsWith("observability-data") || name.endsWith("-old.properties") || name.endsWith(".properties.bak")
                || name.endsWith(".iml") || name.endsWith(".log") || name.endsWith(".pid");
    }
}
