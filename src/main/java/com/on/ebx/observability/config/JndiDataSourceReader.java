package com.on.ebx.observability.config;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.helpers.DefaultHandler;

import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * The repository connection of an EBX whose ebx.properties has no ebx.persistence.url: EBX then uses the JNDI
 * datasource {@value #NAME}, defined in Tomcat's configuration. Looked for, in this order, in:
 * <ul>
 *   <li>conf/context.xml;</li>
 *   <li>conf/Catalina/&lt;host&gt;/*.xml (the context file of the EBX web applications, for example ebx.xml);</li>
 *   <li>conf/server.xml: a Resource in a Context, or in GlobalNamingResources (also when a context only has a
 *       ResourceLink to it).</li>
 * </ul>
 * ${...} placeholders are filled from conf/catalina.properties and the Java system properties. The files are only
 * read; the XML parser refuses DOCTYPE and external entities.
 */
public final class JndiDataSourceReader {

    public static final String NAME = "jdbc/EBX_REPOSITORY";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

    /** A datasource as written in the server configuration; file is where it was found. */
    public record DataSource(String url, String user, String password, String driver, String file) { }

    private JndiDataSourceReader() { }

    /** The datasource under the first of these Tomcat folders (catalina.base, catalina.home) that defines it; null when none does. */
    public static DataSource find(String... serverFolders) {
        Set<Path> seen = new LinkedHashSet<>();
        for (String folder : serverFolders) {
            if (folder == null || folder.isBlank()) {
                continue;
            }
            Path conf = Path.of(folder.trim()).toAbsolutePath().normalize().resolve("conf");
            if (!seen.add(conf) || !Files.isDirectory(conf)) {
                continue;
            }
            DataSource d = inConf(conf);
            if (d != null) {
                return d;
            }
        }
        return null;
    }

    /**
     * Every JDBC datasource defined in Tomcat's configuration under this folder (catalina.base), by JNDI name
     * (jdbc/EBX_REPOSITORY, jdbc/...): the Resources with a url in conf/context.xml, the host context files and
     * server.xml (in a Context, or global ones a ResourceLink points to). Empty when there is none or the folder is not
     * a Tomcat folder. Only read, as {@link #find}.
     */
    public static Map<String, DataSource> all(String serverFolder) {
        Map<String, DataSource> out = new LinkedHashMap<>();
        if (serverFolder == null || serverFolder.isBlank()) {
            return out;
        }
        Path conf = Path.of(serverFolder.trim()).toAbsolutePath().normalize().resolve("conf");
        if (!Files.isDirectory(conf)) {
            return out;
        }
        Properties vars = catalinaProperties(conf);
        Path serverFile = conf.resolve("server.xml");
        Document server = parse(serverFile);
        List<Path> files = new ArrayList<>();
        files.add(conf.resolve("context.xml"));
        files.addAll(hostContexts(conf));
        for (Path f : files) {
            Document d = parse(f);
            if (d != null) {
                collect(d.getDocumentElement(), f, vars, server, serverFile, out);
            }
        }
        if (server != null) {
            NodeList contexts = server.getElementsByTagName("Context");
            for (int i = 0; i < contexts.getLength(); i++) {
                collect((Element) contexts.item(i), serverFile, vars, server, serverFile, out);
            }
        }
        return out;
    }

    private static void collect(Element root, Path file, Properties vars, Document server, Path serverFile, Map<String, DataSource> out) {
        NodeList rs = root.getElementsByTagName("Resource");
        for (int i = 0; i < rs.getLength(); i++) {
            Element r = (Element) rs.item(i);
            if (!insideGlobals(r)) {
                DataSource ds = of(r, file, vars);
                if (ds != null) {
                    out.putIfAbsent(shortName(r.getAttribute("name")), ds);
                }
            }
        }
        NodeList links = root.getElementsByTagName("ResourceLink");
        for (int i = 0; i < links.getLength(); i++) {
            Element l = (Element) links.item(i);
            String g = l.getAttribute("global");
            if (server != null && g != null && !g.isBlank()) {
                DataSource ds = global(server, g, serverFile, vars);
                if (ds != null) {
                    out.putIfAbsent(shortName(l.getAttribute("name")), ds);
                }
            }
        }
    }

    /** A JNDI name without its java:comp/env/ (or java:/) prefix, as the application server's MBeans show it. */
    public static String shortName(String n) {
        String t = n == null ? "" : n.trim();
        for (String p : new String[] {"java:comp/env/", "java:/", "java:"}) {
            if (t.startsWith(p)) {
                return t.substring(p.length());
            }
        }
        return t;
    }

    /** The Tomcat folder of a server log folder (its parent, when that has conf/); null otherwise. */
    public static String serverFolderOfLogs(String serverLogDir) {
        if (serverLogDir == null || serverLogDir.isBlank()) {
            return null;
        }
        Path p = Path.of(serverLogDir.trim()).toAbsolutePath().normalize().getParent();
        return p != null && Files.isDirectory(p.resolve("conf")) ? p.toString() : null;
    }

    static DataSource inConf(Path conf) {
        Properties vars = catalinaProperties(conf);
        Document server = parse(conf.resolve("server.xml"));
        List<Path> files = new ArrayList<>();
        files.add(conf.resolve("context.xml"));
        files.addAll(hostContexts(conf));
        for (Path f : files) {
            Document d = parse(f);
            if (d == null) {
                continue;
            }
            DataSource ds = resource(d.getDocumentElement(), f, vars, server, conf.resolve("server.xml"));
            if (ds != null) {
                return ds;
            }
        }
        if (server != null) {
            // a Context in server.xml, then a global resource of the same name
            NodeList contexts = server.getElementsByTagName("Context");
            for (int i = 0; i < contexts.getLength(); i++) {
                DataSource ds = resource((Element) contexts.item(i), conf.resolve("server.xml"), vars, server, conf.resolve("server.xml"));
                if (ds != null) {
                    return ds;
                }
            }
            return global(server, NAME, conf.resolve("server.xml"), vars);
        }
        return null;
    }

    /** A Resource named jdbc/EBX_REPOSITORY under this element, or a ResourceLink of that name to a global one. */
    private static DataSource resource(Element root, Path file, Properties vars, Document server, Path serverFile) {
        NodeList rs = root.getElementsByTagName("Resource");
        for (int i = 0; i < rs.getLength(); i++) {
            Element r = (Element) rs.item(i);
            if (isName(r.getAttribute("name")) && !insideGlobals(r)) {
                return of(r, file, vars);
            }
        }
        NodeList links = root.getElementsByTagName("ResourceLink");
        for (int i = 0; i < links.getLength(); i++) {
            Element l = (Element) links.item(i);
            if (isName(l.getAttribute("name")) && server != null) {
                String g = l.getAttribute("global");
                DataSource ds = global(server, g == null || g.isBlank() ? NAME : g, serverFile, vars);
                if (ds != null) {
                    return ds;
                }
            }
        }
        return null;
    }

    private static DataSource global(Document server, String name, Path file, Properties vars) {
        NodeList globals = server.getElementsByTagName("GlobalNamingResources");
        for (int g = 0; g < globals.getLength(); g++) {
            NodeList rs = ((Element) globals.item(g)).getElementsByTagName("Resource");
            for (int i = 0; i < rs.getLength(); i++) {
                Element r = (Element) rs.item(i);
                if (name.equals(r.getAttribute("name")) || (NAME.equals(name) && isName(r.getAttribute("name")))) {
                    return of(r, file, vars);
                }
            }
        }
        return null;
    }

    private static boolean insideGlobals(Element e) {
        for (Node n = e.getParentNode(); n != null; n = n.getParentNode()) {
            if ("GlobalNamingResources".equals(n.getNodeName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isName(String n) {
        if (n == null) {
            return false;
        }
        String t = n.trim();
        return t.equals(NAME) || t.equals("java:comp/env/" + NAME) || t.equals("java:/" + NAME) || t.equals("java:" + NAME);
    }

    private static DataSource of(Element r, Path file, Properties vars) {
        String url = attr(r, vars, "url", "jdbcUrl", "URL");
        if (url == null) {
            return null;
        }
        return new DataSource(url, attr(r, vars, "username", "user", "userName"), attr(r, vars, "password"),
                attr(r, vars, "driverClassName", "driverClass"), file.toString().replace('\\', '/'));
    }

    private static String attr(Element r, Properties vars, String... names) {
        for (String n : names) {
            if (r.hasAttribute(n)) {
                String v = expand(r.getAttribute(n), vars);
                return v == null || v.isBlank() ? null : v.trim();
            }
        }
        return null;
    }

    private static String expand(String v, Properties vars) {
        if (v == null || !v.contains("${")) {
            return v;
        }
        Matcher m = PLACEHOLDER.matcher(v);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String k = m.group(1);
            String rep = vars.getProperty(k, System.getProperty(k, m.group()));
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static List<Path> hostContexts(Path conf) {
        List<Path> out = new ArrayList<>();
        Path engine = conf.resolve("Catalina");
        if (!Files.isDirectory(engine)) {
            return out;
        }
        try (DirectoryStream<Path> hosts = Files.newDirectoryStream(engine, Files::isDirectory)) {
            for (Path h : hosts) {
                try (DirectoryStream<Path> xs = Files.newDirectoryStream(h, "*.xml")) {
                    List<Path> l = new ArrayList<>();
                    xs.forEach(l::add);
                    // ebx.xml first: the context of EBX itself
                    l.sort((a, b) -> Boolean.compare(!a.getFileName().toString().equalsIgnoreCase("ebx.xml"), !b.getFileName().toString().equalsIgnoreCase("ebx.xml")));
                    out.addAll(l);
                }
            }
        } catch (Exception e) {
            // not readable: nothing from there
        }
        return out;
    }

    private static Properties catalinaProperties(Path conf) {
        Properties p = new Properties();
        Path f = conf.resolve("catalina.properties");
        if (Files.isReadable(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.ISO_8859_1)) {
                p.load(r);
            } catch (Exception e) {
                // placeholders stay as written
            }
        }
        p.putIfAbsent("catalina.base", conf.getParent().toString());
        return p;
    }

    private static Document parse(Path f) {
        if (!Files.isReadable(f)) {
            return null;
        }
        try (InputStream in = Files.newInputStream(f)) {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
            DocumentBuilder b = dbf.newDocumentBuilder();
            b.setErrorHandler(new DefaultHandler());
            return b.parse(in);
        } catch (Exception e) {
            return null;
        }
    }
}
