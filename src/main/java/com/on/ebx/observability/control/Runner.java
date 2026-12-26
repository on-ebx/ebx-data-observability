package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlOptions;

import java.time.Instant;

/**
 * How one type of action runs (command, ssh, windows-service, kubernetes, a CI/CD service). It returns when the
 * action is done, throws {@link Failed} with a sentence people can act on when it is not, and never runs past the
 * deadline of its {@link Step}.
 */
interface Runner {

    void run(ControlOptions.Action action, Step step) throws Exception;

    /** What a runner may use while it runs: the run's log, its deadline, the secrets. */
    interface Step {
        /** A line for the run's output (never a secret). */
        void log(String line);

        /** The address of what was started (the pipeline run), shown as a link. */
        void link(String url);

        /** The time the run must be over by. */
        Instant deadline();

        /** A secret setting resolved (ENC(...), env:, file:, vault:); fails with a sentence when it cannot be. */
        String secret(String reference) throws Failed;
    }

    /** The action did not succeed: the message says what happened and what to do. */
    final class Failed extends Exception {
        private static final long serialVersionUID = 1L;

        Failed(String message) {
            super(message);
        }
    }

    /** The deadline passed before the action ended. */
    final class TimedOut extends Exception {
        private static final long serialVersionUID = 1L;

        TimedOut(String message) {
            super(message);
        }
    }
}
