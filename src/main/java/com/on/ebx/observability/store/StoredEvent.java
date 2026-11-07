package com.on.ebx.observability.store;

import java.time.Instant;

/** A log line or service event, after ignore rules were applied. */
public record StoredEvent(
        long id,
        Instant ts,
        String instance,
        String source,
        String category,
        String level,
        String message,
        String ignoredBy) {
}
