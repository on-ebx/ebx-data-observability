package com.on.ebx.observability.config;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the repository connection from an EBX ebx.properties file so the
 * database ping can use the same database EBX uses ("database.source=auto").
 */
public final class EbxPropertiesReader {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

    public record Repository(String factory, String url, String user, String password, String tablePrefix) {
        public boolean unsupported() {
            return factory != null && factory.toLowerCase().contains("hana");
        }
    }

    private EbxPropertiesReader() { }

    public static Repository read(String path) throws IOException {
        Path p = Path.of(path);
        Properties props = new Properties();
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.ISO_8859_1)) {
            props.load(r);
        }
        String home = props.getProperty("ebx.home");
        if ((home == null || home.isBlank()) && p.getParent() != null) {
            props.setProperty("ebx.home", p.getParent().toString().replace('\\', '/'));
        }
        return new Repository(
                expand(props, "ebx.persistence.factory"),
                expand(props, "ebx.persistence.url"),
                expand(props, "ebx.persistence.user"),
                expand(props, "ebx.persistence.password"),
                // "ebx.persistence.table.prefix=" with no value, as in EBX's own sample file, means EBX's default, EBX_
                blankToNull(expand(props, "ebx.persistence.table.prefix")));
    }

    /**
     * The EBX repository folder (ebx.repository.directory) of an ebx.properties, with ${...} filled in; a relative path
     * is taken from ebx.home (or the file's folder). Null when the setting is missing.
     */
    public static String repositoryDirectory(String path) throws IOException {
        Path p = Path.of(path);
        Properties props = new Properties();
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.ISO_8859_1)) {
            props.load(r);
        }
        String home = props.getProperty("ebx.home");
        if ((home == null || home.isBlank()) && p.getParent() != null) {
            props.setProperty("ebx.home", p.getParent().toString().replace('\\', '/'));
        }
        String dir = blankToNull(expand(props, "ebx.repository.directory"));
        if (dir == null) {
            return null;
        }
        Path d = Path.of(dir);
        if (!d.isAbsolute()) {
            String base = props.getProperty("ebx.home");
            d = Path.of(base == null || base.isBlank() ? "." : base).resolve(d);
        }
        return d.normalize().toString();
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    private static String expand(Properties props, String key) {
        String v = props.getProperty(key);
        if (v == null) {
            return null;
        }
        for (int guard = 0; guard < 5; guard++) {
            Matcher m = PLACEHOLDER.matcher(v);
            if (!m.find()) {
                break;
            }
            StringBuilder sb = new StringBuilder();
            m.reset();
            while (m.find()) {
                String name = m.group(1);
                String rep = props.getProperty(name, System.getProperty(name, System.getenv().getOrDefault(name, "")));
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            v = sb.toString();
        }
        return v.trim();
    }

    /** Validation query for the database behind a JDBC URL. */
    public static String validationQuery(String url) {
        if (url != null && url.startsWith("jdbc:oracle:")) {
            return "SELECT 1 FROM DUAL";
        }
        return "SELECT 1";
    }
}
