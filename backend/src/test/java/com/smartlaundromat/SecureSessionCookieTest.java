package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.TestPropertySource;

// The session cookie with SESSION_COOKIE_SECURE=true, as in production over HTTPS.
@TestPropertySource(properties = "server.servlet.session.cookie.secure=true")
@DisplayName("Session cookie in production")
class SecureSessionCookieTest extends ApiTest {
    private static final String CUSTOMER = "secure.cookie@example.com";

    @Autowired
    private JdbcIndexedSessionRepository sessions;

    @AfterEach
    void deleteTestSessions() {
        sessions.findByPrincipalName(CUSTOMER).keySet().forEach(sessions::deleteById);
    }

    @Test
    @DisplayName("SESS-12: With SESSION_COOKIE_SECURE=true the cookie is Secure and uses the __Host- prefix")
    void secureCookie() throws Exception {
        addCustomer(CUSTOMER);
        String setCookie = api.perform(post("/api/login").with(csrf())
                        .param("email", CUSTOMER)
                        .param("password", PASSWORD))
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse()
                .getHeader("Set-Cookie");

        assertThat(setCookie)
                .startsWith("__Host-SESSION=")
                .contains("Secure").contains("HttpOnly").contains("SameSite=Lax").contains("Path=/")
                .doesNotContain("Domain=");
    }
}
