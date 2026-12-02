package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.management.Attribute;
import javax.management.AttributeList;
import javax.management.DynamicMBean;
import javax.management.MBeanAttributeInfo;
import javax.management.MBeanInfo;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tomcat, JBoss EAP / WildFly and Liberty: recognizing each one and reading its request threads, connectors,
 * sessions and connection pools. The MBeans are stand-ins with the names and attributes each server registers
 * (JBoss names checked against WildFly 36, the open-source base of JBoss EAP 8).
 */
class AppServerTest {

    @TempDir
    Path dir;

    /** An MBean with fixed attribute values. */
    static final class Fake implements DynamicMBean {
        private final Map<String, Object> values;

        Fake(Object... kv) {
            values = new LinkedHashMap<>();
            for (int i = 0; i < kv.length; i += 2) {
                values.put((String) kv[i], kv[i + 1]);
            }
        }

        public Object getAttribute(String name) {
            if (!values.containsKey(name)) {
                throw new IllegalArgumentException(name);
            }
            return values.get(name);
        }

        public void setAttribute(Attribute attribute) { }

        public AttributeList getAttributes(String[] names) {
            AttributeList l = new AttributeList();
            for (String n : names) {
                l.add(new Attribute(n, values.get(n)));
            }
            return l;
        }

        public AttributeList setAttributes(AttributeList attributes) { return new AttributeList(); }

        public Object invoke(String action, Object[] params, String[] signature) { return null; }

        public MBeanInfo getMBeanInfo() {
            MBeanAttributeInfo[] a = values.keySet().stream().map(k -> new MBeanAttributeInfo(k, "java.lang.Object", k, true, false, false))
                    .toArray(MBeanAttributeInfo[]::new);
            return new MBeanInfo(Fake.class.getName(), "test", a, null, null, null);
        }
    }

    private static MBeanServer server(Object... nameAndBean) throws Exception {
        MBeanServer s = MBeanServerFactory.newMBeanServer();
        for (int i = 0; i < nameAndBean.length; i += 2) {
            s.registerMBean(nameAndBean[i + 1], new ObjectName((String) nameAndBean[i]));
        }
        return s;
    }

    /** Connectors on a shared executor, or not started yet, answer -1 busy threads: never a negative total. */
    @Test
    void tomcatNeverShowsNegativeThreads() throws Exception {
        MBeanServer starting = server(
                "Catalina:type=ThreadPool,name=\"http-nio-9999\"", new Fake("currentThreadsBusy", -1, "maxThreads", 200),
                "Catalina:type=ThreadPool,name=\"ajp-nio-9009\"", new Fake("currentThreadsBusy", -1, "maxThreads", 200));
        assertThat(JmxProbe.requestThreads(starting, AppServer.TOMCAT)).isNull();
        MBeanServer shared = server(
                "Catalina:type=ThreadPool,name=\"http-nio-8080\"", new Fake("currentThreadsBusy", -1, "maxThreads", 150),
                "Catalina:type=ThreadPool,name=\"https-nio-8443\"", new Fake("currentThreadsBusy", -1, "maxThreads", 150),
                "Catalina:type=Executor,name=tomcatThreadPool", new Fake("activeCount", 6, "maxThreads", 150));
        assertThat(JmxProbe.requestThreads(shared, AppServer.TOMCAT)).containsExactly(6, 150);
    }

    @Test
    void tomcat() throws Exception {
        MBeanServer s = server(
                "Catalina:type=Server", new Fake("serverInfo", "Apache Tomcat/10.1.34"),
                "Catalina:type=ThreadPool,name=\"http-nio-8080\"", new Fake("currentThreadsBusy", 4, "maxThreads", 200),
                "Catalina:type=Connector,port=8080", new Fake("protocol", "HTTP/1.1", "secure", false, "scheme", "http"),
                "Catalina:type=Connector,port=8009", new Fake("protocol", "AJP/1.3", "secure", false, "scheme", "http"),
                "Catalina:type=GlobalRequestProcessor,name=\"http-nio-8080\"", new Fake("requestCount", 12, "errorCount", 1, "processingTime", 300L, "maxTime", 90L),
                "Catalina:type=Manager,host=localhost,context=/ebx", new Fake("activeSessions", 3),
                "Catalina:type=DataSource,host=localhost,context=/ebx,class=javax.sql.DataSource,name=\"jdbc/ebx\"", new Fake("numActive", 2, "numIdle", 3, "maxTotal", 20));
        assertThat(AppServer.fromMBeans(s)).isEqualTo(AppServer.TOMCAT);
        assertThat(JmxProbe.requestThreads(s, AppServer.TOMCAT)).containsExactly(4, 200);
        assertThat(JmxProbe.serverVersion(s, AppServer.TOMCAT)).isEqualTo("Apache Tomcat/10.1.34");
        assertThat(AppServer.httpPorts(s)).containsExactly(8080);
        assertThat(JmxProbe.requests(s, AppServer.TOMCAT)).singleElement().satisfies(r -> {
            assertThat(r.requestCount()).isEqualTo(12);
            assertThat(r.processingTimeMs()).isEqualTo(300);
        });
        assertThat(JmxProbe.sessions(s, AppServer.TOMCAT)).isEqualTo(3);
        assertThat(JmxProbe.connectionPools(s, AppServer.TOMCAT)).singleElement()
                .isEqualTo(new Snapshot.ConnectionPool("jdbc/ebx", 2, 3, 20));
    }

    @Test
    void jboss() throws Exception {
        MBeanServer s = server(
                "jboss.as:management-root=server", new Fake("productName", "JBoss EAP", "productVersion", "8.0.0.GA"),
                "org.xnio:type=Xnio,provider=\"nio\",worker=\"default\"", new Fake("BusyWorkerThreadCount", 5, "MaxWorkerPoolSize", 64),
                "org.xnio:type=Xnio,provider=\"nio\",worker=\"default\",address=\"/127.0.0.1:8080\"", new Fake("ConnectionCount", 2),
                "org.xnio:type=Xnio,provider=\"nio\",worker=\"management\"", new Fake("BusyWorkerThreadCount", 1, "MaxWorkerPoolSize", 10),
                "jboss.as:subsystem=undertow,server=default-server,http-listener=default",
                new Fake("worker", "default", "socketBinding", "http", "requestCount", 10L, "errorCount", 2L, "processingTime", 5_000_000_000L, "maxProcessingTime", 900_000_000L),
                "jboss.as:subsystem=undertow,server=default-server,https-listener=https",
                new Fake("worker", "default", "socketBinding", "https", "requestCount", 0L, "errorCount", 0L, "processingTime", 0L, "maxProcessingTime", 0L),
                "jboss.as:socket-binding-group=standard-sockets,socket-binding=http", new Fake("boundPort", 8080),
                "jboss.as:socket-binding-group=standard-sockets,socket-binding=https", new Fake("boundPort", 8443),
                "jboss.as:deployment=ebx.ear,subdeployment=ebx.war,subsystem=undertow", new Fake("activeSessions", 2),
                "jboss.as:deployment=ebx-ui.war,subsystem=undertow", new Fake("activeSessions", 1),
                "jboss.as:subsystem=undertow", new Fake("statisticsEnabled", true),
                "jboss.as:subsystem=datasources,data-source=EbxDS,statistics=pool", new Fake("InUseCount", 3, "AvailableCount", 17, "IdleCount", 1));
        assertThat(AppServer.fromMBeans(s)).isEqualTo(AppServer.JBOSS);
        // the worker of the HTTP listeners only: not the management one, not the per-address MBean
        assertThat(JmxProbe.requestThreads(s, AppServer.JBOSS)).containsExactly(5, 64);
        assertThat(JmxProbe.serverVersion(s, AppServer.JBOSS)).isEqualTo("JBoss EAP 8.0.0.GA");
        assertThat(AppServer.httpPorts(s)).containsExactly(8080, 8443);
        assertThat(JmxProbe.requests(s, AppServer.JBOSS)).first().satisfies(r -> {
            assertThat(r.connector()).isEqualTo("default");
            assertThat(r.requestCount()).isEqualTo(10);
            assertThat(r.errorCount()).isEqualTo(2);
            assertThat(r.processingTimeMs()).isEqualTo(5000);   // Undertow counts nanoseconds
            assertThat(r.maxTimeMs()).isEqualTo(900);
        });
        assertThat(JmxProbe.sessions(s, AppServer.JBOSS)).isEqualTo(3);
        assertThat(JmxProbe.connectionPools(s, AppServer.JBOSS)).singleElement()
                .isEqualTo(new Snapshot.ConnectionPool("EbxDS", 3, 1, 20));
    }

    @Test
    void liberty() throws Exception {
        MBeanServer s = server(
                "WebSphere:feature=kernel,name=ServerInfo", new Fake("LibertyVersion", "25.0.0.10", "Name", "ebxServer"),
                "WebSphere:type=ThreadPoolStats,name=Default Executor", new Fake("PoolName", "Default Executor", "ActiveThreads", 3, "PoolSize", 8),
                "WebSphere:type=ServletStats,name=ebx.com.orchestranetworks.Servlet", new Fake("AppName", "ebx", "RequestCount", 10L, "ResponseTime", 2_000_000d),
                "WebSphere:type=ServletStats,name=ebx.Other", new Fake("AppName", "ebx", "RequestCount", 5L, "ResponseTime", 4_000_000d),
                "WebSphere:type=SessionStats,name=default_host/ebx", new Fake("LiveCount", 4L, "ActiveCount", 1L),
                "WebSphere:type=ConnectionPoolStats,name=jdbc/ebx", new Fake("ManagedConnectionCount", 6L, "FreeConnectionCount", 2L),
                "WebSphere:feature=channelfw,type=endpoint,name=defaultHttpEndpoint-ssl", new Fake("Port", 9443, "Host", "*"),
                "WebSphere:feature=channelfw,type=endpoint,name=defaultHttpEndpoint", new Fake("Port", 9080, "Host", "*"));
        assertThat(AppServer.fromMBeans(s)).isEqualTo(AppServer.LIBERTY);
        // Liberty's executor has no fixed maximum
        assertThat(JmxProbe.requestThreads(s, AppServer.LIBERTY)).containsExactly(3, 0);
        assertThat(JmxProbe.serverVersion(s, AppServer.LIBERTY)).isEqualTo("Liberty 25.0.0.10");
        assertThat(AppServer.httpPorts(s)).containsExactly(9080, 9443);
        assertThat(JmxProbe.requests(s, AppServer.LIBERTY)).singleElement().satisfies(r -> {
            assertThat(r.connector()).isEqualTo("ebx");
            assertThat(r.requestCount()).isEqualTo(15);
            assertThat(r.processingTimeMs()).isEqualTo(40);
        });
        assertThat(JmxProbe.sessions(s, AppServer.LIBERTY)).isEqualTo(4);
        assertThat(JmxProbe.connectionPools(s, AppServer.LIBERTY)).singleElement()
                .isEqualTo(new Snapshot.ConnectionPool("jdbc/ebx", 4, 2, null));
    }

    @Test
    void recognizedFromSystemProperties() throws Exception {
        Properties t = new Properties();
        t.setProperty("catalina.base", dir.toString());
        assertThat(AppServer.fromProperties(t)).isEqualTo(AppServer.TOMCAT);

        Path base = Files.createDirectories(dir.resolve("standalone/log")).getParent();
        Properties j = new Properties();
        j.setProperty("jboss.home.dir", dir.toString());
        j.setProperty("jboss.server.base.dir", base.toString());
        assertThat(AppServer.fromProperties(j)).isEqualTo(AppServer.JBOSS);
        assertThat(AppServer.JBOSS.logDir(j)).isEqualTo(base.resolve("log").toString());
        assertThat(AppServer.JBOSS.baseDir(j)).isEqualTo(base.toString());

        Path out = Files.createDirectories(dir.resolve("wlp/usr/servers/ebxServer/logs")).getParent();
        Properties l = new Properties();
        l.setProperty("sun.java.command", dir.resolve("wlp/bin/tools/ws-server.jar") + " ebxServer");
        l.setProperty("wlp.user.dir", dir.resolve("wlp/usr").toString());
        assertThat(AppServer.fromProperties(l)).isEqualTo(AppServer.LIBERTY);
        assertThat(AppServer.LIBERTY.logDir(l)).isEqualTo(out.resolve("logs").toString());

        Properties plain = new Properties();
        plain.setProperty("sun.java.command", "com.example.Main");
        assertThat(AppServer.fromProperties(plain)).isNull();
    }

    @Test
    void recognizedFromTheLogFolderOrSetInTheProperties() throws Exception {
        Path tomcat = Files.createDirectories(dir.resolve("t"));
        Files.writeString(tomcat.resolve("catalina.2026-11-12.log"), "");
        Path jboss = Files.createDirectories(dir.resolve("j"));
        Files.writeString(jboss.resolve("server.log"), "");
        Path liberty = Files.createDirectories(dir.resolve("l"));
        Files.writeString(liberty.resolve("messages.log"), "");
        Files.writeString(liberty.resolve("console.log"), "");
        assertThat(AppServer.fromLogDir(tomcat)).isEqualTo(AppServer.TOMCAT);
        assertThat(AppServer.fromLogDir(jboss)).isEqualTo(AppServer.JBOSS);
        assertThat(AppServer.fromLogDir(liberty)).isEqualTo(AppServer.LIBERTY);

        ObsConfig.Instance in = new ObsConfig.Instance();
        in.getServer().setLogDir(jboss.toString());
        assertThat(AppServer.resolve(in, null)).isEqualTo(AppServer.JBOSS);
        assertThat(AppServer.resolve(in, AppServer.LIBERTY)).isEqualTo(AppServer.LIBERTY);   // JMX knows better than file names
        in.getServer().setType("WildFly");
        assertThat(AppServer.resolve(in, AppServer.LIBERTY)).isEqualTo(AppServer.JBOSS);     // what is set wins
        assertThat(AppServer.resolve(new ObsConfig.Instance(), null)).isEqualTo(AppServer.TOMCAT);
        assertThat(java.util.Arrays.asList(AppServer.of("open-liberty"), AppServer.of("eap"), AppServer.of("auto")))
                .containsExactly(AppServer.LIBERTY, AppServer.JBOSS, null);
    }

    @Test
    void libertyLocalConnectorAddressFile() throws Exception {
        Path logs = Files.createDirectories(dir.resolve("logs/state")).getParent();
        Files.writeString(logs.resolve("state/com.ibm.ws.jmx.local.address"), "service:jmx:rmi://127.0.0.1:40123/stub/rO0AB\n");
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.getJmx().setLocal(true);
        in.getJmx().setLocalMatch(dir.toString());
        assertThat(JmxProbe.libertyLocalAddress(in)).isEqualTo("service:jmx:rmi://127.0.0.1:40123/stub/rO0AB");
        in.getJmx().setLocalMatch(null);
        in.getServer().setLogDir(logs.toString());
        assertThat(JmxProbe.libertyLocalAddress(in)).startsWith("service:jmx:rmi://");
        in.getServer().setType("tomcat");
        assertThat(JmxProbe.libertyLocalAddress(in)).isNull();
    }
}
