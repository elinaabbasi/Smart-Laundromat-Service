package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

// Tests for how sign-in sessions are identified, stored, protected and ended.
@DisplayName("Session identification and session management")
class SessionSecurityTest extends ApiTest {
    private static final String CUSTOMER = "session.customer@example.com";

    // The Spring Session store. Sessions are saved in their own transactions, so they are not
    // rolled back with the test. They are deleted after each test instead.
    @Autowired
    private JdbcIndexedSessionRepository sessions;

    // The same store through Spring Session's public interface, to change a session in a test.
    @SuppressWarnings({"rawtypes", "unchecked"})
    private SessionRepository<Session> store() {
        return (SessionRepository) sessions;
    }

    // Session ids made during a test, deleted afterwards.
    private final List<String> createdSessions = new ArrayList<>();

    @AfterEach
    void deleteTestSessions() {
        sessions.findByPrincipalName(CUSTOMER).keySet().forEach(sessions::deleteById);
        createdSessions.forEach(sessions::deleteById);
    }

    // Signs in and returns the whole response, so the tests can check the cookie headers.
    private MockHttpServletResponse signIn(Cookie... cookies) throws Exception {
        var request = post("/api/login").with(csrf())
                .param("email", CUSTOMER)
                .param("password", PASSWORD);
        if (cookies.length > 0) request.cookie(cookies);
        return api.perform(request)
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse();
    }

    private Cookie signInCookie() throws Exception {
        addCustomer(CUSTOMER);
        Cookie cookie = signIn().getCookie("SESSION");
        assertThat(cookie).isNotNull();
        return cookie;
    }

    // The SESSION cookie holds the session id in Base64.
    private static String sessionId(Cookie cookie) {
        return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
    }

    // The cookie the browser would send for a session id.
    private static Cookie cookieFor(String sessionId) {
        return new Cookie("SESSION",
                Base64.getEncoder().encodeToString(sessionId.getBytes(StandardCharsets.UTF_8)));
    }

    private int storedSessions(String sessionId) {
        return database.sql("SELECT count(*) FROM spring_session WHERE session_id = :id")
                .param("id", sessionId)
                .query(Integer.class)
                .single();
    }

    @Test
    @DisplayName("SESS-01: The session cookie is HttpOnly, SameSite=Lax, host-only and path /")
    void sessionCookieAttributes() throws Exception {
        addCustomer(CUSTOMER);
        String setCookie = signIn().getHeader("Set-Cookie");

        assertThat(setCookie)
                .startsWith("SESSION=")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/")
                .doesNotContain("Domain=")
                // Secure is off by default so local http://localhost development keeps working.
                .doesNotContain("Secure");
    }

    @Test
    @DisplayName("SESS-02: The session id is a random UUID and the session is stored in PostgreSQL")
    void sessionIsStoredServerSide() throws Exception {
        Cookie cookie = signInCookie();
        String id = sessionId(cookie);

        // A version 4 UUID is made by a cryptographically secure random generator.
        assertThat(UUID.fromString(id).version()).isEqualTo(4);
        assertThat(storedSessions(id)).isEqualTo(1);

        // The account is linked to the session on the server, not in the cookie.
        String owner = database.sql("SELECT principal_name FROM spring_session WHERE session_id = :id")
                .param("id", id)
                .query(String.class)
                .single();
        assertThat(owner).isEqualTo(CUSTOMER);
        assertThat(cookie.getValue()).doesNotContain(CUSTOMER);
    }

    @Test
    @DisplayName("SESS-03: Sessions expire after 30 minutes without activity")
    void thirtyMinuteTimeout() throws Exception {
        String id = sessionId(signInCookie());

        int seconds = database.sql("SELECT max_inactive_interval FROM spring_session WHERE session_id = :id")
                .param("id", id)
                .query(Integer.class)
                .single();
        assertThat(seconds).isEqualTo(30 * 60);
    }

    @Test
    @DisplayName("SESS-04: A valid session keeps the user signed in across page loads")
    void sessionSurvivesReload() throws Exception {
        Cookie cookie = signInCookie();

        for (int load = 0; load < 2; load++) {
            api.perform(get("/api/session").cookie(cookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.role").value("CUSTOMER"));
        }
    }

    @Test
    @DisplayName("SESS-05: Signing in issues a new session id, so a fixed id stops working")
    void sessionFixationIsPrevented() throws Exception {
        addCustomer(CUSTOMER);
        // An anonymous session made before sign-in, such as one an attacker planted.
        Cookie before = api.perform(get("/api/csrf"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getCookie("SESSION");
        assertThat(before).isNotNull();
        createdSessions.add(sessionId(before));

        Cookie after = signIn(before).getCookie("SESSION");

        assertThat(after).isNotNull();
        assertThat(sessionId(after)).isNotEqualTo(sessionId(before));
        api.perform(get("/api/session").cookie(before)).andExpect(status().isUnauthorized());
        api.perform(get("/api/session").cookie(after)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("SESS-06: Signing out deletes the server-side session and clears the cookie")
    void logoutInvalidatesSession() throws Exception {
        Cookie cookie = signInCookie();
        String id = sessionId(cookie);

        api.perform(post("/api/logout").cookie(cookie).with(csrf()))
                .andExpect(status().isNoContent())
                .andExpect(header().stringValues("Set-Cookie",
                        org.hamcrest.Matchers.hasItem(containsString("Max-Age=0"))));

        assertThat(storedSessions(id)).isZero();
        api.perform(get("/api/reservations").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    @Test
    @DisplayName("SESS-07: An expired session is rejected with a session-expired message")
    void expiredSessionIsRejected() throws Exception {
        Cookie cookie = signInCookie();
        Session session = store().findById(sessionId(cookie));
        session.setLastAccessedTime(Instant.now().minus(Duration.ofMinutes(31)));
        store().save(session);

        api.perform(get("/api/reservations").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"))
                .andExpect(jsonPath("$.detail").value("Your session has expired. Sign in again."));
    }

    @Test
    @DisplayName("SESS-08: A made-up session id is rejected")
    void unknownSessionIsRejected() throws Exception {
        api.perform(get("/api/reservations").cookie(cookieFor(UUID.randomUUID().toString())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    @Test
    @DisplayName("SESS-09: A request with no session gets the normal sign-in message")
    void noSessionGetsSignInMessage() throws Exception {
        api.perform(get("/api/reservations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.detail").value("Sign in to continue."));
    }

    @Test
    @DisplayName("SESS-10: Expired sessions are deleted from PostgreSQL by the cleanup job")
    void expiredSessionsAreCleanedUp() {
        Session session = store().createSession();
        session.setLastAccessedTime(Instant.now().minus(Duration.ofHours(1)));
        store().save(session);
        createdSessions.add(session.getId());
        assertThat(storedSessions(session.getId())).isEqualTo(1);

        sessions.cleanUpExpiredSessions();

        assertThat(storedSessions(session.getId())).isZero();
    }

    @Test
    @DisplayName("SESS-11: Session ids are never put in URLs or response bodies")
    void sessionIdStaysInCookie() throws Exception {
        Cookie cookie = signInCookie();
        String id = sessionId(cookie);

        api.perform(get("/api/session").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(not(containsString(id))));
        // Session ids in the URL are refused rather than used.
        api.perform(get("/api/session;jsessionid=" + id)).andExpect(status().isBadRequest());
    }

    // Changes an account's role straight in the database, as an admin would with SQL.
    private void setRole(String email, String role) {
        database.sql("UPDATE customers SET role = :role WHERE email = :email")
                .param("role", role)
                .param("email", email)
                .update();
    }

    @Test
    @DisplayName("SESS-13: A customer's session stays valid while the account is unchanged")
    void unchangedAccountKeepsSession() throws Exception {
        Cookie cookie = signInCookie();

        api.perform(get("/api/reservations").cookie(cookie)).andExpect(status().isOk());
        api.perform(get("/api/reservations").cookie(cookie)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("SESS-14: Demoting an admin ends their session, so admin pages are refused at once")
    void demotedAdminLosesAccess() throws Exception {
        addAccount("Session Admin", CUSTOMER, "ADMIN");
        Cookie cookie = signIn().getCookie("SESSION");
        String id = sessionId(cookie);
        api.perform(get("/api/admin").cookie(cookie)).andExpect(status().isOk());

        setRole(CUSTOMER, "CUSTOMER");

        api.perform(get("/api/admin").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"))
                .andExpect(jsonPath("$.detail").value("Your account was changed. Sign in again."));
        assertThat(storedSessions(id)).isZero();
        // The old cookie does not work for customer pages either.
        api.perform(get("/api/reservations").cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("SESS-15: Promoting a customer ends their session, so they sign in again to get the new role")
    void promotedCustomerSignsInAgain() throws Exception {
        Cookie cookie = signInCookie();

        setRole(CUSTOMER, "ADMIN");

        api.perform(get("/api/session").cookie(cookie)).andExpect(status().isUnauthorized());
        Cookie fresh = signIn().getCookie("SESSION");
        api.perform(get("/api/admin").cookie(fresh)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("SESS-16: Removing an account ends its session")
    void removedAccountLosesAccess() throws Exception {
        Cookie cookie = signInCookie();
        String id = sessionId(cookie);

        database.sql("DELETE FROM customers WHERE email = :email").param("email", CUSTOMER).update();

        api.perform(get("/api/reservations").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        assertThat(storedSessions(id)).isZero();
    }
}
