package com.smartlaundromat.presentation;

import java.io.IOException;
import java.net.URI;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartlaundromat.business.AccountService;
import com.smartlaundromat.business.LoginThrottle;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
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
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.session.jdbc.PostgreSqlJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

// Security rules: who can open which URLs, how people sign in and out,
// and how passwords are checked.
@Configuration
public class SecurityConfig {
    // Scripts, styles, images and requests may only come from this site. No plugins, no framing,
    // and forms may only be sent back to this site.
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'self'; "
            + "form-action 'self'; frame-ancestors 'none'";

    // Sent in a 401 body when the browser's session has expired.
    static final String SESSION_EXPIRED = "SESSION_EXPIRED";

    // Saves login sessions in PostgreSQL so they survive a restart.
    @Bean
    PostgreSqlJdbcIndexedSessionRepositoryCustomizer postgresqlSessions() {
        return new PostgreSqlJdbcIndexedSessionRepositoryCustomizer();
    }

    // The session cookie. It holds only the random session id.
    // - HttpOnly: JavaScript cannot read it.
    // - SameSite=Lax: not sent with requests that other sites start (CSRF tokens are still required).
    // - Path=/ and no Domain: sent only to this exact host, never to subdomains.
    // - Secure (SESSION_COOKIE_SECURE=true, in production over HTTPS): only sent over HTTPS.
    //   The name then gets the __Host- prefix, which tells the browser to refuse the cookie unless it
    //   is Secure, has Path=/ and has no Domain, so a subdomain or plain-HTTP page cannot replace it.
    //   Local http://localhost keeps the plain SESSION name, because __Host- needs HTTPS.
    @Bean
    CookieSerializer sessionCookie(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        DefaultCookieSerializer cookie = new DefaultCookieSerializer();
        cookie.setCookieName(secure ? "__Host-SESSION" : "SESSION");
        cookie.setUseSecureCookie(secure);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Lax");
        cookie.setCookiePath("/");
        return cookie;
    }

    // The rules for each URL. Anyone can open the page and sign in. Everything else needs a signed-in user.
    @Bean
    SecurityFilterChain security(HttpSecurity http, ObjectMapper json, AccountService accounts,
            LoginThrottle throttle) throws Exception {
        // Public pages and sign-in are open. Some URLs also need a specific role (customer or admin).
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/styles.css", "/app.js").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/csrf").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/register", "/api/login").permitAll()
                        // Customer-only pages.
                        .requestMatchers("/api/reservations", "/api/reservations/**",
                                "/api/cart", "/api/cart/**", "/api/orders", "/api/orders/**").hasRole("CUSTOMER")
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
                            // The account was removed or its role changed, so its old session was ended.
                            if (request.getAttribute(SessionAccountCheck.REVOKED) != null) {
                                writeProblem(request, response, json, HttpStatus.UNAUTHORIZED,
                                        "Your account was changed. Sign in again.", SESSION_EXPIRED);
                            // The browser sent a session id that is expired or unknown, so say the session ended.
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
                // Refuse sign-in attempts for an email or IP address that has failed too often (429).
                .addFilterBefore(new LoginThrottleFilter(throttle, json), UsernamePasswordAuthenticationFilter.class)
                // Content-Security-Policy: the browser only runs scripts and styles from this site, so
                // injected inline scripts (XSS) do not run. The page uses no inline scripts or styles.
                // frame-ancestors 'none' also stops other sites from framing the page (clickjacking).
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)))
                // Do not remember which page was asked for before sign-in.
                .requestCache(cache -> cache.disable())
                // Sign in with POST /api/login using an email and password.
                .formLogin(login -> login
                        .loginProcessingUrl("/api/login")
                        .usernameParameter("email")
                        // A successful sign-in clears earlier failures and returns 204 with no body.
                        .successHandler((request, response, auth) -> {
                            throttle.recordSuccess(auth.getName());
                            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                        })
                        // A failed sign-in is counted and returns a 401 JSON error.
                        // The message is the same whether the email or the password was wrong.
                        .failureHandler((request, response, error) -> {
                            throttle.recordFailure(request.getParameter("email"), request.getRemoteAddr());
                            writeProblem(request, response, json, HttpStatus.UNAUTHORIZED,
                                    "The email or password is incorrect.", null);
                        }))
                // Sign out with /api/logout.
                // The server-side session is deleted from PostgreSQL. Spring Session then tells the browser
                // to delete the cookie, using the same name and attributes it was set with.
                .logout(logout -> logout
                        .logoutUrl("/api/logout")
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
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

    // Writes a JSON error body. Used for 401, 403 and 429, which happen before any controller runs.
    // code is an optional short name the page can check, such as SESSION_EXPIRED.
    static void writeProblem(HttpServletRequest request, HttpServletResponse response,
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
                        // A disabled account is refused before its password is checked. The answer is the
                        // same "email or password is incorrect", so it does not reveal the account.
                        .disabled(!account.active())
                        .build())
                .orElseThrow(() -> new UsernameNotFoundException("Customer not found"));
    }

    // Passwords are hashed with PBKDF2 and never stored as plain text.
    @Bean
    PasswordEncoder passwords() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
