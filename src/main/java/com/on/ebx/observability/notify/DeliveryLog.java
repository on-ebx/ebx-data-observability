package com.on.ebx.observability.notify;

import com.on.ebx.observability.store.ObsStore;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every message sent, kept in the store for the delivery log, the noise report and the weekly summary; and, per
 * destination, the last result and how many deliveries failed in a row (the broken-destination warning).
 */
final class DeliveryLog {

    /** Failed deliveries in a row from which a destination is shown as broken. */
    static final int BROKEN_AFTER = 3;

    private final ObsStore store;
    /** destination, rota or person name (lower case) -> its last delivery */
    private final Map<String, NotificationService.Delivery> last = new ConcurrentHashMap<>();
    /** destination, rota or person name (lower case) -> failed deliveries in a row */
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();

    DeliveryLog(ObsStore store) {
        this.store = store;
    }

    /** Records one delivery to one recipient (the name it came through keeps the last result). */
    NotificationService.Delivery record(Note n, String recipient, String channel, String via, NotificationService.Delivery d) {
        store.saveDelivery(new ObsStore.Delivery(d.at().toEpochMilli(), n == null ? "service" : n.in().getId(),
                n == null ? null : n.alert().getRuleKey(), n == null ? null : n.alert().getId(), n == null ? "TEST" : n.kind().name(),
                recipient, channel, d.ok(), d.message()));
        remember(via, d);
        return d;
    }

    /** Records a message that is not about one alert (digest, storm summary, weekly summary). */
    NotificationService.Delivery recordOther(String kind, String recipient, String channel, String via, NotificationService.Delivery d) {
        store.saveDelivery(new ObsStore.Delivery(d.at().toEpochMilli(), "service", null, null, kind, recipient, channel, d.ok(), d.message()));
        remember(via, d);
        return d;
    }

    /** Keeps the last result of a destination (also for tests from the screen, which are not logged as messages). */
    NotificationService.Delivery remember(String via, NotificationService.Delivery d) {
        if (via != null) {
            String k = via.toLowerCase(Locale.ROOT);
            last.put(k, d);
            failures.merge(k, d.ok() ? 0 : 1, (a, b) -> b == 0 ? 0 : a + b);
        }
        return d;
    }

    Map<String, NotificationService.Delivery> last() {
        return Map.copyOf(last);
    }

    /** Failed deliveries in a row of this destination (0 when the last one worked). */
    int failures(String name) {
        return name == null ? 0 : failures.getOrDefault(name.toLowerCase(Locale.ROOT), 0);
    }
}
