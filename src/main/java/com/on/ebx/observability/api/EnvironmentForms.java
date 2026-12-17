package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConnectionRules;
import com.on.ebx.observability.config.InstanceIds;
import com.on.ebx.observability.config.LicenseLimits;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.stereotype.Component;

import java.util.List;

import static com.on.ebx.observability.api.Forms.blank;

/**
 * From the environment form to the settings of one environment: the checks of the form, the passwords left empty
 * (kept from the saved environment) and the typed ones (stored plain or ENC(...), following obs.secrets.mode).
 */
@Component
public class EnvironmentForms {

    private final ConfigService config;
    private final SecretResolver secrets;

    public EnvironmentForms(ConfigService config, SecretResolver secrets) {
        this.config = config;
        this.secrets = secrets;
    }

    /** The environment to test, not saved: a new one gets a throwaway id for the probes. */
    public ObsConfig.Instance forTest(InstanceForm form) {
        ObsConfig.Instance in = form.toInstance();
        if (blank(in.getId())) {
            in.setId("test-" + InstanceIds.slug(in.getLabel()));
        }
        keepSavedPasswords(in, config.get().findInstance(in.getId()));
        // a Test also works before the first setup has made the master key: nothing of it is saved
        in.setPassword(secrets.protectForCheck(in.getPassword()));
        in.getJmx().setPassword(secrets.protectForCheck(in.getJmx().getPassword()));
        in.getDatabase().setPassword(secrets.protectForCheck(in.getDatabase().getPassword()));
        return in;
    }

    /** The environment to save, checked; a new one gets its id from its name (it never changes afterwards). */
    public ObsConfig.Instance forSave(InstanceForm form) {
        ObsConfig.Instance in = form.toInstance();
        List<String> taken = config.get().getInstances().stream().map(ObsConfig.Instance::getId).toList();
        if (blank(in.getId())) {
            String problem = InstanceIds.labelProblem(in.getLabel());
            if (problem != null) {
                throw new IllegalArgumentException(problem);
            }
            in.setId(InstanceIds.newId(in.getLabel(), taken));
        } else if (!InstanceIds.validId(in.getId())) {
            throw new IllegalArgumentException("Id: letters, digits, - or _ (for example prod or uat-eu).");
        }
        if (!blank(in.getLabel()) && InstanceIds.labelProblem(in.getLabel()) != null) {
            throw new IllegalArgumentException(InstanceIds.labelProblem(in.getLabel()));
        }
        if (blank(in.getBaseUrl()) || !in.getBaseUrl().matches("(?i)https?://.+")) {
            throw new IllegalArgumentException("EBX URL must start with http:// or https://");
        }
        if (!blank(in.getDatabase().getUrl()) && ConnectionRules.jdbcProblem(in.getDatabase().getUrl()) != null) {
            throw new IllegalArgumentException(ConnectionRules.jdbcProblem(in.getDatabase().getUrl()));
        }
        if (ConnectionRules.clientJarProblem(in.getJmx().getClientJar()) != null) {
            throw new IllegalArgumentException(ConnectionRules.clientJarProblem(in.getJmx().getClientJar()));
        }
        licenseProblem(in.getLicense());
        ObsConfig.Instance existing = config.get().findInstance(in.getId());
        keepSavedPasswords(in, existing);
        if (existing != null && existing.getDatabase() != null && blank(in.getDatabase().getPassword())) {
            in.getDatabase().setPassword(existing.getDatabase().getPassword());
        }
        if (existing != null && existing.getServer() != null) {
            in.getServer().setAccessLog(existing.getServer().isAccessLog());
        }
        protect(in);
        if (existing != null) {
            // set elsewhere, not in this wizard: the standby (Failover tab), alerts on or off (on the environment), timings
            // a form that does not send the disk settings at all (the first-run setup) keeps the saved ones; the wizard
            // sends them (the folder empty when it was cleared)
            if (form.repositoryDir() == null && form.diskTest() == null) {
                in.setStorage(existing.getStorage());
            }
            in.setStandby(existing.getStandby());
            in.setAlerting(existing.getAlerting());
            in.setTimeout(existing.getTimeout());
            in.setSlowThreshold(existing.getSlowThreshold());
            in.setTimezone(existing.getTimezone());
            if (form.license() == null) {
                in.setLicense(existing.getLicense());
            }
        }
        return in;
    }

    /** License limits of an environment: days from 0 to 3650, the warning at least the critical level, for each kind. */
    static void licenseProblem(LicenseLimits l) {
        if (l == null) {
            return;
        }
        for (Integer d : new Integer[] {l.getWarningDays(), l.getCriticalDays(), l.getTrialWarningDays(), l.getTrialCriticalDays()}) {
            if (d != null && (d < 0 || d > 3650)) {
                throw new IllegalArgumentException("License days are from 0 to 3650.");
            }
        }
        if (l.getWarningDays() != null && l.getCriticalDays() != null && l.getWarningDays() < l.getCriticalDays()
                || l.getTrialWarningDays() != null && l.getTrialCriticalDays() != null && l.getTrialWarningDays() < l.getTrialCriticalDays()) {
            throw new IllegalArgumentException("A license warning comes before it turns critical: give the warning at least as many days.");
        }
    }

    /** An empty password box keeps the saved password. */
    private static void keepSavedPasswords(ObsConfig.Instance in, ObsConfig.Instance existing) {
        if (existing == null) {
            return;
        }
        if (blank(in.getPassword())) {
            in.setPassword(existing.getPassword());
        }
        if (blank(in.getJmx().getPassword()) && existing.getJmx() != null) {
            in.getJmx().setPassword(existing.getJmx().getPassword());
        }
    }

    /** Typed passwords are saved as plain text or ENC(...), following obs.secrets.mode. */
    private void protect(ObsConfig.Instance in) {
        in.setPassword(secrets.protect(in.getPassword()));
        in.getJmx().setPassword(secrets.protect(in.getJmx().getPassword()));
        in.getDatabase().setPassword(secrets.protect(in.getDatabase().getPassword()));
    }
}
