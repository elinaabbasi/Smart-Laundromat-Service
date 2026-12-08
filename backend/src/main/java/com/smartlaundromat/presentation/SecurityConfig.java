package com.smartlaundromat.presentation;

import java.io.IOException;
import java.net.URI;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartlaundromat.business.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.session.jdbc.PostgreSqlJdbcIndexedSessionRepositoryCustomizer;

// Security rules: who can open which URLs, how people sign in and out,
// and how passwords are checked.
@Configuration
public class SecurityConfig {
    // The name of the session cookie. It must match server.servlet.session.cookie.name.
    static final String SESSION_COOKIE = "SESSION";
    // Sent in a 401 body when the browser's session has expired.
    static final String SESSION_EXPIRED = "SESSION_EXPIRED";

    // Saves login sessions in PostgreSQL so they survive a restart.
    @Bean
    PostgreSqlJdbcIndexedSessionRepositoryCustomizer postgresqlSessions() {
        return new PostgreSqlJdbcIndexedSessionRepositoryCustomizer();
    }

    // The rules for each URL. Anyone can open the page and sign in. Everything else needs a signed-in user.
    @Bean
    SecurityFilterChain security(HttpSecurity http, ObjectMapper json, AccountService accounts) throws Exception {
        // Public pages and sign-in are open. Some URLs also need a specific role (customer or admin).
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/styles.css", "/app.js").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/csrf").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/register", "/api/login").permitAll()
                        // Customer-only pages.
                        .requestMatchers("/api/reservations").hasRole("CUSTOMER")
                        .requestMatchers("/api/notifications").hasRole("CUSTOMER")
                        .requestMatchers("/api/ai/**").hasRole("CUSTOMER")
                        // Admin-only pages.
                        .requestMatchers("/api/admin", "/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/error").permitAll()
                        // Everything else needs a signed-in user.
                        .anyRequest().authenticated())
                // Send JSON errors (401 and 403) instead of redirecting to a login page.
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> {
                            // The browser sent a session id that is expired or unknown, so say the session ended.
                            // The account was removed or its role changed, so its old session was ended.
                            if (request.getAttribute(SessionAccountCheck.REVOKED) != null) {
                                writeProblem(request, response, json, HttpStatus.UNAUTHORIZED,
                                        "Your account was changed. Sign in again.", SESSION_EXPIRED);
                            } else if (hasExpiredSession(request)) {
                                writeProblem(request, response, json, HttpStatus.UNAUTHORIZED,
                                        "Your session has expired. Sign in again.", SESSION_EXPIRED);
                            } else {
                                writeProblem(request, response, json, HttpStatus.UNAUTHORIZED,
                                        "Sign in to continue.", null);
                            }
                        })
                        .accessDeniedHandler((request, response, error) -> {
                            // A missing or wrong CSRF token gets its own message.
                            String detail = error instanceof CsrfException
                                    ? "Refresh the security token and try again."
                                    : "Your account does not have permission to do this.";
                            writeProblem(request, response, json, HttpStatus.FORBIDDEN, detail, null);
                        }))
                // Sessions: a new session id is issued at sign-in so an id set before sign-in
                // (session fixation) is useless afterwards. Sessions are only made when needed.
                .sessionManagement(sessions -> sessions
                        .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionFixation(fixation -> fixation.changeSessionId()))
                // On every request, end the session if its account was removed or its role changed.
                .addFilterAfter(new SessionAccountCheck(accounts), SecurityContextHolderFilter.class)
                // Do not remember which page was asked for before sign-in.
                .requestCache(cache -> cache.disable())
                // Sign in with POST /api/login using an email and password.
                .formLogin(login -> login
                        .loginProcessingUrl("/api/login")
                        .usernameParameter("email")
                        // A successful sign-in returns 204 with no body.
                        .successHandler((request, response, auth) ->
                                response.setStatus(HttpServletResponse.SC_NO_CONTENT))
                        // A failed sign-in returns a 401 JSON error.
                        .failureHandler((request, response, error) -> writeProblem(
                                request, response, json, HttpStatus.UNAUTHORIZED,
                                "The email or password is incorrect.", null)))
                // Sign out with /api/logout.
                // The server-side session is deleted from PostgreSQL and the browser is told to delete the cookie.
                .logout(logout -> logout
                        .logoutUrl("/api/logout")
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
                        .deleteCookies(SESSION_COOKIE)
                        // A successful sign-out returns 204 with no body.
                        .logoutSuccessHandler((request, response, auth) ->
                                response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                .build();
    }

    // True when the request carried a session id that the server no longer accepts
    // (expired after 30 minutes, signed out, or made up).
    private static boolean hasExpiredSession(HttpServletRequest request) {
        return request.getRequestedSessionId() != null && !request.isRequestedSessionIdValid();
    }

    // Writes a JSON error body. Used for 401 and 403, which happen before any controller runs.
    // code is an optional short name the page can check, such as SESSION_EXPIRED.
    private static void writeProblem(HttpServletRequest request, HttpServletResponse response,
            ObjectMapper json, HttpStatus status, String detail, String code) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create(request.getRequestURI()));
        if (code != null) problem.setProperty("code", code);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }

    // Loads a user's email, password hash and role from the database.
    @Bean
    UserDetailsService customers(AccountService accounts) {
        return email -> accounts.findCredentials(email)
                .map(account -> User.withUsername(account.email())
                        .password(account.passwordHash())
                        .roles(account.role())
                        .build())
                .orElseThrow(() -> new UsernameNotFoundException("Customer not found"));
    }

    // Passwords are hashed with PBKDF2 and never stored as plain text.
    @Bean
    PasswordEncoder passwords() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
