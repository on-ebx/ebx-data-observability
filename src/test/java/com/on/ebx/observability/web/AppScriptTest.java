package com.on.ebx.observability.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** /app.js: the page modules joined into one script (see static/js/README.md). */
class AppScriptTest {

    private static Function<String, String> files(Map<String, String> m) {
        return m::get;
    }

    /** A weak ETag, so Tomcat compresses the script; a browser that has it gets "not modified". */
    @Test
    void theScriptIsCompressibleAndCachedByAWeakETag() {
        AppScript s = new AppScript(new MockEnvironment().withProperty("obs.ui.modules", "true"));
        assertThat(s.etag()).startsWith("W/\"");
        String bare = s.etag().substring(2);
        assertThat(s.matches(s.etag())).isTrue();
        assertThat(s.matches(bare)).isTrue();
        assertThat(s.matches("\"other\", " + s.etag())).isTrue();
        assertThat(s.matches("*")).isTrue();
        assertThat(s.matches("W/\"other\"")).isFalse();
        assertThat(s.matches(null)).isFalse();
        assertThat(s.script(s.etag()).getStatusCode().value()).isEqualTo(304);
        assertThat(s.script(null).getHeaders().getETag()).isEqualTo(s.etag());
    }

    @Test
    void theRealModulesJoinIntoOneScript() throws Exception {
        Path dir = Path.of("src/main/resources/static/js");
        String js = AppScript.bundle(n -> {
            try {
                return Files.readString(dir.resolve(n + ".js"));
            } catch (Exception e) {
                return null;
            }
        });
        try (var list = Files.list(dir)) {
            list.filter(p -> p.toString().endsWith(".js")).forEach(p ->
                    assertThat(js).contains("// ---- js/" + p.getFileName()));
        }
        assertThat(js).doesNotContain("\nimport ").doesNotContain("\nexport ");
        assertThat(js).contains("function init_layout(").contains("init_layout();");
        assertThat(js.indexOf("// ---- js/core.js")).isLessThan(js.indexOf("// ---- js/main.js"));
    }

    @Test
    void dependenciesComeFirstAndCyclesAreFine() {
        String js = AppScript.bundle(files(Map.of(
                "main", "import { a, init as init_a } from './a.js';\ninit_a();\na();\n",
                "a", "import { b } from './b.js';\nexport function a() { return b(); }\nexport function init() { }\n",
                "b", "import { a } from './a.js';\nexport function b() { return 1; }\n")));
        assertThat(js.indexOf("js/b.js")).isLessThan(js.indexOf("js/a.js"));
        assertThat(js.indexOf("js/a.js")).isLessThan(js.indexOf("js/main.js"));
        assertThat(js).contains("function init_a(").doesNotContain("var init_a");
    }

    @Test
    void renamedImportsBecomeAliases() {
        String js = AppScript.bundle(files(Map.of(
                "main", "import { size as bytes } from './u.js';\nbytes(1);\n",
                "u", "export function size(n) { return n; }\n")));
        assertThat(js).contains("var bytes = size;");
    }

    @Test
    void aNameDeclaredInTwoModulesIsRefused() {
        try {
            AppScript.bundle(files(Map.of(
                    "main", "import { a } from './a.js';\nimport './b.js';\n",
                    "a", "export function a() { }\nfunction key() { }\n",
                    "b", "var key = 1;\n")));
            throw new AssertionError("expected a refusal");
        } catch (IllegalStateException e) {
            assertThat(e.getMessage()).contains("key");
        }
    }

    @Test
    void exportListsAreRefused() {
        try {
            AppScript.bundle(files(Map.of("main", "function a() { }\nexport { a };\n")));
            throw new AssertionError("expected a refusal");
        } catch (IllegalStateException e) {
            assertThat(e.getMessage()).contains("export");
        }
    }
}
