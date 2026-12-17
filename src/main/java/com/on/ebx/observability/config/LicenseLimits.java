package com.on.ebx.observability.config;

/**
 * When the EBX license of one environment raises alerts (obs.instances[n].license.*): days left from which it is a
 * warning, and from which it is critical, for an evaluation or trial license and for any other (enterprise) license.
 * Empty values use obs.thresholds.license-* (defaults: trial 15 and 7 days, enterprise 180 and 60 days).
 */
public class LicenseLimits {

    private Integer warningDays;
    private Integer criticalDays;
    private Integer trialWarningDays;
    private Integer trialCriticalDays;

    /** Whether any limit is set for this environment. */
    public boolean configured() {
        return warningDays != null || criticalDays != null || trialWarningDays != null || trialCriticalDays != null;
    }

    /**
     * The warning and critical days for a license of this kind: this environment's, else the global ones.
     *
     * @return { warning days, critical days }
     */
    public int[] effective(ObsConfig.Thresholds global, boolean trial) {
        if (trial) {
            return new int[] {trialWarningDays != null ? trialWarningDays : global.getLicenseTrialWarningDays(),
                    trialCriticalDays != null ? trialCriticalDays : global.getLicenseTrialCriticalDays()};
        }
        return new int[] {warningDays != null ? warningDays : global.getLicenseWarningDays(),
                criticalDays != null ? criticalDays : global.getLicenseCriticalDays()};
    }

    public Integer getWarningDays() { return warningDays; }
    public void setWarningDays(Integer warningDays) { this.warningDays = warningDays; }
    public Integer getCriticalDays() { return criticalDays; }
    public void setCriticalDays(Integer criticalDays) { this.criticalDays = criticalDays; }
    public Integer getTrialWarningDays() { return trialWarningDays; }
    public void setTrialWarningDays(Integer trialWarningDays) { this.trialWarningDays = trialWarningDays; }
    public Integer getTrialCriticalDays() { return trialCriticalDays; }
    public void setTrialCriticalDays(Integer trialCriticalDays) { this.trialCriticalDays = trialCriticalDays; }
}
