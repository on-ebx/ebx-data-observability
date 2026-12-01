package com.on.ebx.observability.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Every API problem is {"error": text} with the status that says whose problem it is. */
class ApiErrorsTest {

    private final ApiErrors errors = new ApiErrors();

    @Test
    void eachKindOfProblemHasItsStatusAndItsText() {
        assertThat(errors.badRequest(new IllegalArgumentException("Give a name.")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errors.badRequest(new IllegalArgumentException("Give a name.")).getBody()).isEqualTo(Map.of("error", "Give a name."));
        assertThat(errors.forbidden(new SecurityException("no")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(errors.conflict(new IllegalStateException("busy")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errors.io(new IOException("disk full")).getBody().get("error")).asString().contains("disk full");
        // never an empty answer
        assertThat(errors.conflict(new IllegalStateException()).getBody()).isEqualTo(Map.of("error", "Conflict"));
    }
}
