package com.smartlaundromat.presentation;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Logs one line for every API call: method, path, status and duration.
// Each request also gets a request id (a correlation id). It is added to every log line written
// while the request runs, and sent back in the X-Request-Id header, so all the log lines for one
// request can be found together. A caller may send its own X-Request-Id; if it is missing or not
// a safe value, a new random one is made.
// Request bodies, query strings and cookies are never logged, so passwords,
// payment fields and email addresses stay out of the log.
// It runs before Spring Security so rejected requests (401 and 403) are logged too.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestLogging extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLogging.class);
    // The header that carries the request id, in and out.
    static final String HEADER = "X-Request-Id";
    // The logging key that log lines print (see logging.pattern.level).
    static final String MDC_KEY = "requestId";
    // Letters, digits, dot, dash and underscore only, so a sent id cannot forge log lines.
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long startedAt = System.nanoTime();
        String sent = request.getHeader(HEADER);
        String requestId = sent != null && SAFE_ID.matcher(sent).matches() ? sent : UUID.randomUUID().toString();
        MDC.put(MDC_KEY, requestId);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            long millis = (System.nanoTime() - startedAt) / 1_000_000;
            log.info("{} {} -> {} in {} ms", request.getMethod(), request.getRequestURI(), response.getStatus(), millis);
            // The thread is reused for other requests, so the id must not stay behind.
            MDC.remove(MDC_KEY);
        }
    }

    @Override
    // Only API requests are logged.
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Skip the static page and the container health check so the log stays readable.
        return !request.getRequestURI().startsWith("/api/");
    }
}
