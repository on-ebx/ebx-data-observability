package com.on.ebx.observability.access;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Every API path belongs to a screen area (so its permission applies), apart from the few that serve everyone. */
class AreaTest {

    /** Paths for every signed-in person (or the first-run setup): no area. */
    private static final Set<String> ANY_AREA = Set.of("/api/v1/me", "/api/v1/me/password", "/api/v1/me/theme", "/api/v1/theme", "/api/v1/about",
            "/api/v1/signin-info", "/api/v1/config", "/api/v1/config/warnings", "/api/v1/config/values",
            // this service's own status bar: administrators and operators by role (SecurityConfig), in no screen area
            "/api/v1/service/status", "/api/v1/service/logs", "/api/v1/service/logs/info");

    @Test
    void theLongestWholeSegmentMatchWins() {
        assertThat(Area.forPath("/api/v1/admin/alerts/7/dismiss")).isEqualTo(Area.ALERTS);
        assertThat(Area.forPath("/api/v1/alerts")).isEqualTo(Area.ALERTS);
        assertThat(Area.forPath("/api/v1/alertsx")).isNull();
        assertThat(Area.forPath("/api/v1/events/page")).isEqualTo(Area.EVENTS);
        assertThat(Area.forPath("/api/v1/admin/control/actions")).isEqualTo(Area.CONFIG_CONTROL);
        assertThat(Area.forPath("/api/v1/control/actions/x/run")).isEqualTo(Area.CONTROL);
        assertThat(Area.forPath("/actuator/health")).isNull();
        assertThat(Area.forSetting("obs.ai.llm.model")).isEqualTo(Area.CONFIG_AI);
        assertThat(Area.forSetting("obs.security.sso.enabled")).isEqualTo(Area.CONFIG_SIGNIN);
        assertThat(Area.forSetting("obs.control.actions[0].token")).isEqualTo(Area.CONFIG_CONTROL);
    }

    @Test
    void everyEndpointIsInAnArea() throws Exception {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> unmapped = new ArrayList<>();
        int checked = 0;
        for (BeanDefinition bd : scan.findCandidateComponents("com.on.ebx.observability")) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(c, RequestMapping.class);
            String prefix = base == null || base.path().length == 0 ? "" : base.path()[0];
            for (Method m : c.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) {
                    continue;
                }
                String path = prefix + (rm.path().length == 0 ? "" : rm.path()[0]);
                path = path.replaceAll("\\{[^}]+}", "x");
                checked++;
                if (path.startsWith("/api/v1/") && !path.startsWith("/api/v1/setup/") && !ANY_AREA.contains(path) && Area.forPath(path) == null) {
                    unmapped.add(c.getSimpleName() + " " + path);
                }
            }
        }
        assertThat(checked).as("endpoints found").isGreaterThan(50);
        assertThat(unmapped).as("API paths in no screen area: add them to an Area").isEmpty();
    }

    @Test
    void ownPreferencesAndAiSummariesAreNotChangesOfSharedSettings() {
        assertThat(AreaFilter.change("PUT", "/api/v1/me/views")).isFalse();
        assertThat(AreaFilter.change("POST", "/api/v1/ai/summary")).isFalse();
        assertThat(AreaFilter.change("GET", "/api/v1/events")).isFalse();
        assertThat(AreaFilter.change("POST", "/api/v1/admin/events/delete")).isTrue();
    }
}
