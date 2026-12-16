package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The weekly health summary (obs.notify.weekly-summary, "MON 08:00"): per environment, the critical alerts and
 * warnings of the last 7 days and what is still open, and the alerts that sent the most messages. Sent once a week to
 * the destinations and people that asked for it.
 */
final class WeeklySummary {

    private static final Logger LOG = LoggerFactory.getLogger(WeeklySummary.class);
    private static final String SERVICE = "_service";
    private static final String PREF = "weekly-summary-sent";

    private final ObsStore store;
    private final People people;
    private final Senders senders;
    private final DeliveryLog log;
    /** the week the summary was last sent (also kept in the store, for restarts) */
    private volatile String sentWeek;

    WeeklySummary(ObsStore store, People people, Senders senders, DeliveryLog log) {
        this.store = store;
        this.people = people;
        this.senders = senders;
        this.log = log;
    }

    /** Sends the summary when its time of the week has come and it was not sent this week. */
    void maybeSend(ObsConfig cfg, Instant now, Consumer<Runnable> sender) {
        ZonedDateTime at = when(cfg.getNotify().inUse().getWeeklySummary(), now);
        ZonedDateTime zoned = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
        if (at == null || zoned.isBefore(at) || zoned.isAfter(at.plusHours(12))) {
            return;
        }
        String week = zoned.get(IsoFields.WEEK_BASED_YEAR) + "-W" + zoned.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        if (week.equals(sentWeek) || week.equals(store.pref(SERVICE, PREF))) {
            sentWeek = week;
            return;
        }
        sentWeek = week;
        List<Audience.Recipient> to = recipients(cfg);
        if (to.isEmpty()) {
            store.savePref(SERVICE, PREF, week);
            return;
        }
        List<Alert> alerts = store.alerts(null, null, 1000);
        List<ObsStore.Delivery> sent = store.deliveries(24 * 7, 20000);
        LOG.info("WEEKLY SUMMARY to {} recipient(s)", to.size());
        for (Audience.Recipient r : to) {
            Summaries.Text t = build(Texts.of(r.language()), Links.of(cfg), cfg, alerts, sent, now);
            sender.accept(() -> {
                if (r.byEmail()) {
                    log.recordOther("WEEKLY", r.label(), NotifyPlan.EMAIL, r.via(), senders.email(cfg,
                            new Senders.Email(List.of(r.email()), t.subject(), t.text(), t.html(), null, null, Map.of("X-EBX-Event", "WEEKLY")), "service"));
                } else {
                    log.recordOther("WEEKLY", r.label(), r.channel(), r.via(), senders.webhook(r.target(),
                            new Payloads.Message(t.subject(), t.text(), "WARNING", "WEEKLY", null, null, null), "service"));
                }
            });
        }
        // marked once the messages are on their way (a restart before this sends it again rather than never)
        store.savePref(SERVICE, PREF, week);
    }

    /** This week's time of the summary ("MON 08:00"), or null when off or unreadable. */
    static ZonedDateTime when(String setting, Instant now) {
        if (setting == null || setting.isBlank()) {
            return null;
        }
        String[] p = setting.trim().toUpperCase(Locale.ROOT).split("\\s+");
        if (p.length != 2) {
            return null;
        }
        DayOfWeek day = null;
        for (DayOfWeek d : DayOfWeek.values()) {
            if (p[0].length() >= 3 && d.name().startsWith(p[0].substring(0, 3))) {
                day = d;
            }
        }
        try {
            LocalTime time = LocalTime.parse(p[1].length() == 4 ? "0" + p[1] : p[1]);
            ZonedDateTime z = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
            return day == null ? null : z.with(day).with(time);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** The destinations and people that asked for the summary, each address once. */
    private List<Audience.Recipient> recipients(ObsConfig cfg) {
        Audience a = new Audience(cfg, people, ZonedDateTime.now(ZoneId.systemDefault()));
        Map<String, Audience.Recipient> out = new LinkedHashMap<>();
        for (NotifyPlan.Target t : a.plan().destinations()) {
            if (t.weekly()) {
                a.resolve(t.name()).forEach(r -> out.putIfAbsent(r.key(), r));
            }
        }
        for (People.Person p : people.all(cfg)) {
            if (p.weeklySummary()) {
                Audience.Recipient r = a.person(p, p.name());
                out.putIfAbsent(r.key(), r);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** The summary in one language. */
    static Summaries.Text build(Texts t, Links links, ObsConfig cfg, List<Alert> alerts, List<ObsStore.Delivery> sent, Instant now) {
        Instant since = now.minus(Duration.ofDays(7));
        Map<String, int[]> byEnv = new LinkedHashMap<>();
        int crit = 0;
        int warn = 0;
        for (Alert a : alerts) {
            boolean recent = a.getFirstSeen() != null && a.getFirstSeen().isAfter(since);
            boolean open = a.getStatus() == Alert.Status.OPEN;
            if (!recent && !open) {
                continue;
            }
            int[] c = byEnv.computeIfAbsent(a.getInstance(), k -> new int[3]);
            if (recent && a.getSeverity() == Alert.Severity.CRITICAL) {
                c[0]++;
                crit++;
            } else if (recent) {
                c[1]++;
                warn++;
            }
            if (open) {
                c[2]++;
            }
        }
        StringBuilder text = new StringBuilder(t.t("weekly.intro")).append("\n\n");
        StringBuilder html = new StringBuilder(Summaries.start()).append("<p>").append(Html.esc(t.t("weekly.intro"))).append("</p><ul>");
        if (byEnv.isEmpty()) {
            text.append(t.t("weekly.quiet")).append('\n');
            html.append("<li>").append(Html.esc(t.t("weekly.quiet"))).append("</li>");
        }
        byEnv.forEach((env, c) -> {
            ObsConfig.Instance in = cfg.findInstance(env);
            String line = t.t("weekly.env", in == null ? env : MessageText.envName(in), c[0], c[1], c[2]);
            text.append("- ").append(line).append('\n');
            html.append("<li>").append(Html.esc(line)).append("</li>");
        });
        html.append("</ul>");
        noisiest(t, cfg, sent, text, html);
        return Summaries.finish(t, links, t.t("weekly.subject", cfg.appName(), crit, warn), text, html);
    }

    /** The five alerts that sent the most messages this week. */
    private static void noisiest(Texts t, ObsConfig cfg, List<ObsStore.Delivery> sent, StringBuilder text, StringBuilder html) {
        Map<String, Integer> count = new LinkedHashMap<>();
        for (ObsStore.Delivery d : sent) {
            if (d.ruleKey() != null) {
                count.merge(AlertKinds.base(d.ruleKey()) + "|" + d.instance(), 1, Integer::sum);
            }
        }
        List<Map.Entry<String, Integer>> top = count.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())).limit(5).toList();
        if (top.isEmpty()) {
            return;
        }
        text.append('\n').append(t.t("weekly.noisy")).append('\n');
        html.append("<h3 style=\"font-size:14px;margin:14px 0 4px\">").append(Html.esc(t.t("weekly.noisy"))).append("</h3><ul>");
        for (Map.Entry<String, Integer> e : top) {
            String[] k = e.getKey().split("\\|", 2);
            ObsConfig.Instance in = cfg.findInstance(k[1]);
            String line = t.t("weekly.noisy_line", k[0], in == null ? k[1] : in.displayName(), e.getValue());
            text.append("- ").append(line).append('\n');
            html.append("<li>").append(Html.esc(line)).append("</li>");
        }
        html.append("</ul>");
    }
}
