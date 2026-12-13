package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** jdbc/EBX_REPOSITORY from Tomcat's context.xml or server.xml, when ebx.properties has no ebx.persistence.url. */
class JndiDataSourceReaderTest {

    private static Path tomcat() throws Exception {
        Path base = Files.createTempDirectory("obs-tomcat");
        Files.createDirectories(base.resolve("conf"));
        Files.createDirectories(base.resolve("logs"));
        return base;
    }

    @Test
    void fromContextXml() throws Exception {
        Path b = tomcat();
        Files.writeString(b.resolve("conf/context.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <Context>
                  <WatchedResource>WEB-INF/web.xml</WatchedResource>
                  <Resource name="jdbc/EBX_REPOSITORY" auth="Container" type="javax.sql.DataSource"
                            driverClassName="org.postgresql.Driver" url="jdbc:postgresql://db:5432/ebx"
                            username="ebx_ro" password="pw1" maxTotal="20"/>
                </Context>
                """);
        JndiDataSourceReader.DataSource d = JndiDataSourceReader.find(b.toString());
        assertThat(d.url()).isEqualTo("jdbc:postgresql://db:5432/ebx");
        assertThat(d.user()).isEqualTo("ebx_ro");
        assertThat(d.password()).isEqualTo("pw1");
        assertThat(d.file()).endsWith("context.xml");
    }

    @Test
    void fromServerXmlGlobalThroughResourceLinkWithPlaceholders() throws Exception {
        Path b = tomcat();
        Files.writeString(b.resolve("conf/catalina.properties"), "db.host=pg01\ndb.pwd=pw2\n");
        Files.writeString(b.resolve("conf/context.xml"), """
                <Context><ResourceLink name="jdbc/EBX_REPOSITORY" global="jdbc/ebxRepo" type="javax.sql.DataSource"/></Context>
                """);
        Files.writeString(b.resolve("conf/server.xml"), """
                <Server port="8005">
                  <GlobalNamingResources>
                    <Resource name="jdbc/ebxRepo" type="javax.sql.DataSource" url="jdbc:postgresql://${db.host}:5432/ebx" username="ebx" password="${db.pwd}"/>
                  </GlobalNamingResources>
                </Server>
                """);
        JndiDataSourceReader.DataSource d = JndiDataSourceReader.find(b.toString());
        assertThat(d.url()).isEqualTo("jdbc:postgresql://pg01:5432/ebx");
        assertThat(d.password()).isEqualTo("pw2");
        assertThat(d.file()).endsWith("server.xml");
    }

    @Test
    void fromTheEbxContextFileOrAContextInServerXml() throws Exception {
        Path b = tomcat();
        Files.createDirectories(b.resolve("conf/Catalina/localhost"));
        Files.writeString(b.resolve("conf/Catalina/localhost/ebx.xml"), """
                <Context><Resource name="jdbc/EBX_REPOSITORY" url="jdbc:sqlserver://sql01;databaseName=ebx" username="u3" password="p3"/></Context>
                """);
        assertThat(JndiDataSourceReader.find(b.toString()).url()).isEqualTo("jdbc:sqlserver://sql01;databaseName=ebx");

        Path c = tomcat();
        Files.writeString(c.resolve("conf/server.xml"), """
                <Server><Service><Engine><Host name="localhost"><Context path="/ebx">
                  <Resource name="jdbc/EBX_REPOSITORY" url="jdbc:oracle:thin:@ora:1521/EBX" username="u4" password="p4"/>
                </Context></Host></Engine></Service></Server>
                """);
        assertThat(JndiDataSourceReader.find(c.toString()).user()).isEqualTo("u4");
        // the Tomcat folder from its log folder
        assertThat(JndiDataSourceReader.serverFolderOfLogs(c.resolve("logs").toString())).isEqualTo(c.toAbsolutePath().normalize().toString());
    }

    @Test
    void noneFoundOrUnsafeXmlGivesNull() throws Exception {
        Path b = tomcat();
        Files.writeString(b.resolve("conf/context.xml"), "<Context><Resource name=\"jdbc/other\" url=\"jdbc:h2:mem:x\"/></Context>");
        assertThat(JndiDataSourceReader.find(b.toString())).isNull();
        Files.writeString(b.resolve("conf/context.xml"), """
                <?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
                <Context><Resource name="jdbc/EBX_REPOSITORY" url="&e;"/></Context>
                """);
        assertThat(JndiDataSourceReader.find(b.toString())).isNull();
        assertThat(JndiDataSourceReader.find((String) null)).isNull();
    }

    @Test
    void everyDataSourceByItsJndiName() throws Exception {
        Path b = tomcat();
        Files.writeString(b.resolve("conf/server.xml"), """
                <Server><GlobalNamingResources>
                  <Resource name="jdbc/SharedRef" type="javax.sql.DataSource" url="jdbc:postgresql://db:5432/ref" username="ref" password="r"/>
                </GlobalNamingResources></Server>
                """);
        Files.createDirectories(b.resolve("conf/Catalina/localhost"));
        Files.writeString(b.resolve("conf/Catalina/localhost/ebx.xml"), """
                <Context>
                  <Resource name="jdbc/EBX_REPOSITORY" type="javax.sql.DataSource" url="jdbc:postgresql://db:5432/ebx" username="ebx" password="e"/>
                  <Resource name="java:comp/env/jdbc/STAGING" type="javax.sql.DataSource" url="jdbc:oracle:thin:@db:1521/stg" username="stg" password="s"/>
                  <Resource name="mail/Session" type="jakarta.mail.Session" mail.smtp.host="smtp"/>
                  <ResourceLink name="jdbc/REF" global="jdbc/SharedRef" type="javax.sql.DataSource"/>
                </Context>
                """);
        java.util.Map<String, JndiDataSourceReader.DataSource> all = JndiDataSourceReader.all(b.toString());
        assertThat(all.keySet()).containsExactly("jdbc/EBX_REPOSITORY", "jdbc/STAGING", "jdbc/REF");
        assertThat(all.get("jdbc/REF").user()).isEqualTo("ref");
        assertThat(all.get("jdbc/STAGING").url()).startsWith("jdbc:oracle:");
        assertThat(JndiDataSourceReader.all(null)).isEmpty();
        assertThat(JndiDataSourceReader.shortName("java:/jdbc/X")).isEqualTo("jdbc/X");
    }
}
