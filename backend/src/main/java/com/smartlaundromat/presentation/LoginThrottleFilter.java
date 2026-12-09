package com.smartlaundromat.presentation;

import java.io.IOException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartlaundromat.business.LoginThrottle;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

// Runs before sign-in is checked. If this email or IP address has failed too often recently,
// the attempt is refused with 429 Too Many Requests and a Retry-After header, without checking
// the password. The answer is the same whether or not the account exists.
// It is created in SecurityConfig, not as a @Component, so it only runs inside Spring Security.
class LoginThrottleFilter extends OncePerRequestFilter {
    private final LoginThrottle throttle;
    private final ObjectMapper json;

    LoginThrottleFilter(LoginThrottle throttle, ObjectMapper json) {
        this.throttle = throttle;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (throttle.isBlocked(request.getParameter("email"), request.getRemoteAddr())) {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(throttle.window().toSeconds()));
            SecurityConfig.writeProblem(request, response, json, HttpStatus.TOO_MANY_REQUESTS,
                    "Too many failed sign-in attempts. Wait a few minutes and try again.", "TOO_MANY_ATTEMPTS");
            return;
        }
        chain.doFilter(request, response);
    }

    // Only sign-in requests are checked.
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("POST".equals(request.getMethod()) && "/api/login".equals(request.getRequestURI()));
    }
}
