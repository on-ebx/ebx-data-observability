package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ControlChecks;
import com.on.ebx.observability.config.ControlOptions;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** What keeps an action from running is said before it runs, in sentences people can act on. */
class ControlChecksTest {

    @Test
    void eachTypeSaysWhatItNeeds() {
        ControlOptions.Action a = new ControlOptions.Action();
        a.setEnvironment("prod");
        a.setKind("restart");
        a.setType("azure-devops");
        assertThat(ControlChecks.problems(a, Set.of("prod"))).anyMatch(p -> p.contains("set kind=pipeline"))
                .anyMatch(p -> p.startsWith("Set project")).anyMatch(p -> p.startsWith("Set token"));
        a.setType("ssh");
        a.setEnvironment("nowhere");
        assertThat(ControlChecks.problems(a, Set.of("prod"))).anyMatch(p -> p.contains("not one of the monitored environments"))
                .anyMatch(p -> p.startsWith("Set host"));
        a.setType("jenkins");
        a.setKind("pipeline");
        a.setEnvironment("prod");
        a.setUrl("http://jenkins.company.com");
        a.setPipeline("deploy");
        a.setUser("ci");
        a.setToken("ENC(x)");
        assertThat(ControlChecks.problems(a, Set.of("prod"))).containsExactly("url must start with https:// (http:// only on this machine): the token would travel in clear text.");
        a.setUrl("https://jenkins.company.com");
        assertThat(ControlChecks.problems(a, Set.of("prod"))).isEmpty();
    }
}
