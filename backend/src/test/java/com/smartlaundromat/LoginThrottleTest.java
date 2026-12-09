package com.smartlaundromat;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.web.servlet.ResultActions;

// Tests for sign-in throttling: too many failed attempts give 429 Too Many Requests.
@DisplayName("Login rate limiting")
class LoginThrottleTest extends ApiTest {
    private static final String CUSTOMER = "throttle.customer@example.com";

    // Successful sign-ins create sessions, which are not rolled back.
    @Autowired
    private JdbcIndexedSessionRepository sessions;

    @AfterEach
    void deleteTestSessions() {
        sessions.findByPrincipalName(CUSTOMER).keySet().forEach(sessions::deleteById);
    }

    private ResultActions signIn(String email, String password, String ip) throws Exception {
        return api.perform(post("/api/login").with(csrf())
                .param("email", email)
                .param("password", password)
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                }));
    }

    private ResultActions signIn(String email, String password) throws Exception {
        return signIn(email, password, "203.0.113.10");
    }

    @Test
    @DisplayName("RATE-01: After 5 failed attempts, even the right password gets 429 with Retry-After")
    void blocksAfterFiveFailures() throws Exception {
        addCustomer(CUSTOMER);
        for (int attempt = 0; attempt < 5; attempt++) {
            signIn(CUSTOMER, "wrong-password").andExpect(status().isUnauthorized());
        }

        signIn(CUSTOMER, PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "900"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"))
                .andExpect(jsonPath("$.detail", containsString("Too many failed sign-in attempts")));
    }

    @Test
    @DisplayName("RATE-02: Fewer than 5 failures still allow sign-in, and success clears the count")
    void successClearsFailures() throws Exception {
        addCustomer(CUSTOMER);
        for (int attempt = 0; attempt < 4; attempt++) {
            signIn(CUSTOMER, "wrong-password").andExpect(status().isUnauthorized());
        }
        signIn(CUSTOMER, PASSWORD).andExpect(status().isNoContent());

        // The count starts again, so 4 more failures are still allowed.
        for (int attempt = 0; attempt < 4; attempt++) {
            signIn(CUSTOMER, "wrong-password").andExpect(status().isUnauthorized());
        }
        signIn(CUSTOMER, PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("RATE-03: Emails are matched without case or spaces, so the limit cannot be dodged")
    void emailVariantsShareTheLimit() throws Exception {
        addCustomer(CUSTOMER);
        for (int attempt = 0; attempt < 5; attempt++) {
            signIn("  THROTTLE.Customer@Example.com ", "wrong-password").andExpect(status().isUnauthorized());
        }
        signIn(CUSTOMER, PASSWORD).andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("RATE-04: One IP address trying many emails is blocked after 20 failures")
    void blocksAnIpTryingManyEmails() throws Exception {
        addCustomer(CUSTOMER);
        for (int attempt = 0; attempt < 20; attempt++) {
            signIn("guess" + attempt + "@example.com", "wrong-password", "198.51.100.7")
                    .andExpect(status().isUnauthorized());
        }

        signIn(CUSTOMER, PASSWORD, "198.51.100.7").andExpect(status().isTooManyRequests());
        // The same account from another address is not affected.
        signIn(CUSTOMER, PASSWORD, "203.0.113.99").andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("RATE-05: Unknown emails are limited the same way, so 429 does not reveal accounts")
    void unknownEmailsAreLimitedToo() throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            signIn("nobody@example.com", "wrong-password").andExpect(status().isUnauthorized());
        }
        signIn("nobody@example.com", "wrong-password").andExpect(status().isTooManyRequests());
    }
}
