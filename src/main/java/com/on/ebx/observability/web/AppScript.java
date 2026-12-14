package com.on.ebx.observability.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * The page script, {@code /app.js}. The source is a set of native ES modules in {@code static/js/} (one per area of
 * the screen, started by {@code js/main.js}), so several developers can work on it independently with no build step.
 * <p>
 * For speed, the page gets them as ONE file: at start the modules are joined in the order a browser would run them
 * (dependencies first), their {@code import} lines dropped and {@code export} words removed, inside one strict
 * function. This is possible because every top-level name is unique across the modules, which is checked here.
 * One request instead of one per module: the overview shows as fast as with the former single app.js.
 * <p>
 * The joined script is then made smaller ({@link ScriptMinifier}: comments and indentation out, about a fifth less once
 * compressed) and compressed once, at start: each browser gets the same gzip bytes instead of the server compressing
 * the largest file of the page again for every request.
 * <p>
 * With {@code obs.ui.modules=true} (or when joining fails, for example two modules declaring the same top-level name)
 * {@code /app.js} only loads {@code js/main.js}, and the browser loads the modules one by one: handy while developing,
 * as the browser's debugger then shows each file.
 */
@RestController
public class AppScript {

    private static final Logger LOG = LoggerFactory.getLogger(AppScript.class);
    static final String DIR = "static/js/";
    /** {@code import { a, b as c } from './x.js';} or {@code import './x.js';} (one statement, may span lines) */
    private static final Pattern IMPORT = Pattern.compile("^import\\s+(?:\\{([^}]*)\\}\\s+from\\s+)?'\\./([\\w-]+)\\.js'\\s*;?[ \\t]*\\r?\\n?", Pattern.MULTILINE);
    private static final Pattern EXPORT = Pattern.compile("^export\\s+(?=(?:async\\s+)?function\\b|var\\b|let\\b|const\\b|class\\b)", Pattern.MULTILINE);
    private static final Pattern OTHER_EXPORT = Pattern.compile("^export\\s+(?:default|\\{|\\*)", Pattern.MULTILINE);
    private static final Pattern TOP_NAME = Pattern.compile("^(?:(?:async\\s+)?function\\s*\\*?\\s*([\\w$]+)|(?:var|let|const|class)\\s+([\\w$]+))", Pattern.MULTILINE);
    private static final Pattern INIT = Pattern.compile("^function\\s+init\\s*\\(", Pattern.MULTILINE);

    private final byte[] body;
    private final byte[] gzipped;
    private final String etag;

    public AppScript(Environment env) {
        boolean modules = Boolean.parseBoolean(env.getProperty("obs.ui.modules", "false"));
        String js;
        if (modules) {
            js = loader("obs.ui.modules=true");
        } else {
            try {
                js = small(bundle(name -> read(DIR + name + ".js")));
            } catch (Exception e) {
                LOG.error("The page script could not be joined into one file ({}); the browser loads the modules one by one instead.", e.getMessage());
                js = loader(e.getMessage());
            }
        }
        this.body = js.getBytes(StandardCharsets.UTF_8);
        this.gzipped = gzip(body);
        // a weak validator: Tomcat does not compress a response with a strong ETag (it could not keep it byte-exact),
        // and this script is the largest file of the page (about 230 KB, 70 KB compressed)
        this.etag = "W/\"" + sha(js) + "\"";
    }

    @GetMapping(value = "/app.js", produces = "text/javascript")
    public ResponseEntity<byte[]> script(@RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch,
                                         @RequestHeader(value = HttpHeaders.ACCEPT_ENCODING, required = false) String acceptEncoding) {
        // like the other files of the page: asked again each time, answered "not modified" while unchanged
        if (matches(ifNoneMatch)) {
            return ResponseEntity.status(304).eTag(etag).cacheControl(CacheControl.noCache()).varyBy(HttpHeaders.ACCEPT_ENCODING).build();
        }
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok().eTag(etag).cacheControl(CacheControl.noCache()).varyBy(HttpHeaders.ACCEPT_ENCODING)
                .contentType(new MediaType("text", "javascript", StandardCharsets.UTF_8));
        if (gzipped != null && acceptsGzip(acceptEncoding)) {
            // already compressed: the web server leaves a response with a Content-Encoding as it is
            return ok.header(HttpHeaders.CONTENT_ENCODING, "gzip").body(gzipped);
        }
        return ok.body(body);
    }

    /** Accept-Encoding allows gzip (and does not refuse it with q=0). */
    static boolean acceptsGzip(String acceptEncoding) {
        if (acceptEncoding == null) {
            return false;
        }
        for (String part : acceptEncoding.toLowerCase(Locale.ROOT).split(",")) {
            String[] p = part.trim().split(";");
            if (p[0].trim().equals("gzip") || p[0].trim().equals("*")) {
                for (int k = 1; k < p.length; k++) {
                    String q = p[k].trim();
                    if (q.startsWith("q=") && q.substring(2).trim().matches("0(\\.0*)?")) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    /** The joined script made smaller; the joined one as it is if that fails (it never should). */
    static String small(String joined) {
        try {
            return ScriptMinifier.minify(joined);
        } catch (RuntimeException e) {
            LOG.warn("The page script could not be made smaller ({}); it is sent as joined.", e.toString());
            return joined;
        }
    }

    private static byte[] gzip(byte[] data) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(data.length / 3);
            try (GZIPOutputStream z = new GZIPOutputStream(bytes) {
                {
                    def.setLevel(Deflater.BEST_COMPRESSION);
                }
            }) {
                z.write(data);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    /** If-None-Match names this script (weak or strong form, in a list, or "*"). */
    boolean matches(String ifNoneMatch) {
        if (ifNoneMatch == null) {
            return false;
        }
        String bare = etag.substring(2);
        for (String tag : ifNoneMatch.split(",")) {
            String t = tag.trim();
            if (t.equals("*") || t.equals(etag) || t.equals(bare) || t.equals("W/" + bare)) {
                return true;
            }
        }
        return false;
    }

    /** The ETag of the script as sent (tests). */
    String etag() {
        return etag;
    }

    private static String loader(String why) {
        return "/* EBX Observability page script: the ES modules of js/ loaded one by one (" + why.replace("*/", "") + ") */\n"
                + "import('./js/main.js');\n";
    }

    /**
     * Joins the modules reachable from main.js into one script, in the order a browser runs them (each module after
     * the modules it imports, like ES module evaluation). Fails on anything that cannot be joined safely.
     */
    static String bundle(Function<String, String> source) {
        Map<String, String> texts = new LinkedHashMap<>();
        List<String> order = new ArrayList<>();
        visit("main", source, texts, new LinkedHashSet<>(), order);
        Map<String, String> owner = new LinkedHashMap<>();
        StringBuilder out = new StringBuilder("/* EBX Observability page script: the ES modules of js/ joined into one file at start (see js/README.md) */\n")
                .append("(function () {\n  'use strict';\n");
        for (String m : order) {
            String t = texts.get(m);
            if (OTHER_EXPORT.matcher(t).find()) {
                throw new IllegalStateException(m + ".js uses export default, export { } or export *: write export in front of the declaration");
            }
            StringBuilder aliases = new StringBuilder();
            Matcher im = IMPORT.matcher(t);
            while (im.find()) {
                if (im.group(1) == null) {
                    continue;
                }
                for (String spec : im.group(1).split(",")) {
                    String[] p = spec.trim().split("\\s+as\\s+");
                    if (p.length == 2 && !p[0].equals(p[1])) {
                        // init of a module is renamed init_<module>; other renamed imports become a plain alias
                        String from = p[0].equals("init") ? "init_" + im.group(2) : p[0];
                        if (!p[1].equals(from)) {
                            aliases.append("var ").append(p[1]).append(" = ").append(from).append(";\n");
                        }
                    }
                }
            }
            t = IMPORT.matcher(t).replaceAll("");
            t = EXPORT.matcher(t).replaceAll("");
            t = INIT.matcher(t).replaceAll("function init_" + m + "(");
            Matcher n = TOP_NAME.matcher(t);
            while (n.find()) {
                String name = n.group(1) != null ? n.group(1) : n.group(2);
                String before = owner.putIfAbsent(name, m);
                if (before != null && !before.equals(m)) {
                    throw new IllegalStateException("top-level name '" + name + "' is declared in both " + before + ".js and " + m + ".js");
                }
            }
            out.append("\n// ---- js/").append(m).append(".js\n").append(aliases).append(t);
            if (!t.endsWith("\n")) {
                out.append('\n');
            }
        }
        return out.append("})();\n").toString();
    }

    private static void visit(String m, Function<String, String> source, Map<String, String> texts, Set<String> active, List<String> order) {
        if (texts.containsKey(m) || active.contains(m)) {
            return;   // done, or a cycle: like ES modules, a module already being evaluated is not entered again
        }
        String t = source.apply(m);
        if (t == null) {
            throw new IllegalStateException("js/" + m + ".js not found");
        }
        active.add(m);
        Matcher im = IMPORT.matcher(t);
        while (im.find()) {
            visit(im.group(2), source, texts, active, order);
        }
        active.remove(m);
        texts.put(m, t);
        order.add(m);
    }

    private static String read(String path) {
        ClassPathResource r = new ClassPathResource(path);
        if (!r.exists()) {
            return null;
        }
        try (InputStream in = r.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + path + ": " + e.getMessage());
        }
    }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))).substring(0, 20);
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
