package com.on.ebx.observability.alert;

import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Items of "What needs attention" hidden for a while: by an administrator for everyone, or by a user for themselves.
 * An item is told by its key (its component and wording, figures left out, worked out by the screen), for one
 * environment or all of them, until a date or for good. The level and figure it had when hidden are kept, so the
 * screen shows it again early when it gets worse. Kept with the preferences (over restarts); hidden items whose date
 * has passed are dropped. Each hide and show is written to Events. Hiding never changes alerts or emails.
 */
@Service
public class AdviceHides {

    /** The team's list is kept as the preference of this (impossible) user name. */
    static final String TEAM = "@team";
    static final String NAME = "hidden-advice";
    static final int MAX = 500;
    static final Set<Integer> DAYS = Set.of(0, 1, 3, 7);
    static final Set<String> LEVELS = Set.of("INFO", "WARNING", "ERROR");
    public static final String ALL = "*";

    /**
     * One hidden item. key: what it is; instance: its environment, or * for all; text: its wording when hidden (for the
     * Hidden list); level and value: its level and first figure then (to tell when it gets worse); until: epoch ms, null
     * for good; by / at: who hid it and when.
     */
    public record Hide(String key, String instance, String text, String level, Double value, Long until, String by, long at) { }

    /** What to hide: days 1, 3, 7, or 0 for good. */
    public record Form(String key, String instance, String text, String level, Double value, int days) { }

    private final ObsStore store;
    private final ObjectMapper mapper;

    public AdviceHides(ObsStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    /** The items hidden for everyone (team) or by this user for themselves, still hidden now. */
    public synchronized List<Hide> list(String user, boolean team) {
        return current(load(owner(user, team)), System.currentTimeMillis());
    }

    /** Hides an item (again, replacing an earlier hide of it). knownInstances: the environments a hide may name. */
    public synchronized Hide hide(String user, boolean team, Form f, Set<String> knownInstances) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("Sign in first.");
        }
        if (f == null || f.key() == null || f.key().isBlank() || f.key().length() > 400) {
            throw new IllegalArgumentException("Which item to hide is missing.");
        }
        if (!DAYS.contains(f.days())) {
            throw new IllegalArgumentException("Hide for 1, 3 or 7 days, or for good.");
        }
        String instance = f.instance() == null || f.instance().isBlank() ? ALL : f.instance().trim();
        if (!ALL.equals(instance) && !knownInstances.contains(instance)) {
            throw new IllegalArgumentException("Unknown environment: " + instance);
        }
        String level = f.level() != null && LEVELS.contains(f.level()) ? f.level() : "INFO";
        String text = f.text() == null ? "" : f.text().length() > 500 ? f.text().substring(0, 500) : f.text();
        long now = System.currentTimeMillis();
        Long until = f.days() == 0 ? null : now + Duration.ofDays(f.days()).toMillis();
        String owner = owner(user, team);
        List<Hide> list = current(load(owner), now);
        list.removeIf(h -> h.key().equals(f.key()) && h.instance().equals(instance));
        if (list.size() >= MAX) {
            throw new IllegalArgumentException("At most " + MAX + " items can be hidden: show some again first.");
        }
        Hide h = new Hide(f.key(), instance, text, level, f.value(), until, user, now);
        list.add(h);
        save(owner, list);
        store.event(ALL.equals(instance) ? null : instance, "advice", "advice", "INFO", (team ? "Hidden for everyone" : "Hidden by " + user + " for themselves")
                + (until == null ? " for good" : " until " + Instant.ofEpochMilli(until)) + (ALL.equals(instance) ? " (all environments)" : "")
                + ": " + text + " (by " + user + ")", null, Instant.now());
        return h;
    }

    /** Shows an item again. */
    public synchronized boolean show(String user, boolean team, String key, String instance) {
        String owner = owner(user, team);
        String inst = instance == null || instance.isBlank() ? ALL : instance.trim();
        List<Hide> list = current(load(owner), System.currentTimeMillis());
        List<Hide> gone = list.stream().filter(h -> h.key().equals(key) && h.instance().equals(inst)).toList();
        if (gone.isEmpty()) {
            return false;
        }
        list.removeAll(gone);
        save(owner, list);
        store.event(ALL.equals(inst) ? null : inst, "advice", "advice", "INFO", "Shown again" + (team ? " for everyone" : " by " + user + " for themselves")
                + ": " + gone.get(0).text() + " (by " + user + ")", null, Instant.now());
        return true;
    }

    private static String owner(String user, boolean team) {
        return team ? TEAM : user;
    }

    private static List<Hide> current(List<Hide> all, long now) {
        List<Hide> out = new ArrayList<>();
        for (Hide h : all) {
            if (h.until() == null || h.until() > now) {
                out.add(h);
            }
        }
        return out;
    }

    private List<Hide> load(String owner) {
        String v = store.pref(owner, NAME);
        if (v == null || v.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(mapper.readValue(v, new TypeReference<List<Hide>>() { }));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private void save(String owner, List<Hide> list) {
        store.savePref(owner, NAME, mapper.writeValueAsString(list));
    }
}
