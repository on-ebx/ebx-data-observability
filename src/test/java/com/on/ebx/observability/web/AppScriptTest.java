package com.on.ebx.observability.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;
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
        assertThat(s.script(s.etag(), null).getStatusCode().value()).isEqualTo(304);
        assertThat(s.script(null, null).getHeaders().getETag()).isEqualTo(s.etag());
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

    /** The joined script, made smaller and compressed once; written to target/js-check for the token check of tools/js-check. */
    @Test
    void theRealScriptIsSentSmallerAndCompressedOnce() throws Exception {
        AppScript s = new AppScript(new MockEnvironment());
        var gz = s.script(null, "gzip, deflate, br");
        assertThat(gz.getHeaders().getFirst("Content-Encoding")).isEqualTo("gzip");
        assertThat(gz.getHeaders().getVary()).contains("Accept-Encoding");
        String unzipped = new String(new GZIPInputStream(new ByteArrayInputStream(gz.getBody())).readAllBytes(), StandardCharsets.UTF_8);
        var plain = s.script(null, null);
        assertThat(plain.getHeaders().getFirst("Content-Encoding")).isNull();
        String js = new String(plain.getBody(), StandardCharsets.UTF_8);
        assertThat(unzipped).isEqualTo(js);
        assertThat(js).startsWith("(function(){").contains("function init_layout(").doesNotContain("// ---- js/");

        Path dir = Path.of("src/main/resources/static/js");
        String joined = AppScript.bundle(n -> {
            try {
                return Files.readString(dir.resolve(n + ".js"));
            } catch (Exception e) {
                return null;
            }
        });
        assertThat(js.length()).isLessThan(joined.length() * 85 / 100);
        assertThat(gz.getBody().length).isLessThan(js.length() / 3);
        Path out = Files.createDirectories(Path.of("target/js-check"));
        Files.writeString(out.resolve("app.joined.js"), joined);
        Files.writeString(out.resolve("app.small.js"), js);
    }

    @Test
    void gzipIsSentOnlyWhenAccepted() {
        assertThat(AppScript.acceptsGzip("gzip")).isTrue();
        assertThat(AppScript.acceptsGzip("br, gzip;q=0.8")).isTrue();
        assertThat(AppScript.acceptsGzip("*")).isTrue();
        assertThat(AppScript.acceptsGzip("gzip;q=0")).isFalse();
        assertThat(AppScript.acceptsGzip("identity")).isFalse();
        assertThat(AppScript.acceptsGzip(null)).isFalse();
    }

    @Test
    void theSmallerScriptKeepsStringsRegexesTemplatesAndLineBreaksThatEndStatements() {
        String src = """
                // first remark
                var a = 1, b = 2;   /* second remark */
                var s = 'it\\'s // not a comment', t = "/* nor this */";
                var r = /[/]\\/x*/g.test(s) ? a / b : a - -b;
                function f(x) {
                  return
                    x
                }
                var u = `line one
                  ${a + `in ${b}`} } still text`;
                var q = a
                ++b
                var k = 1.5e-3 + .5;
                if (a) { x() } else /re/.test(s);
                """;
        String js = ScriptMinifier.minify(src);
        assertThat(js).doesNotContain("remark")
                .contains("'it\\'s // not a comment'").contains("\"/* nor this */\"")
                .contains("/[/]\\/x*/g.test(s)?a/b:a- -b")
                .contains("{return\nx}")
                .contains("`line one\n  ${a+`in ${b}`} } still text`")
                .contains("var q=a\n++b")
                .contains("1.5e-3+.5")
                .contains("else/re/.test(s)")
                .startsWith("var a=1,b=2;");
    }
}
