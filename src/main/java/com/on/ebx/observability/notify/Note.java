package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;

import java.util.List;

/**
 * What one message is about: an alert and what happened to it, with the alerts told inside it (the ones that follow
 * from EBX being down, or the same problem in other environments) and, for some kinds, one more sentence.
 *
 * @param kind      what happened
 * @param in        the environment of the alert
 * @param alert     the alert
 * @param related   alerts of the same environment told in this message (EBX down: its database, logs, data...)
 * @param fleet     the same problem in other environments, told in this message
 * @param extraKey  a text key of {@link Texts} for one more sentence (acknowledged by, flapping, escalation), or null
 * @param extraArgs the values of that sentence
 */
public record Note(AlertEngine.Kind kind, ObsConfig.Instance in, Alert alert, List<Alert> related, List<Fleet> fleet,
                   String extraKey, List<String> extraArgs) {

    /** The same problem in another environment. */
    public record Fleet(ObsConfig.Instance in, Alert alert) { }

    /** A message about one alert, with nothing else in it. */
    public static Note of(AlertEngine.Kind kind, ObsConfig.Instance in, Alert alert) {
        return new Note(kind, in, alert, List.of(), List.of(), null, List.of());
    }

    public Note withRelated(List<Alert> more) {
        return new Note(kind, in, alert, List.copyOf(more), fleet, extraKey, extraArgs);
    }

    public Note withFleet(List<Fleet> more) {
        return new Note(kind, in, alert, related, List.copyOf(more), extraKey, extraArgs);
    }

    public Note withExtra(String key, String... args) {
        return new Note(kind, in, alert, related, fleet, key, List.of(args));
    }

    /** The key that keeps one message per alert and kind (the same note reaching a person twice is sent once). */
    public String key() {
        return alert.getId() + "/" + kind;
    }
}
