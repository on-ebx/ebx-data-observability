package com.on.ebx.observability.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.Map;

/**
 * The pages' addresses have no ".html": /setup, /signin, /signed-out and /sso-test-done show their page by a forward,
 * and the dashboard is at the path itself. A page asked for by its file name (signin.html, index.html...) is sent on to
 * its address, with its query, so the address bar never shows ".html". The setup's older addresses are handled with the
 * setup (SetupController).
 */
@Configuration
public class PageAddresses implements WebMvcConfigurer {

    /** Address -> the page file it shows. */
    static final Map<String, String> PAGES = Map.of(
            "/setup", "/setup.html",
            "/signin", "/signin.html",
            "/signed-out", "/signed-out.html",
            "/sso-test-done", "/sso-test-done.html");

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        PAGES.forEach((address, file) -> registry.addViewController(address).setViewName("forward:" + file));
    }

    /**
     * Where a GET of this path (without the context path) is sent, or null to answer it as it is. Only the browser's own
     * requests: the forwards above are not seen by the filter.
     */
    static String cleanAddress(String method, String path) {
        if (!"GET".equals(method) && !"HEAD".equals(method)) return null;
        if ("/index.html".equals(path)) return "/";
        for (Map.Entry<String, String> p : PAGES.entrySet()) {
            // setup.html: SetupController, which also knows whether the setup is needed
            if (p.getValue().equals(path) && !"/setup".equals(p.getKey())) return p.getKey();
        }
        return null;
    }

    @Bean
    static FilterRegistrationBean<OncePerRequestFilter> pageAddressRedirect() {
        OncePerRequestFilter f = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                String to = cleanAddress(req.getMethod(), req.getRequestURI().substring(req.getContextPath().length()));
                if (to == null) {
                    chain.doFilter(req, rsp);
                    return;
                }
                rsp.setStatus(302);
                rsp.setHeader("Location", req.getContextPath() + to + (req.getQueryString() == null ? "" : "?" + req.getQueryString()));
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(f);
        // after the setup's own redirect (the dashboard's address opens the setup while it is needed)
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 11);
        return reg;
    }
}
