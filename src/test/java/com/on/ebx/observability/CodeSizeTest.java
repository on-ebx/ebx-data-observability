package com.on.ebx.observability;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import org.junit.jupiter.api.Test;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the code easy to read and change: no source file over {@link #MAX_FILE_LINES} lines and no method over
 * {@link #MAX_METHOD_LINES} lines (from its first modifier to its closing brace, read with the Java compiler's own
 * parser). The files and methods already larger are listed below, to be split when next changed; a new one fails.
 * The screens are checked the same way by tools/js-check.
 */
class CodeSizeTest {

    static final int MAX_FILE_LINES = 800;
    static final int MAX_METHOD_LINES = 80;

    /** Files already over the limit: split them when next changed, then remove them from this list. */
    private static final Set<String> LARGE_FILES = Set.of("ObsConfig.java", "JmxProbe.java", "ObsStore.java", "ConfigValidator.java");

    /** Methods already over the limit (file#method): split them when next changed, then remove them from this list. */
    private static final Set<String> LONG_METHODS = Set.of(
            "ConfigValidator.java#validate", "Advisor.java#advise", "Advisor.java#connectionAdvice", "CollectorService.java#collect",
            "ObsMetrics.java#publish", "AlertEngine.java#evaluate", "AlertEngine.java#candidates", "LogTailer.java#parse",
            "SetupService.java#complete", "SsoCheck.java#saml2", "JmxProbe.java#collect", "JmxProbe.java#platform",
            "JmxProbe.java#requestThreads", "Probes.java#table", "ThreadWatch.java#look", "LlmClient.java#chat",
            "ConfigService.java#instanceLines");

    private static final Path SOURCES = Path.of("src", "main", "java");

    @Test
    void noSourceFileIsTooBig() throws IOException {
        List<String> big = new ArrayList<>();
        for (Path f : javaFiles()) {
            long lines = Files.readAllLines(f, StandardCharsets.UTF_8).size();
            if (lines > MAX_FILE_LINES && !LARGE_FILES.contains(f.getFileName().toString())) {
                big.add(SOURCES.relativize(f) + " (" + lines + " lines)");
            }
        }
        assertThat(big).as("Files over " + MAX_FILE_LINES + " lines: split them by topic into smaller classes").isEmpty();
    }

    @Test
    void noMethodIsTooLong() throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertThat(javac).as("the tests run on a JDK").isNotNull();
        List<String> found = new ArrayList<>();
        try (StandardJavaFileManager files = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = files.getJavaFileObjectsFromPaths(javaFiles());
            JavacTask task = (JavacTask) javac.getTask(null, files, d -> { }, List.of("-proc:none"), null, units);
            SourcePositions pos = Trees.instance(task).getSourcePositions();
            for (CompilationUnitTree unit : task.parse()) {
                String file = Path.of(unit.getSourceFile().toUri()).getFileName().toString();
                LineMap lines = unit.getLineMap();
                new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitMethod(MethodTree m, Void v) {
                        long start = pos.getStartPosition(unit, m);
                        long end = pos.getEndPosition(unit, m);
                        if (m.getBody() != null && start >= 0 && end >= 0) {
                            long n = lines.getLineNumber(end) - lines.getLineNumber(start) + 1;
                            String key = file + "#" + m.getName();
                            if (n > MAX_METHOD_LINES && !LONG_METHODS.contains(key)) {
                                found.add(key + " (" + n + " lines)");
                            }
                        }
                        return super.visitMethod(m, v);
                    }
                }.scan(unit, null);
            }
        }
        assertThat(found).as("Methods over " + MAX_METHOD_LINES + " lines: split them into smaller methods with clear names").isEmpty();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> s = Files.walk(SOURCES)) {
            return s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }
}
