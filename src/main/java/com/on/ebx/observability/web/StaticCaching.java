package com.on.ebx.observability.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

/**
 * Fonts and images are kept by the browser for a week instead of being asked again at every page load: they are
 * the same for every user and change only with a new version. Pages, scripts, styles and translations are still
 * asked again each time (answered "not modified" while unchanged), so a new version shows at once.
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

    /** The first-run setup also answers at /startup (the address the start scripts print), showing setup.html. */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/startup").setViewName("forward:/setup.html");
    }
}
