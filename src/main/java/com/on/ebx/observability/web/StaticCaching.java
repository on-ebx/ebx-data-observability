package com.on.ebx.observability.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.CacheControl;
import org.springframework.web.filter.ShallowEtagHeaderFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

/**
 * Fonts and images are kept by the browser for a week instead of being asked again at every page load: they are
 * the same for every user and change only with a new version. Pages, scripts, styles and translations are still
 * asked again each time and answered "not modified" while their content is unchanged, so a new version shows at once.
 * <p>
 * "Unchanged" is told by the content (an ETag), not by the file date: every file in the jar has the same date in
 * every build (1980), so a date kept browsers on the files of an older version after an upgrade.
 */
@Configuration
public class StaticCaching implements WebMvcConfigurer {

    /** How long the browser keeps fonts and images. */
    static final Duration KEEP = Duration.ofDays(7);

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/fonts/**").addResourceLocations("classpath:/static/fonts/")
                .setCacheControl(CacheControl.maxAge(KEEP).cachePublic());
        registry.addResourceHandler("/images/**").addResourceLocations("classpath:/static/images/")
                .setCacheControl(CacheControl.maxAge(KEEP).cachePublic());
        registry.addResourceHandler("/favicon.svg", "/favicon.ico").addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.maxAge(KEEP).cachePublic());
    }

    /** An ETag from the content of the pages and the files of the screens (see {@link #byContent}). */
    @Bean
    static FilterRegistrationBean<ShallowEtagHeaderFilter> staticEtag() {
        ShallowEtagHeaderFilter f = new ShallowEtagHeaderFilter() {
            @Override
            protected boolean shouldNotFilter(HttpServletRequest req) {
                return !byContent(req.getMethod(), req.getRequestURI().substring(req.getContextPath().length()));
            }
        };
        // weak: Tomcat does not compress a response with a strong ETag (see AppScript)
        f.setWriteWeakETag(true);
        FilterRegistrationBean<ShallowEtagHeaderFilter> reg = new FilterRegistrationBean<>(f);
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return reg;
    }

    /**
     * The requests whose answer gets an ETag from its content: the files of the screens (html, js, css, translations).
     * Not /app.js, which has its own, nor the API, health or MCP. Nor the dashboard's address and /setup: they show
     * their page by a forward, which this filter would answer empty; with no date to compare, they are sent each time.
     */
    static boolean byContent(String method, String path) {
        if (!"GET".equals(method) && !"HEAD".equals(method)) return false;
        if ("/app.js".equals(path) || path.startsWith("/api/") || path.startsWith("/actuator") || path.startsWith("/mcp")) return false;
        return path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".properties");
    }
}
