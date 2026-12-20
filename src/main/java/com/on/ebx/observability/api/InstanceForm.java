package com.on.ebx.observability.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.on.ebx.observability.config.LicenseLimits;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxTls;

import java.util.Locale;

import static com.on.ebx.observability.api.Forms.trim;

/** One EBX environment as the environment wizard (and the first-run setup) sends it. */
public record InstanceForm(String id, String environment, String baseUrl, String user, String password, String logs,
                           String logDir, String ebxProperties, Boolean enabled, Boolean databaseEnabled, String databaseSource,
                           String databaseUrl, String databaseUser, String databasePassword,
                           @JsonAlias("tomcatLogDir") String serverLogDir,
                           Boolean jmxEnabled, Boolean jmxLocal, String jmxLocalMatch, Integer jmxLocalHttpPort, String jmxUrl, String jmxHost,
                           Integer jmxPort, String jmxUser, String jmxPassword, String label, String serverType, String jmxClientJar,
                           String tlsCertificate, String repositoryDir, Boolean diskTest, LicenseLimits license) {

    /** Without license limits (the first-run setup keeps what is saved). */
    public InstanceForm(String id, String environment, String baseUrl, String user, String password, String logs,
                        String logDir, String ebxProperties, Boolean enabled, Boolean databaseEnabled, String databaseSource,
                        String databaseUrl, String databaseUser, String databasePassword, String serverLogDir,
                        Boolean jmxEnabled, Boolean jmxLocal, String jmxLocalMatch, Integer jmxLocalHttpPort, String jmxUrl, String jmxHost,
                        Integer jmxPort, String jmxUser, String jmxPassword, String label, String serverType, String jmxClientJar,
                        String tlsCertificate, String repositoryDir, Boolean diskTest) {
        this(id, environment, baseUrl, user, password, logs, logDir, ebxProperties, enabled, databaseEnabled, databaseSource, databaseUrl,
                databaseUser, databasePassword, serverLogDir, jmxEnabled, jmxLocal, jmxLocalMatch, jmxLocalHttpPort, jmxUrl, jmxHost, jmxPort,
                jmxUser, jmxPassword, label, serverType, jmxClientJar, tlsCertificate, repositoryDir, diskTest, null);
    }

    /** The same form with the id and name the service settled on. */
    public InstanceForm withIdAndLabel(String newId, String newLabel) {
        return new InstanceForm(newId, environment, baseUrl, user, password, logs, logDir, ebxProperties, enabled, databaseEnabled,
                databaseSource, databaseUrl, databaseUser, databasePassword, serverLogDir, jmxEnabled, jmxLocal, jmxLocalMatch,
                jmxLocalHttpPort, jmxUrl, jmxHost, jmxPort, jmxUser, jmxPassword, newLabel, serverType, jmxClientJar, tlsCertificate,
                repositoryDir, diskTest, license);
    }

    /** The same form with this database password (a found one, put back on the server: FoundSecrets). */
    public InstanceForm withDatabasePassword(String newPassword) {
        return new InstanceForm(id, environment, baseUrl, user, password, logs, logDir, ebxProperties, enabled, databaseEnabled,
                databaseSource, databaseUrl, databaseUser, newPassword, serverLogDir, jmxEnabled, jmxLocal, jmxLocalMatch,
                jmxLocalHttpPort, jmxUrl, jmxHost, jmxPort, jmxUser, jmxPassword, label, serverType, jmxClientJar, tlsCertificate,
                repositoryDir, diskTest, license);
    }

    public ObsConfig.Instance toInstance() {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId(trim(id));
        in.setLabel(trim(label));
        in.setEnvironment(trim(environment) == null ? "custom" : trim(environment).toLowerCase());
        in.setBaseUrl(trim(baseUrl));
        String fp = trim(tlsCertificate) == null ? null : EbxTls.normalise(tlsCertificate);
        if (trim(tlsCertificate) != null && fp == null) {
            throw new IllegalArgumentException("The trusted certificate must be a SHA-256 fingerprint (64 hexadecimal digits).");
        }
        // only an https:// address has a certificate
        in.setTlsCertificate(in.getBaseUrl() != null && in.getBaseUrl().toLowerCase(Locale.ROOT).startsWith("https:") ? fp : null);
        in.setUser(trim(user));
        in.setPassword(trim(password));
        in.setLogs(trim(logDir) != null ? "shared-folder" : (trim(logs) == null ? "none" : trim(logs)));
        in.setLogDir(trim(logDir));
        in.setEbxProperties(trim(ebxProperties));
        in.setEnabled(enabled == null || enabled);
        ObsConfig.Database db = new ObsConfig.Database();
        db.setEnabled(databaseEnabled == null || databaseEnabled);
        db.setSource(trim(databaseSource) == null ? "auto" : trim(databaseSource));
        db.setUrl(trim(databaseUrl));
        db.setUser(trim(databaseUser));
        db.setPassword(trim(databasePassword));
        in.setDatabase(db);
        in.getServer().setLogDir(trim(serverLogDir));
        in.getServer().setType(trim(serverType) == null ? "auto" : trim(serverType));
        ObsConfig.Jmx j = in.getJmx();
        j.setEnabled(Boolean.TRUE.equals(jmxEnabled));
        j.setLocal(Boolean.TRUE.equals(jmxLocal));
        j.setLocalMatch(trim(jmxLocalMatch));
        j.setLocalHttpPort(jmxLocalHttpPort);
        j.setUrl(trim(jmxUrl));
        j.setHost(trim(jmxHost));
        j.setPort(jmxPort);
        j.setUser(trim(jmxUser));
        j.setPassword(trim(jmxPassword));
        j.setClientJar(trim(jmxClientJar));
        in.getStorage().setRepositoryDir(trim(repositoryDir));
        in.getStorage().setWriteTest(diskTest == null || diskTest);
        if (license != null) {
            in.setLicense(license);
        }
        return in;
    }
}
