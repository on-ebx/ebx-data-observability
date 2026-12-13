package com.on.ebx.observability.logging;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LifecycleTest {

    private static final String LINE = "STARTED EBX Observability 1.2.0 (Lite edition) on http port 48090 | settings x | data y | 1 environment(s): dev | Java 21, PID 7";

    @Test
    void theStartedLineGoesToTheConsoleWhenTheLogLeavesItOut() {
        Logger log = mock(Logger.class);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Lifecycle.announce(log, new PrintStream(out, true, StandardCharsets.UTF_8), LINE);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains(LINE);
        verify(log, never()).info("{}", LINE);
        // what start.sh looks for in console.log without curl or wget, for both editions
        assertThat(Pattern.compile("STARTED .* edition\\) on").matcher(LINE).find()).isTrue();
        assertThat(Pattern.compile("STARTED .* edition\\) on").matcher(LINE.replace("EBX Observability", "EBX Data Observability").replace("Lite", "Full")).find()).isTrue();
    }

    @Test
    void theStartedLineIsWrittenOnceWhenTheLogTakesIt() {
        Logger log = mock(Logger.class);
        when(log.isInfoEnabled()).thenReturn(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Lifecycle.announce(log, new PrintStream(out, true, StandardCharsets.UTF_8), LINE);
        verify(log).info("{}", LINE);
        assertThat(out.size()).isZero();
    }
}
