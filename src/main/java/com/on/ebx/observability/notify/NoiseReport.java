package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which alerts sent the most messages over the last days, per environment type and kind of alert, with a fix the
 * screen applies in one click: send them in the digest, or show them on the dashboard only. One alert that sent most of
 * them is named, as a known issue may be the better fix.
 */
public final class NoiseReport {

    /** From this many messages in the period, a kind of alert is listed. */
    static final int NOISY = 20;

    /**
     * One noisy kind of alert.
     *
     * @param environmentType the environment type
     * @param kind            the kind of alert ({@link AlertKinds})
     * @param messages        messages sent (one per recipient)
     * @param alerts          distinct alerts behind them
     * @param current         the delivery chosen now (now, digest, dashboard) or null
     * @param fix             the suggested delivery (digest or dashboard), or null when only a known issue would help
     * @param topRule         the rule that sent the most of them
     * @param topEnvironment  the environment where it did
     * @param topShare        its share of the messages, in percent
     */
    public record Item(String environmentType, String kind, int messages, int alerts, String current, String fix,
                       String topRule, String topEnvironment, int topShare) { }

    private NoiseReport() {
    }

    /** The noisy kinds of alert, the noisiest first. */
    public static List<Item> of(ObsConfig cfg, List<ObsStore.Delivery> sent) {
        Map<String, List<ObsStore.Delivery>> groups = new LinkedHashMap<>();
        for (ObsStore.Delivery d : sent) {
            if (d.ruleKey() == null || d.alertId() == null) {
                continue;
            }
            ObsConfig.Instance in = cfg.findInstance(d.instance());
            String type = in == null || in.getEnvironment() == null ? "-" : in.getEnvironment().toLowerCase(Locale.ROOT);
            groups.computeIfAbsent(type + "|" + AlertKinds.of(d.ruleKey()), k -> new ArrayList<>()).add(d);
        }
        NotifyPlan plan = NotifyPlan.inUse(cfg);
        List<Item> out = new ArrayList<>();
        groups.forEach((k, list) -> {
            if (list.size() < NOISY) {
                return;
            }
            String[] tk = k.split("\\|", 2);
            Set<String> ids = new HashSet<>();
            Map<String, Integer> byRule = new HashMap<>();
            for (ObsStore.Delivery d : list) {
                ids.add(d.alertId());
                byRule.merge(AlertKinds.base(d.ruleKey()) + "|" + d.instance(), 1, Integer::sum);
            }
            Map.Entry<String, Integer> top = byRule.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
            String[] rk = top.getKey().split("\\|", 2);
            NotifyPlan.Rule rule = plan.rule(tk[0]);
            String current = rule == null ? null : rule.mode(tk[1]);
            String fix = "dashboard".equals(current) ? null : "digest".equals(current) ? "dashboard" : "digest";
            out.add(new Item(tk[0], tk[1], list.size(), ids.size(), current, fix, rk[0], rk[1], Math.round(100f * top.getValue() / list.size())));
        });
        out.sort(Comparator.comparingInt(Item::messages).reversed());
        return out;
    }
}
