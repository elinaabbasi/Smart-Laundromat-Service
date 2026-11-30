package com.smartlaundromat.presentation;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Logs one line for every API call: method, path, status and duration.
// Request bodies, query strings and cookies are never logged, so passwords,
// payment fields and email addresses stay out of the log.
// It runs before Spring Security so rejected requests (401 and 403) are logged too.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestLogging extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLogging.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long startedAt = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long millis = (System.nanoTime() - startedAt) / 1_000_000;
            log.info("{} {} -> {} in {} ms", request.getMethod(), request.getRequestURI(), response.getStatus(), millis);
        }
    }

    @Override
    // Only API requests are logged.
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Skip the static page and the container health check so the log stays readable.
        return !request.getRequestURI().startsWith("/api/");
    }
}
